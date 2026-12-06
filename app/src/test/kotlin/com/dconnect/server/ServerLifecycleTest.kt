package com.dconnect.server

import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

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
        override val port = 17321
        override val addresses = listOf("dconnect-test.local")
        var failWith: ServerStartException? = null
        var stopCalls = 0

        override fun start() {
            failWith?.let { throw it }
            isRunning = true
            val now = System.currentTimeMillis()
            serverStartedAtMillis = now
            lastActivityAtMillis = now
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
        val lifecycle = ServerLifecycle(createControl = { control })

        lifecycle.start()
        val status = await(lifecycle) { it is ServerStatus.Running } as ServerStatus.Running

        assertEquals(17321, status.port)
        assertEquals(listOf("dconnect-test.local"), status.addresses)
        assertTrue(control.isRunning)
        lifecycle.stop()
    }

    @Test
    fun `stop reaches Idle and releases the control`() {
        val control = FakeControl()
        val lifecycle = ServerLifecycle(createControl = { control })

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
        val lifecycle = ServerLifecycle(createControl = { control })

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
        val lifecycle = ServerLifecycle(createControl = { control })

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
    fun `status listeners receive transitions on the main thread`() {
        val control = FakeControl()
        val lifecycle = ServerLifecycle(createControl = { control })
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
                ServerStatus.Running(port = 17321, addresses = listOf("dconnect-test.local")),
                ServerStatus.Stopping,
                ServerStatus.Idle,
            ),
            received,
        )
    }
}
