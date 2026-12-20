package com.teatv.app.auth

import com.teatv.app.chat.points.PointsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

data class IntegrityResult(
    val code: Int,
    val body: String,
    val token: String?,
    val expirationMs: Long
) {
    val ok: Boolean get() = code in 200..299 && !token.isNullOrBlank()
}

/** Фоновой генератор Client-Integrity + GQL с ним (через DoH-клиент). */
class TwitchIntegrity(private val client: OkHttpClient = PointsRepository.httpClient()) {

    companion object {
        private const val WEB_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36" +
                    " (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"
    }

    suspend fun fetchIntegrity(token: String?, clientId: String, deviceId: String): IntegrityResult =
        withContext(Dispatchers.IO) {
            val isWeb = clientId == TwitchAuth.WEB_CLIENT_ID
            val body = if (isWeb) {
                "{}"
            } else {
                JSONObject().apply {
                    put("device_id", deviceId)
                    put("platform", "android")
                    put("workflow", "android_app")
                }.toString()
            }
            val req = Request.Builder()
                .url("https://gql.twitch.tv/integrity")
                .post(body.toRequestBody("application/json".toMediaType()))
                .header("Client-ID", clientId)
                .apply {
                    if (!token.isNullOrBlank()) header("Authorization", "OAuth $token")
                    if (isWeb) {
                        header("Origin", "https://www.twitch.tv")
                        header("Referer", "https://www.twitch.tv/")
                    }
                }
                .header("X-Device-Id", deviceId)
                .header("User-Agent", if (isWeb) WEB_UA else TwitchAuth.ANDROID_USER_AGENT)
                .build()
            client.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@use IntegrityResult(resp.code, rawBody, null, 0L)
                }
                val parsed = runCatching { JSONObject(rawBody) }.getOrNull()
                val tok = parsed?.optString("token")?.takeIf { it.isNotBlank() }
                val exp = parsed?.optLong("expiration", 0L) ?: 0L
                IntegrityResult(resp.code, rawBody, tok, exp)
            }
        }

    suspend fun raw(token: String?, clientId: String, deviceId: String): String =
        fetchIntegrity(token, clientId, deviceId).body

    suspend fun gql(
        token: String,
        clientId: String,
        deviceId: String,
        integrity: String,
        jsonBody: String
    ): String =
        withContext(Dispatchers.IO) {
            val isWeb = clientId == TwitchAuth.WEB_CLIENT_ID
            val req = Request.Builder()
                .url("https://gql.twitch.tv/gql")
                .post(jsonBody.toRequestBody("application/json".toMediaType()))
                .header("Client-ID", clientId)
                .header("Authorization", "OAuth $token")
                .header("X-Device-Id", deviceId)
                .apply {
                    if (integrity.isNotBlank()) header("Client-Integrity", integrity)
                    if (isWeb) {
                        header("Origin", "https://www.twitch.tv")
                        header("Referer", "https://www.twitch.tv/")
                    }
                }
                .header("User-Agent", if (isWeb) WEB_UA else TwitchAuth.ANDROID_USER_AGENT)
                .build()
            client.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful && rawBody.isBlank()) {
                    return@use JSONObject()
                        .put("error", "HTTP ${resp.code}")
                        .put("status", resp.code)
                        .toString()
                }
                rawBody
            }
        }
}