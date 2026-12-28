package com.flitio

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.flitio.server.ServerLifecycle
import com.flitio.server.ServerService
import com.flitio.server.ServerStatus
import com.flitio.ui.MainViewModel
import com.flitio.ui.components.FilesCard
import com.flitio.ui.components.FlitioButton
import com.flitio.ui.components.FlitioButtonStyle
import com.flitio.ui.components.StatusCard
import com.flitio.ui.theme.FlitioTheme

class MainActivity : ComponentActivity() {
    /** The process-wide lifecycle (`App` owns it); cast matches the manifest `android:name=".App"`. */
    private val serverLifecycle: ServerLifecycle
        get() = (application as App).serverLifecycle

    /**
     * POST_NOTIFICATIONS (API 33+): requested, never awaited — a refusal hides
     * the notification but must not break transfer (issue #12).
     */
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                android.util.Log.i(TAG, "POST_NOTIFICATIONS denied — server runs without notification")
            }
        }

    /**
     * ACCESS_LOCAL_NETWORK (issue #32): requested, never awaited — a refusal
     * becomes the honest warning row, not a crash or a dead address.
     */
    private val localNetworkPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                android.util.Log.i(TAG, "ACCESS_LOCAL_NETWORK denied — IP fallback only, incoming connections blocked")
            }
            mainViewModel.onLocalNetworkPermissionResult(granted)
        }

    /**
     * The screen's ViewModel — same instance [MainScreen] uses; held only to
     * feed the ACCESS_LOCAL_NETWORK result into it (issue #32).
     */
    private val mainViewModel: MainViewModel
        get() =
            ViewModelProvider(this, (application as App).mainViewModelFactory)
                .get(MainViewModel::class.java)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // issue #48: edge-to-edge + dark system-bar icons: bars are transparent,
        // and the app is light-only (spec #1), so the appearance is forced, not
        // auto-detected from the system uiMode.
        WindowCompat.enableEdgeToEdge(window)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        // Start lives in onStart() (issue #13); here only the fresh-open signal:
        // a new instance clears an explicit Stop — the notification button holds
        // the server down until the app is opened anew. Rotation skips it: an
        // explicit stop must survive config changes.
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
        // ACCESS_LOCAL_NETWORK exists only from API 37 (issue #32) — gated by the
        // SDK version like POST_NOTIFICATIONS above. `null` = no answer yet: a
        // reopen after a refusal must not re-prompt (the system auto-denies it
        // anyway — REASON_AUTO_DENIED).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
            mainViewModel.localNetworkGranted.value == null
        ) {
            localNetworkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
        setContent {
            FlitioTheme {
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

    override fun onResume() {
        super.onResume()
        // issue #32: ACCESS_LOCAL_NETWORK can be granted in Settings while the
        // app is backgrounded — re-read on every return so the warning row
        // clears with the permission (a pending first request stays pending:
        // refresh never overwrites `null` with a denial).
        mainViewModel.refreshLocalNetworkPermission()
    }

    override fun onStart() {
        super.onStart()
        // FR-1.1 / issue #13: opening the activity starts the server (via
        // ServerService, issue #12). shouldStartOnOpen() = no only when already
        // running or explicitly stopped: an idle-stop restarts on reopen, an
        // explicit Stop holds until a fresh open clears it in onCreate.
        if (serverLifecycle.shouldStartOnOpen()) {
            ContextCompat.startForegroundService(this, ServerService.startIntent(this))
        }
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}

/**
 * The single screen (spec #1 «UI приложения», issue #16): state lives in [MainViewModel], so a rotation resets nothing; [lifecycle]
 * gates the 2 s file-list refresh (`ON_START`/`ON_STOP`) — else it runs in the background (PR #35 blocker, issue #13 battery).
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
    // issue #32: `null` = no answer yet (or Android 12–16), `false` = refused
    // on Android 17+ — only `false` paints the warning row.
    val localNetworkGranted by viewModel.localNetworkGranted.collectAsState()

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
            // issue #48: edge-to-edge lets the list draw behind the transparent
            // bars — safe-drawing insets keep content out of them; only content
            // is inset, the background Surface still paints behind the bars.
            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
            contentPadding = PaddingValues(start = 16.dp, top = 20.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Block 1 of issue #58 — connection card: status, address, actions.
            // The server control lives inside it now (issue #63, variant A).
            item(key = "status") {
                StatusCard(
                    status = status,
                    onResetId = viewModel::resetAppId,
                    // issue #60: a manual start/retry must also (re)create the FGS
                    // session — after a stop the service is destroyed, and
                    // `lifecycle.start()` alone would run unnotified; the call is
                    // idempotent with a live service, so the two may overlap.
                    onStart = {
                        ContextCompat.startForegroundService(context, ServerService.startIntent(context))
                        viewModel.startServer()
                    },
                    onStop = viewModel::stopServer,
                    onRetry = {
                        ContextCompat.startForegroundService(context, ServerService.startIntent(context))
                        viewModel.retryStart()
                    },
                )
            }

            // Warnings sit between block 1 and block 3: the mock's own five
            // blocks stay adjacent, and every "something is wrong" row is
            // grouped. (Block 2 of the mock — the server-control pill — moved
            // into the card by issue #63.)
            if (nameConflict) {
                item(key = "name-conflict") { NameConflictWarning() }
            }
            // issue #32: the honest status after a refused ACCESS_LOCAL_NETWORK
            // — the system blocks the PC's incoming connections, so the screen
            // says it instead of showing an address nothing can reach.
            if (localNetworkGranted == false) {
                item(key = "local-network-permission") { LocalNetworkPermissionWarning() }
            }
            // Issue #45: the first thing every new user hits on the PC is the
            // certificate interstitial — explained while the address is live.
            if (status is ServerStatus.Running) {
                item(key = "tls-hint") { TlsCertWarning() }
            }
            // Block 3 — the informational plate (spec FR-6.3).
            item(key = "network-warning") { NetworkWarning() }
            // Block 4 — add a file from the phone: the app's main action,
            // the soft blue pill `.btn-accent` in pale form (issue #77 —
            // the owner's redesign supersedes the mock's white one).
            item(key = "add-file") {
                FlitioButton(
                    text = stringResource(R.string.add_file),
                    style = FlitioButtonStyle.AccentSoft,
                    icon = Icons.Rounded.Add,
                    onClick = { addFilesLauncher.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            // Block 5 — the list card: title, rows (or empty state) and the
            // «Последняя активность» footer inside one card (issue #58).
            item(key = "files") {
                FilesCard(
                    files = files,
                    lastActivitySeconds = lastActivitySeconds,
                    onOpen = { file ->
                        val intent = viewModel.openFileIntent(file)
                        if (intent != null) {
                            // The chooser never throws; a missing viewer is the
                            // system's own message, not a crash.
                            runCatching { context.startActivity(intent) }
                        }
                    },
                    onHide = viewModel::hide,
                )
            }
        }
    }
}

/**
 * FR-6.3 — the honest warning, always visible (#58 block 3): grey plate (`surfaceContainerHigh` #F2F2F4), 16 dp, `i` icon —
 * #58 answer 1 keeps it grey (no such hex in the palette); `#6E6E73` on it is 4.6:1 contrast.
 */
@Composable
private fun NetworkWarning() = InfoPlate(Icons.Rounded.Info, R.string.network_warning)

/**
 * Issue #45 — the self-signed-certificate note shown while the server runs:
 * the two clicks past the browser warning (owner's wording), grey plate as [NetworkWarning].
 */
@Composable
private fun TlsCertWarning() = InfoPlate(Icons.Rounded.Lock, R.string.tls_cert_warning)

/**
 * Shared grey plate behind [NetworkWarning] and [TlsCertWarning]:
 * `surfaceContainerHigh` (#F2F2F4), 16 dp, icon + grey text (#58 answer 1).
 */
@Composable
private fun InfoPlate(
    icon: ImageVector,
    textRes: Int,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surfaceContainerHigh,
                    MaterialTheme.shapes.medium,
                ).padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = icon,
            // Decorative: the sentence next to it carries the meaning.
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = stringResource(textRes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            // The mock sets this copy on two lines; `weight` lets it wrap
            // instead of pushing the plate sideways.
            modifier = Modifier.weight(1f),
        )
    }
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

/**
 * Issue #32 — honest status after a refused `ACCESS_LOCAL_NETWORK`: the system
 * blocks incoming PC connections; the way out is Settings (re-prompt auto-denied).
 */
@Composable
private fun LocalNetworkPermissionWarning() {
    val context = LocalContext.current
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.local_network_permission_denied),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        FlitioButton(
            text = stringResource(R.string.open_settings),
            onClick = {
                // The settings page for this app; a failure (no settings UI
                // on a stripped-down ROM) must not crash the screen.
                runCatching {
                    context.startActivity(
                        Intent(
                            // android.provider.Settings — `Intent` itself has no
                            // ACTION_APPLICATION_DETAILS_SETTINGS in compileSdk 37.
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}"),
                        ),
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
