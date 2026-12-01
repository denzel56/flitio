package com.dconnect.server

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import org.json.JSONObject

/**
 * JSON error answer for the HTTP API (spec #1): machine-readable snake_case code
 * only — no `message`, no human text, no stack traces. Clients map the code to a
 * localized string; unknown codes fall back to generic text.
 *
 * `Cache-Control: no-store` is added globally by [installNoStore], so error
 * answers carry it without per-handler work.
 */
internal suspend fun ApplicationCall.respondApiError(
    status: HttpStatusCode,
    code: String,
) = respondText(JSONObject().put("error", code).toString(), ContentType.Application.Json, status)

/** Success JSON answer (`application/json` + the given status). */
internal suspend fun ApplicationCall.respondJson(
    status: HttpStatusCode,
    json: JSONObject,
) = respondText(json.toString(), ContentType.Application.Json, status)
