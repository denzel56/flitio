package com.dconnect

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dconnect.server.ServerLifecycle
import com.dconnect.server.ServerService
import com.dconnect.server.ServerStatus
import com.dconnect.ui.MainViewModel
import com.dconnect.ui.components.AddressCard
import com.dconnect.ui.components.DconnectButton
import com.dconnect.ui.components.EmptyFilesState
import com.dconnect.ui.components.FileRow
import com.dconnect.ui.components.FilesSectionTitle
import com.dconnect.ui.components.StatusCard
import com.dconnect.ui.theme.DconnectTheme

class MainActivity : ComponentActivity() {
    /** The process-wide lifecycle (`App` owns it); cast matches the manifest `android:name=".App"`. */
    private val serverLifecycle: ServerLifecycle
        get() = (application as App).serverLifecycle

    /**
     * POST_NOTIFICATIONS (API 33+) is requested, never awaited: the FGS starts
     * regardless (issue #12 — a refusal hides the notification but must not
     * break file transfer).
     */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                android.util.Log.i(TAG, "POST_NOTIFICATIONS denied — server runs without notification")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The start itself lives in onStart() (issue #13): it runs after every
        // onCreate, so one place covers the first open, a reopen after the
        // idle-timer stopped the server (the activity usually survives in the
        // background, so onCreate never fires again), and a restore after
        // process death. What belongs here is the fresh-open signal: a new
        // instance (savedInstanceState == null) clears an explicit Stop — the
        // notification button holds the server down only until the app is
        // opened anew. Recreation (rotation) skips it: the service survives
        // config changes and an explicit stop must survive them too.
        if (savedInstanceState == null) {
            serverLifecycle.onFreshOpen()
        }
        // POST_NOTIFICATIONS exists only from API 33 (issue #28 §1): on Android 12
        // the permission is unknown — checkSelfPermission would answer DENIED and
        // launch() would fail, so the request is gated by the SDK version.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            DconnectTheme {
                // The factory wires the screen to the process-wide deps (App):
                // `application as App` is the same cast MainActivity already
                // uses for serverLifecycle — the manifest fixes `.App`.
                MainScreen(
                    factory = (application as App).mainViewModelFactory,
                    // Screen visibility for the file-list refresh (review of
                    // PR #35): passed explicitly instead of a CompositionLocal
                    // — this activity is the only host of the composable.
                    lifecycle = lifecycle,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // FR-1.1 / issue #13: opening the activity starts the server without a
        // button — via ServerService (issue #12) so it survives minimizing.
        // shouldStartOnOpen() answers no only when the server already runs or
        // the user stopped it explicitly; an idle-stop therefore restarts on
        // reopen (≤ 2 s budget — startForegroundService runs while the app is
        // foreground, which Android 12+ allows), while an explicit Stop holds
        // until a fresh open clears it in onCreate above. Gated on
        // savedInstanceState != null? No — onStart also runs right after a fresh
        // onCreate; the gate is idempotent (Running/Starting → no-op) and FIFO
        // on the lifecycle thread makes a repeated request harmless.
        if (serverLifecycle.shouldStartOnOpen()) {
            ContextCompat.startForegroundService(this, ServerService.startIntent(this))
        }
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}

/**
 * The single screen of the app (spec #1 «UI приложения», issue #16): status,
 * address, the honest network warning, the picker, the file list and the
 * last-activity line — in the order the spec mock lists them.
 *
 * All state lives in [MainViewModel] (StateFlow) and is collected here, so a
 * rotation re-creates this composable with the same ViewModel and nothing on
 * screen resets (issue #16 criterion «Поворот экрана не сбрасывает состояние»).
 *
 * [lifecycle] gates the periodic file-list refresh: `ON_START` starts it,
 * `ON_STOP` stops it — the ViewModel outlives the screen, so without the gate
 * the 2 s loop would keep hitting `SharedPreferences` + `MediaStore` in the
 * background (review of PR #35, blocker; the battery goal of issue #13).
 */
@Composable
fun MainScreen(
    factory: ViewModelProvider.Factory,
    lifecycle: Lifecycle,
) {
    val context = LocalContext.current
    val viewModel: MainViewModel = viewModel(factory = factory)

    DisposableEffect(lifecycle) {
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> viewModel.startFileRefresh()
                    Lifecycle.Event.ON_STOP -> viewModel.stopFileRefresh()
                    else -> Unit
                }
            }
        lifecycle.addObserver(observer)
        // The activity is already STARTED when this composable first runs, and
        // LifecycleRegistry replays the current state to a new observer — the
        // first refresh therefore starts right here, not at the next resume.
        onDispose { lifecycle.removeObserver(observer) }
    }

    val status by viewModel.status.collectAsState()
    val files by viewModel.files.collectAsState()
    val lastActivitySeconds by viewModel.lastActivitySeconds.collectAsState()
    val nameConflict by viewModel.nameConflict.collectAsState()

    // FR-4.1: OpenDocument(multiple) — the SAF grant is not persisted, the
    // ViewModel copies every pick into cacheDir/outgoing/ immediately.
    val addFilesLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            viewModel.addFiles(uris)
        }

    // The stub paints the themed screen background explicitly (checked on the
    // device, PR #33): a bare `Surface { … }` wraps the text only, so the
    // system window background (#FAFAFA) showed instead of the palette
    // `background` (#F7F7F8). contentColorFor(background) supplies onBackground.
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = 20.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "status") {
                StatusCard(
                    status = status,
                    onStop = viewModel::stopServer,
                    onRetry = viewModel::retryStart,
                )
            }

            // FR-1.4: no address is shown as working while the server is not
            // Running — the card exists only with a live Running snapshot.
            val addresses = (status as? ServerStatus.Running)?.addresses
            if (addresses != null) {
                item(key = "address") {
                    AddressCard(addresses = addresses, onResetId = viewModel::resetAppId)
                }
            }

            if (nameConflict) {
                item(key = "name-conflict") { NameConflictWarning() }
            }
            item(key = "network-warning") { NetworkWarning() }
            item(key = "add-file") {
                DconnectButton(
                    text = stringResource(R.string.add_file),
                    onClick = { addFilesLauncher.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item(key = "files-title") { FilesSectionTitle() }

            if (files.isEmpty()) {
                item(key = "files-empty") { EmptyFilesState() }
            } else {
                items(files, key = { it.id }) { file ->
                    FileRow(
                        file = file,
                        onOpen = {
                            val intent = viewModel.openFileIntent(file)
                            if (intent != null) {
                                // The chooser never throws; a missing viewer is the
                                // system's own message, not a crash.
                                runCatching { context.startActivity(intent) }
                            }
                        },
                        onHide = { viewModel.hide(file) },
                    )
                }
            }

            val seconds = lastActivitySeconds
            if (seconds != null) {
                item(key = "last-activity") { LastActivityRow(seconds) }
            }
        }
    }
}

/** FR-6.3 — the honest warning, always visible (`.warning` of the page). */
@Composable
private fun NetworkWarning() {
    Text(
        text = stringResource(R.string.network_warning),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
    )
}

/** FR-2.4 (issue #14): a forced id regeneration has to reach the user. */
@Composable
private fun NameConflictWarning() {
    Text(
        text = stringResource(R.string.name_conflict_warning),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
    )
}

/** «Последняя активность: N сек назад» — from ServerLifecycle, ticking in the ViewModel. */
@Composable
private fun LastActivityRow(seconds: Int) {
    Text(
        text = stringResource(R.string.last_activity, seconds),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
}
