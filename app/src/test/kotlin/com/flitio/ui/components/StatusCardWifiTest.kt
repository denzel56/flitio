package com.flitio.ui.components

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.flitio.R
import com.flitio.network.Addresses
import com.flitio.server.ServerStatus
import com.flitio.ui.theme.FlitioTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Issue #79: while Wi-Fi is off the connection card must show **no address**
 * — even a plausible-looking one is unreachable from the computer (a mobile
 * carrier IP lives behind a NAT in another network) — and asks for Wi-Fi
 * instead. The flag travels `NetworkMonitor.wifiState` → `Addresses.wifiOff`
 * → `ServerStatus.Running`, so the card is driven here with both values of
 * that flag; the advertiser's half (empty `ipv4`, flag set on `NoWifi`) is
 * covered by `MdnsAdvertiserTest`.
 */
@RunWith(RobolectricTestRunner::class)
class StatusCardWifiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val app: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun card(status: ServerStatus) {
        composeRule.setContent {
            FlitioTheme {
                StatusCard(
                    status = status,
                    onResetId = {},
                    onStart = {},
                    onStop = {},
                    onRetry = {},
                )
            }
        }
    }

    @Test
    fun `wifi off shows the turn-on-wifi line instead of any address`() {
        // A non-null name and a non-empty IP on purpose: the wifi-off state
        // must win over both, not merely coincide with an empty address.
        val addresses =
            Addresses(
                localName = "flitio-test.local",
                ipv4 = "10.23.45.67",
                port = 17321,
                wifiOff = true,
            )
        card(ServerStatus.Running(port = 17321, addresses = addresses))

        composeRule.onNodeWithText(app.getString(R.string.wifi_off_title)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.wifi_off_hint)).assertIsDisplayed()
        composeRule.onNodeWithText("flitio-test.local:17321").assertDoesNotExist()
        composeRule.onNodeWithText("10.23.45.67:17321").assertDoesNotExist()
    }

    @Test
    fun `wifi on shows the address and no wifi-off line`() {
        val addresses = Addresses(localName = "flitio-test.local", ipv4 = "192.168.1.10", port = 17321)
        card(ServerStatus.Running(port = 17321, addresses = addresses))

        composeRule.onNodeWithText("flitio-test.local:17321").assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.wifi_off_title)).assertDoesNotExist()
        composeRule.onNodeWithText(app.getString(R.string.wifi_off_hint)).assertDoesNotExist()
    }
}
