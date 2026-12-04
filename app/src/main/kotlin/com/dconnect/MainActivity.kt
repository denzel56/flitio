package com.dconnect

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import com.dconnect.server.ServerService
import com.dconnect.ui.theme.DconnectTheme

class MainActivity : ComponentActivity() {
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
        // FR-1.1: opening the activity starts the server — through ServerService
        // (issue #12) so it survives minimizing. Idle handling belongs to #13.
        // savedInstanceState == null: skip on recreation (rotation) — the service
        // survives config changes, re-issuing would only repeat an idempotent
        // start command (review #6). An explicit stop stays stopped until a fresh
        // open of the activity.
        if (savedInstanceState == null) {
            ContextCompat.startForegroundService(this, ServerService.startIntent(this))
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

    companion object {
        private const val TAG = "MainActivity"
    }
}

@Composable
fun MainScreen() {
    Surface {
        Text(stringResource(R.string.app_name))
    }
}
