package com.flitio.server

import android.os.Build
import com.flitio.BuildConfig
import com.flitio.storage.FileStore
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
 *   "files":{"incoming":N,"outgoing":M}, "version":…,
 *   "maxFileSize":… }
 * ```
 *
 * `maxFileSize` (issue #42) is [FileStore.MAX_FILE_SIZE] — the per-file upload
 * limit in bytes; the page checks `file.size` against it *before* sending, so a
 * too-large file fails in the queue instead of after a full upload.
 *
 * Timestamps are epoch millis (issue default). The file counts come from the
 * injected [FileStore] (issue #28 §3), port/addresses/timestamps from the
 * injected [StatusProvider] (the running engine) — `addresses[]` is built from
 * the live [com.flitio.network.Addresses] model (issue #14): the `.local`
 * target only while mDNS advertises it, `IP:port` otherwise/always (FR-2.3),
 * never the bind address `0.0.0.0`.
 * `serverStartedAt`/`lastActivityAt` also feed the idle-timer of [ServerLifecycle].
 * `GET /status` counts as activity (FR-5.2) — the activity interceptor runs
 * before routing, so an open tab polling this endpoint keeps the server awake.
 */
fun Routing.statusHandler(
    repository: FileStore,
    status: StatusProvider,
) {
    get("/status") {
        val visible = repository.getVisibleFiles()
        val addressArray = JSONArray()
        status.addresses.advertised().forEach { addressArray.put(it) }

        val files =
            JSONObject()
                .put("incoming", visible.count { it.direction == FileStore.DIRECTION_INCOMING })
                .put("outgoing", visible.count { it.direction == FileStore.DIRECTION_OUTGOING })

        call.respondJson(
            HttpStatusCode.OK,
            JSONObject()
                .put("status", "running")
                .put("device", Build.MODEL)
                .put("port", status.port)
                .put("addresses", addressArray)
                .put("serverStartedAt", status.serverStartedAtMillis)
                .put("lastActivityAt", status.lastActivityAtMillis)
                .put("files", files)
                .put("version", BuildConfig.VERSION_NAME)
                .put("maxFileSize", FileStore.MAX_FILE_SIZE),
        )
    }
}
