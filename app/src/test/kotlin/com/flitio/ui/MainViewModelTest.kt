package com.flitio.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.flitio.network.Addresses
import com.flitio.server.ServerControl
import com.flitio.server.ServerLifecycle
import com.flitio.server.ServerStatus
import com.flitio.storage.AppIdManager
import com.flitio.storage.FakeFileStorage
import com.flitio.storage.FileMetadata
import com.flitio.storage.FileRepository
import com.flitio.storage.FileStore
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

private val TEST_ADDRESSES = Addresses(localName = "flitio-test.local", ipv4 = "192.168.1.10", port = 17321)

/**
 * Issue #16: the screen's state — the file list, `ACTION_VIEW` intents, the
 * «last activity» line and the id reset. The real [FileRepository] runs on a
 * [FakeFileStorage] (no MediaStore), [ServerLifecycle] on a fake [ServerControl]
 * (no port bind), and the main looper is drained by hand because every
 * StateFlow in [MainViewModel] is published from `viewModelScope`.
 */
@RunWith(RobolectricTestRunner::class)
class MainViewModelTest {
    private lateinit var context: Context
    private lateinit var storage: FakeFileStorage
    private lateinit var repository: FileRepository
    private lateinit var idManager: AppIdManager
    private lateinit var lifecycle: ServerLifecycle
    private var restartCalls = 0
    private lateinit var viewModel: MainViewModel

    /** No Ktor, no port: just enough of [ServerControl] for the lifecycle. */
    private class FakeControl : ServerControl {
        override var isRunning = false
        override var serverStartedAtMillis = 0L
        override var lastActivityAtMillis = 0L
        override var lastContentActivityAtMillis = 0L
        override val port = 17321
        override val addresses = TEST_ADDRESSES

        override fun start() {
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

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>()
        storage = FakeFileStorage()
        repository = FileRepository(context, AppIdManager(context), storage)
        idManager = AppIdManager(context)
        // Isolate from other tests: the metadata store is SharedPreferences.
        context
            .getSharedPreferences("file_metadata", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        lifecycle =
            ServerLifecycle(
                createControl = { FakeControl() },
                addressSource = MutableStateFlow(TEST_ADDRESSES),
            )
        restartCalls = 0
        viewModel =
            MainViewModel(
                context = context,
                lifecycle = lifecycle,
                repository = repository,
                idManager = idManager,
                nameConflictSource = MutableStateFlow(false),
                restartApp = { restartCalls++ },
            )
        // The periodic refresh is gated on screen visibility (review of PR #35):
        // the screen pushes ON_START through MainScreen, the test does it here.
        viewModel.startFileRefresh()
    }

    /**
     * Drain the main looper (where `viewModelScope` runs) until [condition]
     * holds; the IO hops of the ViewModel finish on real threads in between,
     * so the loop re-idles after every short wait. Time is *advanced* by 100 ms
     * per pass — the file list refreshes on a `delay(2000)` ticker, which only
     * fires when the paused Robolectric scheduler moves forward.
     */
    private fun awaitUntil(
        timeoutMillis: Long = 5_000,
        message: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("timed out waiting for: $message")
    }

    private fun awaitRunning() {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (lifecycle.status.value is ServerStatus.Running) return
            Thread.sleep(10)
        }
        throw AssertionError("server never reached Running: ${lifecycle.status.value}")
    }

    private fun saveIncoming(name: String): FileMetadata {
        val id = repository.saveFile(name, 4L, { "data".byteInputStream() }, FileStore.MAX_FILE_SIZE, "text/plain")
        awaitUntil(message = "the new file is listed") {
            viewModel.files.value.any { it.id == id }
        }
        return viewModel.files.value.first { it.id == id }
    }

    @Test
    fun `a saved file is listed and hiding keeps the bytes on disk`() {
        val file = saveIncoming("report.txt")
        assertEquals(FileStore.DIRECTION_INCOMING, file.direction)

        viewModel.hide(file)
        awaitUntil(message = "the hidden file leaves the list") {
            viewModel.files.value.none { it.id == file.id }
        }

        // FR-3b.4: hide is metadata only — the row is hidden, the bytes stay.
        assertTrue(repository.isFileHidden(file.id))
        assertEquals("hide must not touch the store", 1, storage.allIds().size)
    }

    @Test
    fun `picked documents are staged for the browser and kept out of the screen list`() {
        val source = Uri.parse("content://com.android.providers.documents/document/photo")
        storage.registerInput(source) { "picture bytes".byteInputStream() }

        viewModel.addFiles(listOf(source))
        awaitUntil(message = "the copy is staged") {
            repository.getVisibleFiles().any { it.direction == FileStore.DIRECTION_OUTGOING }
        }

        // issue #40: the section is «Полученные». saveIncoming waits for a
        // refresh that runs *after* the staging, so an unfiltered list would
        // show both directions here — the assertion below is what catches it.
        saveIncoming("report.txt")
        assertEquals(
            "the screen list holds incoming files only",
            listOf(FileStore.DIRECTION_INCOMING),
            viewModel.files.value.map { it.direction },
        )

        val staged = repository.getVisibleFiles().single { it.direction == FileStore.DIRECTION_OUTGOING }
        assertTrue(staged.name.isNotBlank())
        // FR-4.2: the copy lives in cacheDir/outgoing/ — that is what the browser fetches.
        assertNotNull(staged.cachePath)
        assertTrue(java.io.File(staged.cachePath!!).isFile)
        assertEquals("picture bytes", java.io.File(staged.cachePath!!).readText())
    }

    @Test
    fun `open intent for an incoming file is a content uri, never a file uri`() {
        val incoming = saveIncoming("report.txt")
        val intent = chooserTarget(viewModel.openFileIntent(incoming))

        assertNotNull("an incoming file must be openable", intent)
        assertEquals("content", intent!!.data?.scheme)
        assertTrue(intent.data?.authority?.contains("media") == true)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test
    fun `open intent for a staged copy uses the file provider, never a file uri`() {
        val source = Uri.parse("content://com.android.providers.documents/document/note")
        storage.registerInput(source) { "note".byteInputStream() }
        viewModel.addFiles(listOf(source))
        // Issue #40: the screen list is incoming-only, so the staged copy is
        // read from the repository — the same source GET /files serves.
        awaitUntil(message = "the copy is staged") {
            repository.getVisibleFiles().any { it.direction == FileStore.DIRECTION_OUTGOING }
        }
        val outgoing = repository.getVisibleFiles().first { it.direction == FileStore.DIRECTION_OUTGOING }

        val intent =
            runCatching { chooserTarget(viewModel.openFileIntent(outgoing)) }
                .getOrElse { error ->
                    // androidx.core FileProvider.belongsToRoot() compares the
                    // canonical path against `root + '/'` — POSIX separators
                    // only. On Android it always matches; on a Windows host
                    // running Robolectric it never does, which skips this case
                    // (Assume) instead of failing a green-on-Android build.
                    org.junit.Assume.assumeNoException(
                        "FileProvider path matching is POSIX-only; verified on Android/CI",
                        error,
                    )
                    null
                }

        assertNotNull("a staged copy must be openable", intent)
        assertEquals("content", intent!!.data?.scheme)
        assertEquals("${context.packageName}.fileprovider", intent.data?.authority)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test
    fun `last activity is null without a server, ticks while it runs, clears after stop`() {
        assertNull(viewModel.lastActivitySeconds.value)

        lifecycle.start()
        awaitRunning()
        // The line ticks every 5 s (issue #41), so the drain must outlast one tick.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        val whileRunning = viewModel.lastActivitySeconds.value
        assertNotNull("a running server must report its last activity", whileRunning)
        assertTrue(whileRunning!! >= 0)

        lifecycle.stop()
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && lifecycle.status.value !is ServerStatus.Idle) {
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertNull("no server → no «last activity» line", viewModel.lastActivitySeconds.value)
    }

    @Test
    fun `the periodic refresh runs only while the screen is visible`() {
        // Visible: the loop picks up a file saved after the last refresh.
        val whileVisible = saveIncoming("visible.txt")
        assertTrue(viewModel.files.value.any { it.id == whileVisible.id })

        // Screen gone (ON_STOP): no disk work — a newly saved file stays unseen.
        viewModel.stopFileRefresh()
        val whileHidden =
            repository.saveFile("background.txt", 4L, { "data".byteInputStream() }, FileStore.MAX_FILE_SIZE, "text/plain")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertTrue(
            "no refresh may run with the screen stopped",
            viewModel.files.value.none { it.id == whileHidden },
        )

        // Back (ON_START): the immediate refresh brings the missed file in.
        viewModel.startFileRefresh()
        awaitUntil(message = "the refresh resumes on ON_START") {
            viewModel.files.value.any { it.id == whileHidden }
        }
    }

    @Test
    fun `reset id regenerates the id and requests an app restart`() {
        val before = idManager.idValue

        viewModel.resetAppId()

        assertNotEquals("the id must change", before, idManager.idValue)
        assertEquals("the dialog promises an app restart", 1, restartCalls)
    }

    // --- issue #32: the three-valued ACCESS_LOCAL_NETWORK state ---------------
    // Robolectric answers DENIED by default (the same reason MainActivityTest
    // sees the request launched), so `null`/`false` are the default paths and
    // a grant has to be injected, like the user pressing «Allow».

    @Test
    fun `refusal sets localNetworkGranted to false`() {
        assertNull("before the answer the state is pending", viewModel.localNetworkGranted.value)

        viewModel.onLocalNetworkPermissionResult(false)

        assertEquals(false, viewModel.localNetworkGranted.value)
    }

    @Test
    fun `grant result sets localNetworkGranted to true`() {
        viewModel.onLocalNetworkPermissionResult(true)

        assertEquals(true, viewModel.localNetworkGranted.value)
    }

    @Test
    fun `refresh does not overwrite a pending request`() {
        // The regression this guards: while the system dialog is open,
        // onResume fires with the permission still DENIED — a denial written
        // here would flash the warning before the user answered.
        assertNull(viewModel.localNetworkGranted.value)

        viewModel.refreshLocalNetworkPermission()

        assertNull(
            "a denial must never appear before the user answered",
            viewModel.localNetworkGranted.value,
        )
    }

    @Test
    fun `refresh picks up a grant made in settings`() {
        assertNull(viewModel.localNetworkGranted.value)

        // The user taps «Open settings», enables the permission there and
        // returns: the next onResume must clear the warning row.
        shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
            .grantPermissions(Manifest.permission.ACCESS_LOCAL_NETWORK)
        viewModel.refreshLocalNetworkPermission()

        assertEquals(true, viewModel.localNetworkGranted.value)
    }

    /** Unwrap `Intent.createChooser` to the ACTION_VIEW intent it carries. */
    private fun chooserTarget(chooser: Intent?): Intent? = chooser?.getParcelableExtra(Intent.EXTRA_INTENT)
}
