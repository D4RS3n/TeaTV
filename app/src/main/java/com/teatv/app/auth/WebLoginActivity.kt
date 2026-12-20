package com.teatv.app.auth

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.Keep
import androidx.core.view.WindowCompat
import com.teatv.app.MainActivity
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.URLEncoder

/**
 * Один веб-вход = полный набор ключей:
 * 1) helixToken (OAuth implicit для Helix/EventSub)
 * 2) accessToken (веб-кука auth-token для GQL/баллов/spade/PubSub)
 * 3) deviceId (кука unique_id / X-Device-Id)
 * 4) clientIntegrity (Kasada-подпись Client-Integrity из браузерной сессии)
 */
class WebLoginActivity : Activity() {

    companion object {
        const val EXTRA_SILENT_REFRESH = "silent_refresh"
        private const val REDIRECT = "http://localhost:4343/callback"
        private const val SCOPES = "user:read:email user:read:follows user:read:subscriptions channel:read:subscriptions user:read:emotes user:read:chat user:write:chat user:manage:chat_color moderator:read:chatters moderator:manage:chat_messages moderator:manage:banned_users moderator:read:banned_users moderator:read:chat_settings moderator:manage:chat_settings moderator:manage:announcements moderator:read:unban_requests moderator:manage:unban_requests moderator:read:shield_mode moderator:manage:shield_mode moderator:read:followers channel:read:redemptions channel:manage:redemptions channel:read:predictions channel:manage:predictions channel:manage:moderators channel:manage:vips channel:edit:commercial channel:manage:broadcast"

        private val COOKIE_URLS = listOf(
            "https://www.twitch.tv",
            "https://twitch.tv",
            "https://id.twitch.tv",
            "https://passport.twitch.tv"
        )

        private val DARK_JS = """
            (function(){
                if (document.getElementById('teatv-dark')) return;
                var s = document.createElement('style');
                s.id = 'teatv-dark';
                s.textContent =
                    'html{filter:invert(1) hue-rotate(180deg)!important;background:#111!important;}' +
                    'img,video,iframe,svg,canvas{filter:invert(1) hue-rotate(180deg)!important;}' +
                    'body{padding-top:16vh!important;}';
                (document.head||document.documentElement).appendChild(s);
            })();
        """.trimIndent()

        private val KEY_SPY_JS = """
            (function(){
                try {
                    if (!window.__teaSpy && window.TeaKeyBridge) {
                        window.__teaSpy = true;
                        var origFetch = window.fetch;
                        window.fetch = function(input, init) {
                            try {
                                var hdrs = (init && init.headers) ? init.headers : (input && input.headers ? input.headers : null);
                                var getH = function(name) {
                                    if (!hdrs) return '';
                                    if (typeof hdrs.get === 'function') return hdrs.get(name) || hdrs.get(name.toLowerCase()) || '';
                                    for (var k in hdrs) {
                                        if (k && k.toLowerCase() === name.toLowerCase()) return hdrs[k] || '';
                                    }
                                    return '';
                                };
                                var urlStr = typeof input === 'string' ? input : (input && input.url ? input.url : '');
                                if (urlStr.indexOf('twitch.tv') >= 0) {
                                    var did = getH('X-Device-Id');
                                    var cid = getH('Client-ID') || 'kimne78kx3ncx6brgo4mv6wki5h1ko';
                                    var integ = getH('Client-Integrity');
                                    if (integ && integ.length > 20) {
                                        window.TeaKeyBridge.onKey(integ, 0, cid, did);
                                    } else if (did) {
                                        window.TeaKeyBridge.onDeviceId(did);
                                    }
                                }
                            } catch(e){}
                            return origFetch.apply(this, arguments).then(function(resp){
                                try {
                                    var rUrl = (resp && resp.url) ? resp.url : '';
                                    if (rUrl.indexOf('/integrity') >= 0) {
                                        resp.clone().json().then(function(j){
                                            if (j && j.token) {
                                                window.TeaKeyBridge.onKey(j.token, j.expiration || 0, 'kimne78kx3ncx6brgo4mv6wki5h1ko', '');
                                            }
                                        }).catch(function(){});
                                    }
                                } catch(e){}
                                return resp;
                            });
                        };
                        var origOpen = XMLHttpRequest.prototype.open;
                        var origSetHdr = XMLHttpRequest.prototype.setRequestHeader;
                        XMLHttpRequest.prototype.open = function(m, u) {
                            this.__teaUrl = String(u || '');
                            this.__teaHdrs = {};
                            this.addEventListener('load', function() {
                                try {
                                    if (this.__teaUrl.indexOf('/integrity') >= 0 && this.responseText) {
                                        var j = JSON.parse(this.responseText);
                                        if (j && j.token) {
                                            var cid = (this.__teaHdrs && this.__teaHdrs['client-id']) || 'kimne78kx3ncx6brgo4mv6wki5h1ko';
                                            var did = (this.__teaHdrs && this.__teaHdrs['x-device-id']) || '';
                                            window.TeaKeyBridge.onKey(j.token, j.expiration || 0, cid, did);
                                        }
                                    }
                                } catch(e){}
                            });
                            return origOpen.apply(this, arguments);
                        };
                        XMLHttpRequest.prototype.setRequestHeader = function(k, v) {
                            try {
                                if (this.__teaHdrs && k) this.__teaHdrs[k.toLowerCase()] = v;
                                if (k && k.toLowerCase() === 'client-integrity' && v && v.length > 20) {
                                    var did = (this.__teaHdrs && this.__teaHdrs['x-device-id']) || '';
                                    var cid = (this.__teaHdrs && this.__teaHdrs['client-id']) || 'kimne78kx3ncx6brgo4mv6wki5h1ko';
                                    window.TeaKeyBridge.onKey(v, 0, cid, did);
                                }
                            } catch(e){}
                            return origSetHdr.apply(this, arguments);
                        };
                    }
                    if (window.TeaKeyBridge && window.localStorage) {
                        var raw = localStorage.getItem('integrity-token');
                        if (raw) {
                            var parsed = JSON.parse(raw);
                            if (parsed && parsed.token) {
                                window.TeaKeyBridge.onKey(parsed.token, parsed.expiration || 0, 'kimne78kx3ncx6brgo4mv6wki5h1ko', '');
                            }
                        }
                    }
                } catch(e){}
            })();
        """.trimIndent()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var handled = false
    private var finishing = false
    private var harvestedIntegrity = false
    private var isSilentRefresh = false
    private var webView: WebView? = null
    private var completionOverlay: View? = null
    private var retryOverlay: LinearLayout? = null
    private var retryMessage: TextView? = null
    private var currentAuthUrl: String = ""

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = Color.parseColor("#FF0E0E10")
            window.navigationBarColor = Color.parseColor("#FF0E0E10")
        }

        isSilentRefresh = intent?.getBooleanExtra(EXTRA_SILENT_REFRESH, false) == true

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#FF0E0E10"))
        }

        val web = WebView(this)
        webView = web
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.useWideViewPort = true
        web.settings.loadWithOverviewMode = true
        web.settings.userAgentString =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36" +
                    " (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"
        web.setBackgroundColor(Color.parseColor("#FF0E0E10"))
        cm.setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(KeyBridge(), "TeaKeyBridge")

        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#FF0E0E10"))
            visibility = View.GONE
            addView(ProgressBar(this@WebLoginActivity))
            addView(TextView(this@WebLoginActivity).apply {
                text = "Завершаем авторизацию и собираем ключи…"
                setTextColor(Color.WHITE)
                textSize = 15f
                setPadding(48, 32, 48, 0)
                gravity = Gravity.CENTER
            })
        }
        completionOverlay = overlay

        val errOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#FF0E0E10"))
            setPadding(64, 64, 64, 64)
            visibility = View.GONE
            val msg = TextView(this@WebLoginActivity).apply {
                text = "Не удалось загрузить страницу входа Twitch.\nПроверьте интернет или VPN."
                setTextColor(Color.parseColor("#FFDADADC"))
                textSize = 15f
                gravity = Gravity.CENTER
            }
            retryMessage = msg
            addView(msg)
            val btn = TextView(this@WebLoginActivity).apply {
                text = "Повторить"
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#FF9146FF"))
                setPadding(56, 28, 56, 28)
                textSize = 15f
                setOnClickListener {
                    visibility = View.GONE
                    web.loadUrl(currentAuthUrl.ifBlank { buildAuthUrl(forceVerify = !isSilentRefresh) })
                }
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 40 }
            addView(btn, lp)
        }
        retryOverlay = errOverlay

        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                retryOverlay?.visibility = View.GONE
                if (url != null && handleRedirect(url)) {
                    view?.stopLoading()
                    return
                }
                captureCookies(cm)
                view?.evaluateJavascript(KEY_SPY_JS, null)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val host = url?.let { runCatching { Uri.parse(it).host.orEmpty() }.getOrDefault("") }.orEmpty()
                if (!handled && (host.contains("id.twitch.tv") || host.contains("passport.twitch.tv"))) {
                    view?.evaluateJavascript(DARK_JS, null)
                }
                view?.evaluateJavascript(KEY_SPY_JS, null)
                captureCookies(cm)

                if (url != null && handleRedirect(url)) {
                    view?.stopLoading()
                    return
                }

                // Если redirect уже поймал helixToken и мы догружали www.twitch.tv для auth-token / integrity:
                if (handled && !finishing) {
                    maybeFinishWithTimeoutCheck()
                }
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val u = request?.url?.toString().orEmpty()
                if (handleRedirect(u)) {
                    view?.stopLoading()
                    return true
                }
                return false
            }

            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                val u = url.orEmpty()
                if (handleRedirect(u)) {
                    view?.stopLoading()
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val u = request?.url?.toString().orEmpty()
                if (u.startsWith(REDIRECT)) {
                    runOnUiThread {
                        if (handleRedirect(u)) {
                            view?.stopLoading()
                        }
                    }
                    return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
                }

                // Перехватываем заголовки X-Device-Id / Client-Integrity из исходящих запросов WebView
                val headers = request?.requestHeaders
                if (headers != null && u.contains("gql.twitch.tv")) {
                    val did = headers["X-Device-Id"] ?: headers["x-device-id"]
                    val cid = headers["Client-ID"] ?: headers["client-id"] ?: TwitchAuth.WEB_CLIENT_ID
                    val integ = headers["Client-Integrity"] ?: headers["client-integrity"]
                    if (!did.isNullOrBlank()) {
                        TokenStore(applicationContext).deviceId = did
                    }
                    if (!integ.isNullOrBlank() && integ.length > 20) {
                        saveCapturedIntegrity(integ, 0L, cid, did)
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                val u = request?.url?.toString().orEmpty()
                if (handleRedirect(u)) {
                    view?.stopLoading()
                    return
                }
                if (request?.isForMainFrame == true && !handled) {
                    runOnUiThread {
                        retryMessage?.text =
                            "Ошибка загрузки (${error?.description ?: "сеть недоступна"}).\nПроверьте подключение или VPN."
                        retryOverlay?.visibility = View.VISIBLE
                    }
                }
                super.onReceivedError(view, request, error)
            }
        }

        currentAuthUrl = buildAuthUrl(forceVerify = !isSilentRefresh)
        web.loadUrl(currentAuthUrl)

        root.addView(web, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        root.addView(overlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        root.addView(errOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        setContentView(root)
    }

    private fun buildAuthUrl(forceVerify: Boolean): String =
        "https://id.twitch.tv/oauth2/authorize" +
                "?client_id=${TwitchAuth.OWN_CLIENT_ID}" +
                "&redirect_uri=${URLEncoder.encode(REDIRECT, "UTF-8")}" +
                "&response_type=token" +
                "&scope=${URLEncoder.encode(SCOPES, "UTF-8")}" +
                "&force_verify=$forceVerify"

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onBackPressed() {
        val w = webView
        if (!handled && w != null && w.canGoBack()) {
            w.goBack()
            return
        }
        super.onBackPressed()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        webView?.let { w ->
            w.stopLoading()
            w.removeJavascriptInterface("TeaKeyBridge")
            (w.parent as? ViewGroup)?.removeView(w)
            w.destroy()
        }
        webView = null
        super.onDestroy()
    }

    private fun handleRedirect(u: String): Boolean {
        if (!u.startsWith(REDIRECT)) return false
        if (handled) return true

        val parsed = Uri.parse(u)
        val frag = parsed.fragment.orEmpty()
        val params = frag.split('&').mapNotNull { p ->
            val i = p.indexOf('=')
            if (i < 0) null else p.substring(0, i) to Uri.decode(p.substring(i + 1))
        }.toMap()

        val err = parsed.getQueryParameter("error") ?: params["error"]
        if (!err.isNullOrBlank()) {
            Log.w("TeaTV-Auth", "OAuth redirect error: $err ${parsed.getQueryParameter("error_description")}")
            if (isSilentRefresh) {
                finish()
                return true
            }
            return false
        }

        val token = params["access_token"]
        Log.d("TeaTV-Web", "redirect caught, helix tokenLen=${token?.length ?: 0}")

        if (!token.isNullOrBlank()) {
            handled = true
            val store = TokenStore(applicationContext)
            store.helixToken = token
            val cm = CookieManager.getInstance()
            cm.flush()
            captureCookies(cm)

            val hasAuthCookie = !store.accessToken.isNullOrBlank()
            val hasIntegrity = store.validClientIntegrity(TwitchAuth.WEB_CLIENT_ID) != null

            if (hasAuthCookie && (isSilentRefresh || hasIntegrity)) {
                finishLogin()
                return true
            }

            // Не уходим раньше времени: если auth-token или Client-Integrity ещё не пойманы,
            // подгружаем www.twitch.tv под оверлеем и забираем полный комплект ключей.
            completionOverlay?.visibility = View.VISIBLE
            webView?.post {
                webView?.loadUrl("https://www.twitch.tv/directory/following")
            }
            val timeoutMs = if (hasAuthCookie) 2_500L else 6_000L
            mainHandler.postDelayed({
                if (!finishing) {
                    captureCookies(CookieManager.getInstance())
                    finishLogin()
                }
            }, timeoutMs)
            return true
        }
        return false
    }

    private fun maybeFinishWithTimeoutCheck() {
        val store = TokenStore(applicationContext)
        if (!store.accessToken.isNullOrBlank() && harvestedIntegrity) {
            finishLogin()
        }
    }

    private fun captureCookies(cm: CookieManager) {
        val store = TokenStore(applicationContext)
        var foundAuth: String? = null
        var foundUniqueId: String? = null
        var twilightUserRaw: String? = null

        for (domain in COOKIE_URLS) {
            val raw = cm.getCookie(domain).orEmpty()
            if (raw.isBlank()) continue
            if (foundAuth == null) {
                val tok = Regex("(?:^|;\\s*)auth-token=([^;]+)")
                    .find(raw)?.groupValues?.get(1)?.trim()
                if (!tok.isNullOrBlank() && tok.length >= 20) {
                    foundAuth = tok
                }
            }
            if (foundUniqueId == null) {
                val uid = Regex("(?:^|;\\s*)unique_id=([^;]+)")
                    .find(raw)?.groupValues?.get(1)?.trim()
                if (!uid.isNullOrBlank() && uid.length >= 8) {
                    foundUniqueId = uid
                }
            }
            if (twilightUserRaw == null) {
                val tu = Regex("(?:^|;\\s*)twilight-user=([^;]+)")
                    .find(raw)?.groupValues?.get(1)?.trim()
                if (!tu.isNullOrBlank()) {
                    twilightUserRaw = tu
                }
            }
        }

        if (foundAuth != null && store.accessToken != foundAuth) {
            store.accessToken = foundAuth
            Log.i("TeaTV-Auth", "✅ УСПЕХ: web authToken сохранен, длина=${foundAuth.length}")
        }
        if (foundUniqueId != null && store.deviceId != foundUniqueId) {
            store.deviceId = foundUniqueId
            Log.d("TeaTV-Auth", "Synced deviceId from unique_id cookie")
        }
        if (twilightUserRaw != null && store.userId.isNullOrBlank()) {
            runCatching {
                val obj = JSONObject(Uri.decode(twilightUserRaw))
                val id = obj.optString("id")
                val login = obj.optString("login")
                val display = obj.optString("displayName")
                if (id.isNotBlank()) store.userId = id
                if (login.isNotBlank()) store.userLogin = login
                if (display.isNotBlank()) store.userDisplayName = display
            }
        }
    }

    private fun saveCapturedIntegrity(token: String, expirationMs: Long, clientId: String, deviceId: String?) {
        val exp = if (expirationMs > System.currentTimeMillis()) {
            expirationMs - 60_000L
        } else {
            System.currentTimeMillis() + 3 * 60 * 60 * 1000L
        }
        TokenStore(applicationContext).saveClientIntegrity(
            token = token,
            expirationMs = exp,
            clientId = clientId.ifBlank { TwitchAuth.WEB_CLIENT_ID },
            deviceIdUsed = deviceId?.takeIf { it.isNotBlank() }
        )
        harvestedIntegrity = true
        Log.i("TeaTV-Auth", "✅ Client-Integrity захвачен из веб-сессии (len=${token.length})")
        if (handled && !finishing) {
            runOnUiThread {
                captureCookies(CookieManager.getInstance())
                if (!TokenStore(applicationContext).accessToken.isNullOrBlank()) {
                    finishLogin()
                }
            }
        }
    }

    private fun finishLogin() {
        if (finishing) return
        finishing = true
        mainHandler.removeCallbacksAndMessages(null)
        CookieManager.getInstance().flush()
        captureCookies(CookieManager.getInstance())
        backToMain()
    }

    inner class KeyBridge {
        @Keep
        @JavascriptInterface
        fun onKey(token: String?, expirationMs: Long, clientId: String?, deviceId: String?) {
            if (token.isNullOrBlank() || token.length < 20) return
            saveCapturedIntegrity(
                token = token,
                expirationMs = expirationMs,
                clientId = clientId.orEmpty(),
                deviceId = deviceId
            )
        }

        @Keep
        @JavascriptInterface
        fun onDeviceId(deviceId: String?) {
            if (!deviceId.isNullOrBlank()) {
                TokenStore(applicationContext).deviceId = deviceId
            }
        }
    }

    private fun backToMain() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_NEW_TASK
                )
        )
        finish()
    }
}
