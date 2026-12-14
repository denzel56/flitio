package com.flitio.ui.components

import com.flitio.R
import com.flitio.network.Addresses
import com.flitio.server.ServerErrorCode
import com.flitio.server.ServerStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/** Any address will do — the mapping never looks at it. */
private val TEST_ADDRESSES = Addresses(localName = "flitio-test.local", ipv4 = "192.168.1.10", port = 17321)

/**
 * Issue #16: the StatusCard maps states and start failures to `strings.xml`
 * **by type** — `ServerStartException.PortInUse` already became
 * [ServerErrorCode.PORT_IN_USE] in #3, and the review of PR #20 forbids going
 * back to matching on an exception message.
 *
 * `Running` maps to `status_active` («Активен») since the #58 redesign — the
 * screen says what the mock says, while the FGS notification keeps
 * `server_started` (covered by `ServerServiceNotificationTest`).
 */
class StatusMappingTest {
    @Test
    fun `every server status has its own string`() {
        assertEquals(R.string.status_idle, statusLabelRes(ServerStatus.Idle))
        assertEquals(R.string.status_starting, statusLabelRes(ServerStatus.Starting))
        assertEquals(R.string.status_active, statusLabelRes(ServerStatus.Running(port = 17321, addresses = TEST_ADDRESSES)))
        assertEquals(R.string.status_stopping, statusLabelRes(ServerStatus.Stopping))
    }

    @Test
    fun `start errors map by code, not by message`() {
        assertEquals(
            R.string.error_port_in_use,
            statusLabelRes(ServerStatus.Error(ServerErrorCode.PORT_IN_USE)),
        )
        assertEquals(
            R.string.error_already_running,
            statusLabelRes(ServerStatus.Error(ServerErrorCode.ALREADY_RUNNING)),
        )
        assertEquals(
            R.string.error_unknown,
            statusLabelRes(ServerStatus.Error(ServerErrorCode.UNKNOWN)),
        )
    }
}
