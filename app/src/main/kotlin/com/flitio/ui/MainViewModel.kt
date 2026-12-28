package com.flitio.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flitio.server.ServerLifecycle
import com.flitio.server.ServerStatus
import com.flitio.storage.AppIdManager
import com.flitio.storage.FileMetadata
import com.flitio.storage.FileRepository
import com.flitio.storage.FileStore
import com.flitio.storage.MimeTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * State of the single app screen (issue #16, spec #1): the only state holder, survives rotation ([MainActivity] keeps none); one source per concern — server/addresses from [ServerLifecycle] (live #14 model), files from [FileRepository] (no self-HTTP), disk
 * work on IO under [filesMutex], StateFlows from [viewModelScope] so Compose sees main-thread values.
 */
class MainViewModel(
    private val context: Context,
    private val lifecycle: ServerLifecycle,
    private val repository: FileRepository,
    private val idManager: AppIdManager,
    nameConflictSource: StateFlow<Boolean>,
    private val restartApp: () -> Unit,
) : ViewModel() {
    /** Server state machine (issue #13) — observed, never mutated here. */
    val status: StateFlow<ServerStatus> = lifecycle.status

    /** FR-2.4 (issue #14): true after the forced id regeneration on a name conflict. */
    val nameConflict: StateFlow<Boolean> = nameConflictSource

    private val _localNetworkGranted = MutableStateFlow<Boolean?>(null)

    /**
     * `ACCESS_LOCAL_NETWORK` (#32): `null` until the first runtime request is answered — or forever on Android 12–16, where the
     * permission doesn't exist; `false` after a refusal (the warning row), `true` on grant.
     */
    val localNetworkGranted: StateFlow<Boolean?> = _localNetworkGranted.asStateFlow()

    /**
     * Result of `MainActivity`'s `ACCESS_LOCAL_NETWORK` request (#32): the launcher callback is the only place that may turn `null`
     * into a denial — [refreshLocalNetworkPermission] never does, so the warning can't flash while the dialog is open.
     */
    fun onLocalNetworkPermissionResult(granted: Boolean) {
        _localNetworkGranted.value = granted
    }

    /**
     * Re-read the permission from the system — `onResume` (#32): a grant made in Settings clears the warning on return. Below API 37
     * the permission doesn't exist (`checkSelfPermission` would answer DENIED), so the whole check is SDK-gated.
     */
    fun refreshLocalNetworkPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN) return
        val granted =
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) ==
                PackageManager.PERMISSION_GRANTED
        if (!granted && _localNetworkGranted.value == null) return
        _localNetworkGranted.value = granted
    }

    private val _files = MutableStateFlow<List<FileMetadata>>(emptyList())

    /**
     * Visible **incoming** files — the screen list of #40 («Полученные»): a staged outgoing copy never appears here, it is only for
     * the browser, whose `GET /files` is served by [FilesHandler] straight from [FileRepository].
     */
    val files: StateFlow<List<FileMetadata>> = _files.asStateFlow()

    private val _lastActivitySeconds = MutableStateFlow<Int?>(null)

    /**
     * Seconds since the last *content* request (#41: `/status` polling does not count), `null` while no server runs (row hidden).
     * Re-read every [LAST_ACTIVITY_TICK_MILLIS], so the line ticks without polling the server.
     */
    val lastActivitySeconds: StateFlow<Int?> = _lastActivitySeconds.asStateFlow()

    /** Serializes list refreshes so two of them never publish out of order. */
    private val filesMutex = Mutex()

    /**
     * The periodic list refresh, only while the screen is visible (#16 review, blocker): the ViewModel outlives the screen, so an
     * unconditional loop would query prefs + MediaStore every 2 s with the app closed (the battery cost #13 avoids). See [startFileRefresh].
     */
    private var filesRefreshJob: Job? = null

    init {
        // issue #32: a permission already granted (e.g. a second launch) must
        // show as such immediately; a not-yet-answered one stays `null` until
        // MainActivity launches the request.
        refreshLocalNetworkPermission()
        // One read for the first paint; the *periodic* refresh is gated on
        // screen visibility — see [startFileRefresh].
        refreshFiles()
        viewModelScope.launch {
            while (isActive) {
                _lastActivitySeconds.value =
                    lifecycle.lastContentActivityAtMillis?.let { at ->
                        ((System.currentTimeMillis() - at) / 1000).coerceAtLeast(0L).toInt()
                    }
                delay(LAST_ACTIVITY_TICK_MILLIS)
            }
        }
    }

    /**
     * Begin the 2 s list refresh (screen `ON_START`); the first refresh runs immediately so a return never shows a stale list, and
     * the guard keeps repeated `ON_START` deliveries from stacking loops.
     */
    fun startFileRefresh() {
        if (filesRefreshJob?.isActive == true) return
        filesRefreshJob =
            viewModelScope.launch {
                refreshFiles()
                while (isActive) {
                    delay(FILES_REFRESH_INTERVAL_MILLIS)
                    refreshFiles()
                }
            }
    }

    /** Stop the periodic refresh (screen `ON_STOP`) — no disk work in the background. */
    fun stopFileRefresh() {
        filesRefreshJob?.cancel()
        filesRefreshJob = null
    }

    /** [ServerControlButton] «Остановить» (spec #1: ● работает / [Стоп]). */
    fun stopServer() = lifecycle.stop()

    /**
     * «Запустить» (#58 block 2): a manual start; `ServerLifecycle.start` already clears `explicitlyStopped` (the #43 reopen gate keeps
     * working). The FGS session is the button's business (#60) — after a Stop the service is gone, only `startForegroundService()` revives it.
     */
    fun startServer() = lifecycle.start()

    /**
     * «Повторить» — FR-1.4: a failed bind can be retried. Same FGS pairing as [startServer] (#60): a retry after the service was torn
     * down would otherwise restart the server without a session.
     */
    fun retryStart() = lifecycle.start()

    /**
     * FR-4.1/4.2: copy every picked document into `cacheDir/outgoing/` — the SAF grant isn't persisted, the staged copy is what
     * `GET /files/{id}` serves; a failing file is logged and skipped (no failure copy in the MVP, one bad pick must not block the rest).
     */
    fun addFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                uris.forEach { uri ->
                    try {
                        repository.stageOutgoing(uri, displayNameOf(uri))
                    } catch (e: Exception) {
                        // No user-facing copy for picker failures in the MVP
                        // screen (spec #1 shows none), but the log must say
                        // *what* failed, not only the type (review of PR #35).
                        Log.w(TAG, "staging an outgoing file failed: ${e.javaClass.simpleName}: ${e.message}")
                    }
                }
            }
            refreshFiles()
        }
    }

    /**
     * FR-3b.4/4.3: hide from the list only — [FileRepository.hideFile] never touches the bytes on disk (spec #1 invariant: files
     * belong to the user, flitio has no delete).
     */
    fun hide(file: FileMetadata) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repository.hideFile(file.id) }
            refreshFiles()
        }
    }

    /**
     * `ACTION_VIEW` for [file] or `null` — never a `file://` uri (FileUriExposedException, FR-3.4): incoming resolves through its
     * MediaStore row, a staged copy through [FileProvider]; wrapped in a chooser so a missing viewer is a system message, not a crash.
     */
    fun openFileIntent(file: FileMetadata): Intent? {
        val uri = fileUri(file) ?: return null
        val view =
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, file.mime.ifEmpty { MimeTypes.guess(file.name) })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        // The flag goes on both intents: the outer one is what the system
        // reads when it hands the chosen activity its temporary read grant.
        return Intent.createChooser(view, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** Issue #16: «Long-press → Сбросить ID» — new id, then the app restarts
     *  (exactly what the confirmation dialog of `strings.xml` promises). */
    fun resetAppId() {
        idManager.resetId()
        restartApp()
    }

    /** MediaStore uri for incoming files, FileProvider uri for staged copies. */
    private fun fileUri(file: FileMetadata): Uri? =
        when (file.direction) {
            FileStore.DIRECTION_OUTGOING -> {
                val path = file.cachePath ?: return null
                val staged = File(path)
                if (!staged.isFile) return null
                FileProvider.getUriForFile(context, context.packageName + FILE_PROVIDER_SUFFIX, staged)
            }

            else -> {
                repository.getFileUri(file.id)
            }
        }

    /**
     * The display name of a picked document (`OpenableColumns.DISPLAY_NAME`); blank falls back to the uri's last segment and finally
     * to `unnamed_file` inside [FileRepository.stageOutgoing] — the disk name is never built here.
     */
    private fun displayNameOf(uri: Uri): String {
        val fromColumn =
            try {
                context.contentResolver
                    .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) {
                            cursor.getString(index)
                        } else {
                            null
                        }
                    }
            } catch (e: Exception) {
                // A document provider may refuse the query; the copy itself is
                // what matters, the name is cosmetic.
                null
            }
        return fromColumn ?: uri.lastPathSegment?.substringAfterLast('/') ?: ""
    }

    /** Re-read the list off the main thread; one refresh at a time. */
    private fun refreshFiles() {
        viewModelScope.launch {
            filesMutex.withLock {
                val visible = withContext(Dispatchers.IO) { repository.getVisibleFiles() }
                // Issue #40: the screen section is «Полученные» — outgoing
                // rows (picked on the phone) belong to the browser page only,
                // so the filter is here, not in GET /files.
                _files.value = visible.filter { it.direction == FileStore.DIRECTION_INCOMING }
            }
        }
    }

    companion object {
        private const val TAG = "MainViewModel"

        /** Same period the browser page polls `GET /files` (issue #6, FR-4.2 ≤ 2 s). */
        private const val FILES_REFRESH_INTERVAL_MILLIS = 2_000L

        /**
         * The «Last activity» line updates every 5 s, not every second (#41):
         * the row is coarse-grained by design; a 1 s tick re-renders unreadable text.
         */
        private const val LAST_ACTIVITY_TICK_MILLIS = 5_000L

        /** Authority suffix of the manifest `<provider>` (matches `AndroidManifest.xml`). */
        private const val FILE_PROVIDER_SUFFIX = ".fileprovider"
    }
}
