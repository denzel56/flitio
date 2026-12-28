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
 * `GET /status` (spec #1, issue #11) — polling endpoint for the browser tab: status, device, port, addresses[] (live #14 model, `.local` only while advertised), timestamps (epoch millis), file counts, `version`,
 * `maxFileSize` (#42, checked before upload). Counts as activity (FR-5.2) — an open polling tab keeps the server awake.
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
