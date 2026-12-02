package com.dconnect.server

import android.os.Build
import com.dconnect.BuildConfig
import com.dconnect.storage.FileRepository
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Routing
import io.ktor.server.routing.get
import org.json.JSONArray
import org.json.JSONObject

/**
 * `GET /status` (spec #1, issue #11) — polling endpoint for the browser tab:
 *
 * ```
 * { "status":"running", "device":…, "port":…, "addresses":[…],
 *   "serverStartedAt":…, "lastActivityAt":…,
 *   "files":{"incoming":N,"outgoing":M}, "version":… }
 * ```
 *
 * Timestamps are epoch millis (issue default). `addresses` and the timestamps
 * are supplied by [ServerEngine] — until #14 the list is a `.local` stub, never
 * the bind address `0.0.0.0` (see `ServerEngine.addresses`).
 * `serverStartedAt`/`lastActivityAt` also feed the idle-timer of #13.
 * `GET /status` counts as activity (FR-5.2) — the activity interceptor runs
 * before routing, so #13 must not let a background tab's polling keep the
 * server awake forever.
 */
fun Routing.statusHandler(
    repository: FileRepository,
    port: Int,
    addresses: () -> List<String>,
    startedAt: () -> Long,
    lastActivityAt: () -> Long,
) {
    get("/status") {
        val visible = repository.getVisibleFiles()
        val addressArray = JSONArray()
        addresses().forEach { addressArray.put(it) }

        val files =
            JSONObject()
                .put("incoming", visible.count { it.direction == FileRepository.DIRECTION_INCOMING })
                .put("outgoing", visible.count { it.direction == FileRepository.DIRECTION_OUTGOING })

        call.respondJson(
            HttpStatusCode.OK,
            JSONObject()
                .put("status", "running")
                .put("device", Build.MODEL)
                .put("port", port)
                .put("addresses", addressArray)
                .put("serverStartedAt", startedAt())
                .put("lastActivityAt", lastActivityAt())
                .put("files", files)
                .put("version", BuildConfig.VERSION_NAME),
        )
    }
}
