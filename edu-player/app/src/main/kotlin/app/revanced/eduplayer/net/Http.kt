package app.revanced.eduplayer.net

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

/**
 * Shared JSON request-body helper. Every AI/YouTube client posts JSON through
 * this so content type handling stays consistent (and so no file re-invents
 * the extension and accidentally shadows OkHttp's own).
 */
fun String.jsonBody(): RequestBody = toRequestBody(JSON_MEDIA)
