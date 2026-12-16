package com.flitio.server

import android.os.Looper
import com.flitio.network.Addresses
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The one address value the fake control reports and its source starts with. */
private val TEST_ADDRESSES = Addresses(localName = "flitio-test.local", ipv4 = "192.168.1.10", port = 17321)

/**
 * Issue #28 §2: `ServerLifecycle` is the single owner of start/stop, the
 * `StateFlow<ServerStatus>` state machine and the idle-timer. A fake
 * [ServerControl] stands in for the Ktor engine — no port is bound — and the
 * timeout/interval are shortened so the idle test runs in milliseconds.
 */
@RunWith(RobolectricTestRunner::class)
class ServerLifecycleTest {
    /** Records calls and can simulate a bind failure. */
    private class FakeControl : ServerControl {
        override var isRunning = false
        override var serverStartedAtMillis = 0L
        override var lastActivityAtMillis = 0L
        override var lastContentActivityAtMillis = 0L
        override val port = 17321
        override val addresses = TEST_ADDRESSES
        var failWith: ServerStartException? = null
        var stopCalls = 0

        override fun start() {
            failWith?.let { throw it }
            isRunning = true
            val now = System.currentTimeMillis()
            serverStartedAtMillis = now
            lastActivityAtMillis = now
            lastContentActivityAtMillis = now
        }

        override fun stop(
            gracePeriodMillis: Long,
            timeoutMillis: Long,
        ) {
            isRunning = false
            stopCalls++
        }
    }

    /** Poll [ServerLifecycle.status] until [predicate] holds (status changes happen off-thread). */
    private fun await(
        lifecycle: ServerLifecycle,
        timeoutMillis: Long = 5_000,
        predicate: (ServerStatus) -> Boolean,
    ): ServerStatus {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            val current = lifecycle.status.value
            if (predicate(current)) return current
            Thread.sleep(10)
        }
        throw AssertionError("timed out waiting for a status; last was ${lifecycle.status.value}")
    }

    @Test
    fun `start reaches Running with port and addresses`() {
        val control = FakeControl()
        val lifecycle = ServerLifecycle(createControl = { control }, addressSource = MutableStateFlow(TEST_ADDRESSES))

        lifecycle.start()
        val status = await(lifecycle) { it is ServerStatus.Running } as ServerStatus.Running

        assertEquals(17321, status.port)
        assertEquals(
            TEST_ADDRESSES,
            status.addresses,
        )
        assertTrue(control.isRunning)
        lifecycle.stop()
    }

    @Test
    fun `stop reaches Idle and releases the control`() {
        val control = FakeControl()
        val lifecycle = ServerLifecycle(createControl = { control }, addressSource = MutableStateFlow(TEST_ADDRESSES))

        lifecycle.start()
        await(lifecycle) { it is ServerStatus.Running }
        lifecycle.stop()

        await(lifecycle) { it is ServerStatus.Idle }
        assertFalse(control.isRunning)
        assertEquals(1, control.stopCalls)
    }

    @Test
    fun `repeated start is idempotent`() {
        val control = FakeControl()
        val lifecycle = ServerLifecycle(createControl = { control }, addressSource = MutableStateFlow(TEST_ADDRESSES))

        lifecycle.start()
        await(lifecycle) { it is ServerStatus.Running }
        lifecycle.start() // already running → no second bind, state stays Running

        await(lifecycle) { it is ServerStatus.Running }
        lifecycle.stop()
        await(lifecycle) { it is ServerStatus.Idle }
    }

    @Test
    fun `bind failure maps the exception to an Error code, never text`() {
        val control = FakeControl().apply { failWith = ServerStartException.PortInUse() }
        val lifecycle = ServerLifecycle(createControl = { control }, addressSource = MutableStateFlow(TEST_ADDRESSES))

        lifecycle.start()
        val status = await(lifecycle) { it is ServerStatus.Error } as ServerStatus.Error

        assertEquals(ServerErrorCode.PORT_IN_USE, status.code)
        assertEquals("port_in_use", status.code.code)
        assertFalse(control.isRunning)
    }

    @Test
    fun `idle timeout stops the server without any request`() {
        val control = FakeControl()
        val lifecycle =
            ServerLifecycle(
                createControl = { control },
                addressSource = MutableStateFlow(TEST_ADDRESSES),
                idleTimeoutMillis = 100,
                idleCheckIntervalMillis = 25,
            )

        lifecycle.start()
        await(lifecycle) { it is ServerStatus.Running }
        // lastActivityAtMillis stays at start time → 100 ms of silence trips the timer
        await(lifecycle) { it is ServerStatus.Idle }

        assertFalse(control.isRunning)
        assertEquals(1, control.stopCalls)
    }

    @Test
    fun `activity refresh keeps the server running past the timeout`() {
        val control = FakeControl()
        val lifecycle =
            ServerLifecycle(
                createControl = { control },
                addressSource = MutableStateFlow(TEST_ADDRESSES),
                idleTimeoutMillis = 100,
                idleCheckIntervalMillis = 25,
            )

        lifecycle.start()
        await(lifecycle) { it is ServerStatus.Running }

        // A polling browser tab: keep lastActivityAtMillis fresher than the timeout.
        val until = System.currentTimeMillis() + 400
        while (System.currentTimeMillis() < until) {
            control.lastActivityAtMillis = System.currentTimeMillis()
            Thread.sleep(10)
        }
        assertTrue(lifecycle.status.value is ServerStatus.Running)

        lifecycle.stop()
        await(lifecycle) { it is ServerStatus.Idle }
    }

    @Test
    fun `idle timeout leaves the server restartable on reopen`() {
        val control = FakeControl()
        val lifecycle =
            ServerLifecycle(
                createControl = { control },
                addressSource = MutableStateFlow(TEST_ADDRESSES),
                idleTimeoutMillis = 100,
                idleCheckIntervalMillis = 25,
            )

        lifecycle.start()
        await(lifecycle) { it is ServerStatus.Running }
        await(lifecycle) { it is ServerStatus.Idle }

        // Issue #13: an idle-stop is not a user decision — reopening the app
        // must start the server again.
        assertTrue("an idle-stop must stay restartable", lifecycle.shouldStartOnOpen())
    }

    @Test
    fun `explicit stop of a running server blocks the reopen start`() {
        val control = FakeControl()
        val lifecycle = ServerLifecycle(createControl = { control }, addressSource = MutableStateFlow(TEST_ADDRESSES))

        lifecycle.start()
        await(lifecycle) { it is ServerStatus.Running }
        assertFalse("running server needs no new start", lifecycle.shouldStartOnOpen())

        lifecycle.stop()
        await(lifecycle) { it is ServerStatus.Idle }

        // Issue #13: the notification Stop button holds the server down while
        // the user keeps the same activity instance open.
        assertTrue("explicit stop must be remembered", lifecycle.explicitlyStopped)
        assertFalse("reopen must not restart after an explicit stop", lifecycle.shouldStartOnOpen())
    }

    @Test
    fun `fresh open clears an explicit stop and allows the start again`() {
        val control = FakeControl()
        val lifecycle = ServerLifecycle(createControl = { control }, addressSource = MutableStateFlow(TEST_ADDRESSES))

        lifecycle.start()
        await(lifecycle) { it is ServerStatus.Running }
        lifecycle.stop()
        await(lifecycle) { it is ServerStatus.Idle }
        assertTrue(lifecycle.explicitlyStopped)

        lifecycle.onFreshOpen()

        assertFalse("fresh open clears the explicit stop", lifecycle.explicitlyStopped)
        assertTrue("fresh open allows the start", lifecycle.shouldStartOnOpen())

        lifecycle.start()
        await(lifecycle) { it is ServerStatus.Running }
        assertFalse("a start itself clears the flag too", lifecycle.explicitlyStopped)
    }

    @Test
    fun `stop of an already stopped server does not mark an explicit stop`() {
        val control = FakeControl()
        val lifecycle = ServerLifecycle(createControl = { control }, addressSource = MutableStateFlow(TEST_ADDRESSES))

        // Nothing running (e.g. the service teardown racing a completed
        // idle-stop): stop() is a no-op and must not flip the reopen policy.
        lifecycle.stop()
        await(lifecycle) { it is ServerStatus.Idle }

        assertFalse(lifecycle.explicitlyStopped)
        assertTrue(lifecycle.shouldStartOnOpen())
    }

    @Test
    fun `starting is not requested while the server is running`() {
        val control = FakeControl()
        val lifecycle = ServerLifecycle(createControl = { control }, addressSource = MutableStateFlow(TEST_ADDRESSES))

        lifecycle.start()
        await(lifecycle) { it is ServerStatus.Running }

        // onStart fires after every onCreate — the gate must swallow the repeat.
        assertFalse(lifecycle.shouldStartOnOpen())

        lifecycle.stop()
        await(lifecycle) { it is ServerStatus.Idle }
    }

    @Test
    fun `start reaches Running within the reopen budget`() {
        val control = FakeControl()
        val lifecycle = ServerLifecycle(createControl = { control }, addressSource = MutableStateFlow(TEST_ADDRESSES))

        // Issue #13 "reopen after idle-stop starts the server ≤ 2 s": the unit
        // level can only prove the path is never blocked (a fake control binds
        // instantly); the real bind measurement needs a device — #17.
        lifecycle.start()
        await(lifecycle, timeoutMillis = 2_000) { it is ServerStatus.Running }

        lifecycle.stop()
        await(lifecycle) { it is ServerStatus.Idle }
    }

    @Test
    fun `status listeners receive transitions on the main thread`() {
        val control = FakeControl()
        val lifecycle = ServerLifecycle(createControl = { control }, addressSource = MutableStateFlow(TEST_ADDRESSES))
        val received = mutableListOf<ServerStatus>()
        val listener: (ServerStatus) -> Unit = { status -> received.add(status) }
        lifecycle.addStatusListener(listener)

        lifecycle.start()
        await(lifecycle) { it is ServerStatus.Running }
        // Listeners are posted through the main looper — flush it like the app does.
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(received.any { it is ServerStatus.Running })

        lifecycle.stop()
        await(lifecycle) { it is ServerStatus.Idle }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(received.any { it is ServerStatus.Idle })

        lifecycle.removeStatusListener(listener)
        // Every transition was delivered, in order, and nothing arrived after removal.
        assertEquals(
            listOf<ServerStatus>(
                ServerStatus.Starting,
                ServerStatus.Running(
                    port = 17321,
                    addresses = TEST_ADDRESSES,
                ),
                ServerStatus.Stopping,
                ServerStatus.Idle,
            ),
            received,
        )
    }

    @Test
    fun `address source changes re-emit Running while the server runs (issue #14)`() {
        val control = FakeControl()
        val source = MutableStateFlow(Addresses(localName = null, ipv4 = "192.168.1.10", port = 17321))
        val lifecycle = ServerLifecycle(createControl = { control }, addressSource = source)

        lifecycle.start()
        await(lifecycle) { it is ServerStatus.Running }

        // mDNS registration (or a Wi-Fi change) updates the source — the UI must
        // see it through Running, not a start-time snapshot.
        source.value = Addresses(localName = "flitio-ab12.local", ipv4 = "192.168.1.10", port = 17321)
        val updated =
            await(lifecycle) {
                it is ServerStatus.Running && it.addresses.localName == "flitio-ab12.local"
            } as ServerStatus.Running
        assertEquals("flitio-ab12.local:17321", updated.addresses.localTarget)

        lifecycle.stop()
        await(lifecycle) { it is ServerStatus.Idle }

        // After the stop the watcher is cancelled — no zombie Running re-emits.
        source.value = Addresses(localName = "flitio-zz99.local", ipv4 = "", port = 17321)
        Thread.sleep(100)
        assertTrue(lifecycle.status.value is ServerStatus.Idle)
    }
}
