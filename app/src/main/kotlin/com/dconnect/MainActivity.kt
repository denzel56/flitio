package com.dconnect

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import com.dconnect.server.ServerLifecycle
import com.dconnect.server.ServerService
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
                MainScreen()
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

@Composable
fun MainScreen() {
    // The stub paints the themed screen background explicitly (checked on the
    // device, PR #33): a bare `Surface { … }` wraps the text only, so the
    // system window background (#FAFAFA) showed instead of the palette
    // `background` (#F7F7F8). contentColorFor(background) supplies onBackground.
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Text(stringResource(R.string.app_name))
    }
}
