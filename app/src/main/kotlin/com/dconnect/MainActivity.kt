package com.dconnect

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.dconnect.ui.theme.DconnectTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // FR-1.1: opening the activity starts the server automatically.
        // Bind happens off the main thread (NFR: network off the main thread).
        // Lifecycle/idle handling belongs to #12/#13.
        Thread({ (application as App).startServer() }, "dconnect-server-start").start()
        setContent {
            DconnectTheme {
                MainScreen()
            }
        }
    }
}

@Composable
fun MainScreen() {
    Surface {
        Text(stringResource(R.string.app_name))
    }
}
