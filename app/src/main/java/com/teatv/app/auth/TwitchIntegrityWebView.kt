package com.teatv.app.auth

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.Keep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.resume

data class WebIntegrityToken(
    val token: String,
    val expirationMs: Long,
    val clientId: String,
    val deviceId: String?
)

class TwitchIntegrityWebView(private val context: Context) {

    private var cachedToken: String? = null
    private var tokenExpiry: Long = 0L
    private var cachedDeviceId: String? = null
    private val tokenLifetimeMs = 3 * 60 * 60 * 1000L
    private val mutex = Mutex()

    companion object {
        private const val TAG = "TeaTV-Integrity"
        private const val JS_INTERFACE = "IntegrityInterface"
        private const val WEB_CID = TwitchAuth.WEB_CLIENT_ID
        private const val WEB_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36" +
                    " (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"
    }

    suspend fun getToken(
        accessToken: String? = null,
        deviceId: String? = null,
        forceRefresh: Boolean = false
    ): WebIntegrityToken? = mutex.withLock {
        if (!forceRefresh && !cachedToken.isNullOrBlank() && System.currentTimeMillis() < tokenExpiry) {
            return@withLock WebIntegrityToken(cachedToken!!, tokenExpiry, WEB_CID, cachedDeviceId)
        }
        return@withLock withContext(Dispatchers.Main) {
            runIntegrityWebView(accessToken, deviceId)
        }
    }

    /** Fallback: выполнить GQL-запрос прямо из браузерного контекста www.twitch.tv (с KPSDK). */
    suspend fun executeWebGql(
        accessToken: String,
        deviceId: String?,
        jsonBody: String
    ): String? = mutex.withLock {
        withContext(Dispatchers.Main) {
            runWebGqlInWebView(accessToken, deviceId, jsonBody)
        }
    }

    private fun seedAuthCookies(accessToken: String?, deviceId: String?) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        if (!accessToken.isNullOrBlank()) {
            cm.setCookie(
                "https://www.twitch.tv",
                "auth-token=$accessToken; Domain=.twitch.tv; Path=/; Secure; SameSite=Lax"
            )
        }
        if (!deviceId.isNullOrBlank()) {
            cm.setCookie(
                "https://www.twitch.tv",
                "unique_id=$deviceId; Domain=.twitch.tv; Path=/; Secure; SameSite=Lax"
            )
        }
        cm.flush()
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private suspend fun runIntegrityWebView(
        accessToken: String?,
        deviceId: String?
    ): WebIntegrityToken? = suspendCancellableCoroutine { cont ->
        val mainHandler = Handler(Looper.getMainLooper())
        var webView: WebView? = null
        var finished = false

        fun finish(result: WebIntegrityToken?) {
            if (finished) return
            finished = true
            mainHandler.removeCallbacksAndMessages(null)
            if (result != null) {
                cachedToken = result.token
                tokenExpiry = result.expirationMs
                cachedDeviceId = result.deviceId ?: deviceId
            }
            destroySafe(webView)
            webView = null
            if (cont.isActive) cont.resume(result)
        }

        cont.invokeOnCancellation {
            mainHandler.post {
                if (!finished) {
                    finished = true
                    mainHandler.removeCallbacksAndMessages(null)
                    destroySafe(webView)
                    webView = null
                }
            }
        }

        try {
            seedAuthCookies(accessToken, deviceId)
            val wv = createHiddenWebView().apply {
                addJavascriptInterface(
                    object {
                        @Keep
                        @JavascriptInterface
                        fun onToken(token: String?, expirationMs: Long, did: String?) {
                            if (token.isNullOrBlank() || token.length < 20) return
                            val exp = if (expirationMs > System.currentTimeMillis()) {
                                expirationMs - 60_000L
                            } else {
                                System.currentTimeMillis() + tokenLifetimeMs
                            }
                            mainHandler.post {
                                finish(WebIntegrityToken(token, exp, WEB_CID, did?.takeIf { it.isNotBlank() }))
                            }
                        }

                        @Keep
                        @JavascriptInterface
                        fun onDone(token: String?, expirationMs: Long, did: String?) {
                            if (!token.isNullOrBlank() && token.length >= 20) {
                                onToken(token, expirationMs, did)
                            }
                        }
                    },
                    JS_INTERFACE
                )

                webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        view?.evaluateJavascript(buildSpyScript(accessToken, deviceId, triggerFetch = false), null)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        view?.evaluateJavascript(buildSpyScript(accessToken, deviceId, triggerFetch = false), null)
                        // Если Twitch сам не вызвал /integrity за 2.5с, инициируем вызов внутри KPSDK-сессии
                        mainHandler.postDelayed({
                            if (!finished) {
                                view?.evaluateJavascript(buildSpyScript(accessToken, deviceId, triggerFetch = true), null)
                            }
                        }, 2_500L)
                    }
                }
            }
            webView = wv
            wv.loadUrl("https://www.twitch.tv/directory/following")

            mainHandler.postDelayed({
                if (!finished) {
                    Log.w(TAG, "Integrity WebView timeout")
                    finish(null)
                }
            }, 12_000L)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create Integrity WebView", e)
            finish(null)
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private suspend fun runWebGqlInWebView(
        accessToken: String,
        deviceId: String?,
        jsonBody: String
    ): String? = suspendCancellableCoroutine { cont ->
        val mainHandler = Handler(Looper.getMainLooper())
        var webView: WebView? = null
        var sentGql = false
        var finished = false

        fun finish(resp: String?) {
            if (finished) return
            finished = true
            mainHandler.removeCallbacksAndMessages(null)
            destroySafe(webView)
            webView = null
            if (cont.isActive) cont.resume(resp)
        }

        cont.invokeOnCancellation {
            mainHandler.post {
                if (!finished) {
                    finished = true
                    mainHandler.removeCallbacksAndMessages(null)
                    destroySafe(webView)
                    webView = null
                }
            }
        }

        try {
            seedAuthCookies(accessToken, deviceId)
            val wv = createHiddenWebView().apply {
                addJavascriptInterface(
                    object {
                        @Keep
                        @JavascriptInterface
                        fun onToken(token: String?, expirationMs: Long, did: String?) {
                            if (token.isNullOrBlank() || token.length < 20) return
                            val exp = if (expirationMs > System.currentTimeMillis()) {
                                expirationMs - 60_000L
                            } else {
                                System.currentTimeMillis() + tokenLifetimeMs
                            }
                            cachedToken = token
                            tokenExpiry = exp
                            if (!did.isNullOrBlank()) cachedDeviceId = did
                        }

                        @Keep
                        @JavascriptInterface
                        fun onGqlResult(body: String?) {
                            mainHandler.post { finish(body) }
                        }
                    },
                    JS_INTERFACE
                )

                webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        view?.evaluateJavascript(buildSpyScript(accessToken, deviceId, triggerFetch = false), null)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        view?.evaluateJavascript(buildSpyScript(accessToken, deviceId, triggerFetch = false), null)
                        if (sentGql) return
                        sentGql = true
                        mainHandler.postDelayed({
                            if (!finished) {
                                view?.evaluateJavascript(buildExecuteGqlScript(accessToken, deviceId, jsonBody), null)
                            }
                        }, 2_200L)
                    }
                }
            }
            webView = wv
            wv.loadUrl("https://www.twitch.tv/directory/following")

            mainHandler.postDelayed({
                if (!finished) {
                    Log.w(TAG, "WebGql WebView timeout")
                    finish(null)
                }
            }, 14_000L)
        } catch (e: Exception) {
            Log.e(TAG, "Failed WebGql WebView", e)
            finish(null)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createHiddenWebView(): WebView = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.loadsImagesAutomatically = false
        settings.blockNetworkImage = true
        settings.userAgentString = WEB_UA
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
    }

    private fun buildSpyScript(accessToken: String?, deviceId: String?, triggerFetch: Boolean): String {
        val tokLit = JSONObject.quote(accessToken.orEmpty())
        val didLit = JSONObject.quote(deviceId.orEmpty())
        return """
            (function() {
                try {
                    if (!window.__teaIntegSpy) {
                        window.__teaIntegSpy = true;
                        var origFetch = window.fetch;
                        window.fetch = function(input, init) {
                            try {
                                var hdrs = (init && init.headers) ? init.headers : (input && input.headers ? input.headers : null);
                                if (hdrs) {
                                    var integ = (typeof hdrs.get === 'function') ? (hdrs.get('Client-Integrity') || hdrs.get('client-integrity')) : (hdrs['Client-Integrity'] || hdrs['client-integrity']);
                                    var did = (typeof hdrs.get === 'function') ? (hdrs.get('X-Device-Id') || hdrs.get('x-device-id')) : (hdrs['X-Device-Id'] || hdrs['x-device-id']);
                                    if (integ && integ.length > 20) {
                                        window.__teaLastInteg = integ;
                                        if (did) window.__teaLastDid = did;
                                        $JS_INTERFACE.onToken(integ, 0, did || '');
                                    }
                                }
                            } catch(e){}
                            return origFetch.apply(this, arguments).then(function(resp){
                                try {
                                    if (resp && resp.url && resp.url.indexOf('/integrity') >= 0) {
                                        resp.clone().json().then(function(j){
                                            if (j && j.token) {
                                                window.__teaLastInteg = j.token;
                                                $JS_INTERFACE.onToken(j.token, j.expiration || 0, window.__teaLastDid || '');
                                            }
                                        }).catch(function(){});
                                    }
                                } catch(e){}
                                return resp;
                            });
                        };
                    }
                    var raw = localStorage.getItem('integrity-token');
                    if (raw) {
                        try {
                            var obj = JSON.parse(raw);
                            if (obj && obj.token && (!obj.expiration || obj.expiration > Date.now())) {
                                window.__teaLastInteg = obj.token;
                                $JS_INTERFACE.onToken(obj.token, obj.expiration || 0, window.__teaLastDid || $didLit);
                                return;
                            }
                        } catch(e){}
                    }
                    if (${triggerFetch}) {
                        var h = { 'Client-ID': '$WEB_CID', 'Accept': 'application/json' };
                        if ($tokLit) h['Authorization'] = 'OAuth ' + $tokLit;
                        if ($didLit) h['X-Device-Id'] = $didLit;
                        fetch('https://gql.twitch.tv/integrity', { method: 'POST', headers: h, credentials: 'include', body: '{}' })
                            .then(function(r){ return r.json(); })
                            .then(function(j){
                                if (j && j.token) {
                                    $JS_INTERFACE.onToken(j.token, j.expiration || 0, $didLit);
                                }
                            }).catch(function(){});
                    }
                } catch(e){}
            })();
        """.trimIndent()
    }

    private fun buildExecuteGqlScript(accessToken: String, deviceId: String?, jsonBody: String): String {
        val tokLit = JSONObject.quote(accessToken)
        val didLit = JSONObject.quote(deviceId ?: cachedDeviceId ?: "")
        val bodyLit = JSONObject.quote(jsonBody)
        return """
            (function() {
                (async function() {
                    try {
                        var did = window.__teaLastDid || $didLit;
                        var h = {
                            'Client-ID': '$WEB_CID',
                            'Authorization': 'OAuth ' + $tokLit,
                            'Content-Type': 'application/json'
                        };
                        if (did) h['X-Device-Id'] = did;
                        var integ = window.__teaLastInteg || '';
                        if (!integ) {
                            try {
                                var raw = localStorage.getItem('integrity-token');
                                if (raw) {
                                    var parsed = JSON.parse(raw);
                                    if (parsed && parsed.token) integ = parsed.token;
                                }
                            } catch(e){}
                        }
                        if (!integ) {
                            try {
                                var ih = { 'Client-ID': '$WEB_CID', 'Authorization': 'OAuth ' + $tokLit };
                                if (did) ih['X-Device-Id'] = did;
                                var ir = await fetch('https://gql.twitch.tv/integrity', { method: 'POST', headers: ih, credentials: 'include', body: '{}' });
                                var ij = await ir.json();
                                if (ij && ij.token) integ = ij.token;
                            } catch(e){}
                        }
                        if (integ) h['Client-Integrity'] = integ;
                        var resp = await fetch('https://gql.twitch.tv/gql', {
                            method: 'POST',
                            headers: h,
                            credentials: 'include',
                            body: $bodyLit
                        });
                        var text = await resp.text();
                        $JS_INTERFACE.onGqlResult(text || '');
                    } catch(e) {
                        $JS_INTERFACE.onGqlResult('');
                    }
                })();
            })();
        """.trimIndent()
    }

    private fun destroySafe(wv: WebView?) {
        wv ?: return
        try {
            wv.stopLoading()
            wv.removeJavascriptInterface(JS_INTERFACE)
            wv.loadUrl("about:blank")
            wv.removeAllViews()
            wv.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "Error destroying WebView", e)
        }
    }

    fun clear() {
        cachedToken = null
        tokenExpiry = 0L
        cachedDeviceId = null
    }
}