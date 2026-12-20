package com.teatv.app.auth

import android.annotation.SuppressLint
import android.content.Context
import java.util.UUID

class TokenStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("teatv_auth", Context.MODE_PRIVATE)

    @SuppressLint("ApplySharedPref")
    private fun putSync(key: String, value: String?) {
        prefs.edit().putString(key, value).commit()
    }

    @SuppressLint("ApplySharedPref")
    private fun putLongSync(key: String, value: Long) {
        prefs.edit().putLong(key, value).commit()
    }

    /** Веб-кука auth-token: для GQL, баллов, spade, PubSub. */
    var accessToken: String?
        get() = prefs.getString("access_token", null)
        set(value) = putSync("access_token", value)

    /** OAuth-токен своей заявки (implicit flow): для Helix и EventSub. */
    var helixToken: String?
        get() = prefs.getString("helix_token", null)
        set(value) = putSync("helix_token", value)

    /** Токен Client-Integrity, полученный браузерной сессией WebView (Kasada/KPSDK). */
    var clientIntegrity: String?
        get() = prefs.getString("client_integrity", null)
        set(value) = putSync("client_integrity", value)

    var clientIntegrityExp: Long
        get() = prefs.getLong("client_integrity_exp", 0L)
        set(value) = putLongSync("client_integrity_exp", value)

    var clientIntegrityCid: String?
        get() = prefs.getString("client_integrity_cid", null)
        set(value) = putSync("client_integrity_cid", value)

    val isLoggedIn: Boolean
        get() = !accessToken.isNullOrBlank() && !helixToken.isNullOrBlank()

    val hasWebSession: Boolean
        get() = !accessToken.isNullOrBlank()

    var userId: String?
        get() = prefs.getString("user_id", null)
        set(value) = putSync("user_id", value)

    var userLogin: String?
        get() = prefs.getString("user_login", null)
        set(value) = putSync("user_login", value)

    var userDisplayName: String?
        get() = prefs.getString("user_display_name", null)
        set(value) = putSync("user_display_name", value)

    var deviceId: String
        get() = prefs.getString("device_id", null)?.takeIf { it.isNotBlank() } ?: run {
            val v = UUID.randomUUID().toString()
            putSync("device_id", v)
            v
        }
        set(value) {
            if (value.isNotBlank()) putSync("device_id", value)
        }

    fun validClientIntegrity(clientId: String): String? {
        val tok = clientIntegrity ?: return null
        if (tok.isBlank()) return null
        val cid = clientIntegrityCid
        if (!cid.isNullOrBlank() && cid != clientId) return null
        if (System.currentTimeMillis() >= clientIntegrityExp) return null
        return tok
    }

    @SuppressLint("ApplySharedPref")
    fun saveClientIntegrity(token: String, expirationMs: Long, clientId: String, deviceIdUsed: String? = null) {
        if (token.isBlank()) return
        val editor = prefs.edit()
            .putString("client_integrity", token)
            .putLong("client_integrity_exp", expirationMs)
            .putString("client_integrity_cid", clientId)
        if (!deviceIdUsed.isNullOrBlank()) {
            editor.putString("device_id", deviceIdUsed)
        }
        editor.commit()
    }

    @SuppressLint("ApplySharedPref")
    fun clearClientIntegrity() {
        prefs.edit()
            .remove("client_integrity")
            .remove("client_integrity_exp")
            .remove("client_integrity_cid")
            .commit()
    }

    @SuppressLint("ApplySharedPref")
    fun clear(context: Context) {
        prefs.edit()
            .remove("access_token")
            .remove("helix_token")
            .remove("client_integrity")
            .remove("client_integrity_exp")
            .remove("client_integrity_cid")
            .remove("user_id")
            .remove("user_login")
            .remove("user_display_name")
            .commit()

        // Полная очистка веб-куки при выходе из аккаунта
        android.webkit.CookieManager.getInstance().removeAllCookies(null)
        android.webkit.CookieManager.getInstance().flush()
    }
}
