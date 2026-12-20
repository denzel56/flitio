package com.flitio

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import com.flitio.network.Addresses
import com.flitio.server.ServerControl
import com.flitio.server.ServerLifecycle
import com.flitio.server.ServerService
import com.flitio.server.ServerStartException
import com.flitio.server.ServerStatus
import com.flitio.storage.AppIdManager
import com.flitio.storage.FakeFileStorage
import com.flitio.storage.FileRepository
import com.flitio.ui.MainViewModel
import com.flitio.ui.theme.FlitioTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

private val TEST_ADDRESSES = Addresses(localName = "flitio-test.local", ipv4 = "192.168.1.10", port = 17321)

/**
 * Issue #60: the screen's «Запустить»/«Повторить» must (re)create the FGS
 * session — after «Остановить» the service is destroyed, and a bare
 * `lifecycle.start()` would bring the server up with no notification and no
 * foreground protection.
 *
 * Robolectric only records the `startForegroundService` intent (the service
 * never runs); the ViewModel runs on a fake [ServerControl] (no port bind, no
 * Ktor), so a click exercises exactly the wiring under test.
 */
@RunWith(RobolectricTestRunner::class)
class MainScreenStartTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val app: App
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        // The metadata store is SharedPreferences — isolate from other tests.
        app.getSharedPreferences("file_metadata", Context.MODE_PRIVATE).edit().clear().commit()
    }

    /** No Ktor, no port: the click must not bind anything (issue #60). */
    private class FakeControl : ServerControl {
        var failWith: ServerStartException? = null

        override var isRunning = false
        override var serverStartedAtMillis = 0L
        override var lastActivityAtMillis = 0L
        override var lastContentActivityAtMillis = 0L
        override val port = 17321
        override val addresses = TEST_ADDRESSES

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
        }
    }

    /** The screen only observes ON_START/ON_STOP; a resumed owner replays ON_START. */
    private class ResumedOwner : LifecycleOwner {
        override val lifecycle: Lifecycle =
            LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
    }

    private fun screenFactory(lifecycle: ServerLifecycle): ViewModelProvider.Factory {
        val repository = FileRepository(app, AppIdManager(app), FakeFileStorage())
        return viewModelFactory {
            initializer {
                MainViewModel(
                    context = app,
                    lifecycle = lifecycle,
                    repository = repository,
                    idManager = AppIdManager(app),
                    nameConflictSource = MutableStateFlow(false),
                    restartApp = {},
                )
            }
        }
    }

    /** Poll [ServerLifecycle.status] until [predicate] holds (set off the main thread). */
    private fun awaitStatus(
        lifecycle: ServerLifecycle,
        predicate: (ServerStatus) -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (predicate(lifecycle.status.value)) return
            Thread.sleep(10)
        }
        throw AssertionError("timed out waiting for a status; last was ${lifecycle.status.value}")
    }

    private fun composeScreen(lifecycle: ServerLifecycle) {
        val owner = ResumedOwner()
        composeRule.setContent {
            FlitioTheme {
                MainScreen(
                    factory = screenFactory(lifecycle),
                    lifecycle = owner.lifecycle,
                )
            }
        }
    }

    private fun assertFgsRequested(step: String) {
        val intent = shadowOf(app).nextStartedService
        assertNotNull("$step must request the FGS session (issue #60)", intent)
        assertEquals(ServerService::class.java.name, intent!!.component?.className)
    }

    @Test
    fun `start button requests the FGS session`() {
        val lifecycle =
            ServerLifecycle(
                createControl = { FakeControl() },
                addressSource = MutableStateFlow(TEST_ADDRESSES),
            )

        composeScreen(lifecycle)
        composeRule.onNodeWithText(app.getString(R.string.start_server)).performClick()

        assertFgsRequested("«Запустить»")

        // Issue #63 (variant A): the server control lives in the connection
        // card now — once `Running`, the row offers «Остановить» (the
        // pale-red DangerSoft pill) where the old block-2 pill used to be.
        awaitStatus(lifecycle) { it is ServerStatus.Running }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.stop_server)).assertIsDisplayed()
    }

    @Test
    fun `retry button requests the FGS session`() {
        val control = FakeControl().apply { failWith = ServerStartException.PortInUse() }
        val lifecycle =
            ServerLifecycle(
                createControl = { control },
                addressSource = MutableStateFlow(TEST_ADDRESSES),
            )
        lifecycle.start()
        awaitStatus(lifecycle) { it is ServerStatus.Error }

        composeScreen(lifecycle)
        composeRule.onNodeWithText(app.getString(R.string.retry)).performClick()

        assertFgsRequested("«Повторить»")
    }
}
