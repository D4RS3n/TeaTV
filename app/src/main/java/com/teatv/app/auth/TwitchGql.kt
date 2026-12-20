package com.teatv.app.auth

import android.util.Log
import com.teatv.app.chat.ChatMessage
import com.teatv.app.chat.points.PointsRepository
import com.teatv.app.data.CategoryDetails
import com.teatv.app.data.ChannelClip
import com.teatv.app.data.FollowedCategory
import com.teatv.app.data.LiveStream
import com.teatv.app.data.MySubscription
import com.teatv.app.data.SocialLink
import com.teatv.app.data.StreamerItem
import com.teatv.app.data.TwitchUser
import org.json.JSONObject
import com.teatv.app.data.ChannelPanel
import org.json.JSONArray
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class GqlMutationResult(
    val ok: Boolean,
    val isAuthError: Boolean = false,
    val isIntegrityError: Boolean = false,
    val rawError: String? = null
)

enum class WebAuthCheck {
    Valid,
    Unauthenticated,
    NetworkError
}

/** GQL с автопродлением integrity + мутации + токен воспроизведения (через DoH-клиент). */
class TwitchGql(
    private val tokenStore: TokenStore,
    private val appContext: android.content.Context
) {
    private val integrityWebView: TwitchIntegrityWebView by lazy {
        TwitchIntegrityWebView(appContext)
    }
    private val http: OkHttpClient get() = PointsRepository.httpClient()
    private val ic = TwitchIntegrity()
    private var integrityToken: String? = null
    private var integrityExp: Long = 0L
    private var integrityRetryAt: Long = 0L
    private var webIntegrity: String? = null
    private var webExp: Long = 0L
    private var webRetryAt: Long = 0L

    companion object {
        private const val WEB_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36" +
                    " (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"
    }

    /** Запрос с веб client-id: persisted-хэши Twitch привязаны к клиенту. */
    suspend fun queryWeb(jsonBody: String): String {
        val token = tokenStore.accessToken ?: error("No access token")
        val cid = TwitchAuth.WEB_CLIENT_ID
        val did = tokenStore.deviceId
        val cachedStored = tokenStore.validClientIntegrity(cid)
        val activeInteg = if (cachedStored != null) {
            cachedStored
        } else {
            refreshWebIfNeeded(token, cid, did)
            webIntegrity.orEmpty()
        }
        val resp = ic.gql(token, cid, did, activeInteg, jsonBody)
        if (isIntegrityFailure(resp)) {
            tokenStore.clearClientIntegrity()
            webIntegrity = null
            webExp = 0L
            val webRes = integrityWebView.getToken(token, did, forceRefresh = true)
            if (webRes != null) {
                tokenStore.saveClientIntegrity(webRes.token, webRes.expirationMs, cid, webRes.deviceId)
                return ic.gql(token, cid, tokenStore.deviceId, webRes.token, jsonBody)
            }
        }
        return resp
    }

    /**
     * Выполняет мутацию через Persisted Query, используя актуальный веб Client-ID и Integrity.
     */
    suspend fun executePersistedMutation(operationName: String, variables: JSONObject): String =
        withContext(Dispatchers.IO) {
            val token = tokenStore.accessToken ?: throw IllegalStateException("No web authToken available")
            val cid = TwitchAuth.WEB_CLIENT_ID
            val hash = TwitchPersistedQueries.getHash(operationName)
                ?: throw IllegalArgumentException("No hash found for operation: $operationName")

            val payload = JSONArray().apply {
                put(JSONObject().apply {
                    put("operationName", operationName)
                    put("variables", variables)
                    put("extensions", JSONObject().apply {
                        put("persistedQuery", JSONObject().apply {
                            put("version", 1)
                            put("sha256Hash", hash)
                        })
                    })
                })
            }.toString()

            val cachedInteg = tokenStore.validClientIntegrity(cid)
            if (cachedInteg != null) {
                val firstResp = postWebRaw(token, cid, tokenStore.deviceId, cachedInteg, payload)
                if (!isIntegrityFailure(firstResp)) {
                    return@withContext firstResp
                }
                tokenStore.clearClientIntegrity()
            }

            // Попытка обновить Client-Integrity через WebView-сессию и повторить запрос в KPSDK
            val webRes = integrityWebView.getToken(token, tokenStore.deviceId, forceRefresh = false)
            if (webRes != null) {
                tokenStore.saveClientIntegrity(webRes.token, webRes.expirationMs, cid, webRes.deviceId)
                val secondResp = postWebRaw(token, cid, tokenStore.deviceId, webRes.token, payload)
                if (!isIntegrityFailure(secondResp)) {
                    return@withContext secondResp
                }
            }

            // Последний рубеж: выполнить мутацию прямо внутри www.twitch.tv WebView с KPSDK
            val inBrowser = integrityWebView.executeWebGql(token, tokenStore.deviceId, payload)
            if (!inBrowser.isNullOrBlank()) {
                return@withContext inBrowser
            }

            postWebRaw(token, cid, tokenStore.deviceId, "", payload)
        }

    /** Надёжная мутация Follow / Unfollow с каскадом (Web APQ + Integrity -> Android -> WebView KPSDK). */
    suspend fun mutateFollow(targetId: String, follow: Boolean): GqlMutationResult =
        withContext(Dispatchers.IO) {
            val token = tokenStore.accessToken
                ?: return@withContext GqlMutationResult(ok = false, isAuthError = true, rawError = "No web authToken")

            val opName = if (follow) "FollowButton_FollowUser" else "FollowButton_UnfollowUser"
            val input = JSONObject().apply {
                if (follow) put("disableNotifications", false)
                put("targetID", targetId)
            }
            val variables = JSONObject().put("input", input)
            val hash = TwitchPersistedQueries.getHash(opName)
                ?: return@withContext GqlMutationResult(ok = false, rawError = "No hash for $opName")

            val payload = JSONArray().apply {
                put(JSONObject().apply {
                    put("operationName", opName)
                    put("variables", variables)
                    put("extensions", JSONObject().apply {
                        put("persistedQuery", JSONObject().apply {
                            put("version", 1)
                            put("sha256Hash", hash)
                        })
                    })
                })
            }.toString()

            val cid = TwitchAuth.WEB_CLIENT_ID

            // 1. Быстрый путь: кэшированный браузерный Client-Integrity с тем же X-Device-Id
            val cachedInteg = tokenStore.validClientIntegrity(cid)
            if (cachedInteg != null) {
                val r1 = runCatching { postWebRaw(token, cid, tokenStore.deviceId, cachedInteg, payload) }.getOrNull()
                if (r1 != null) {
                    val parsed1 = parseFollowResult(r1, follow)
                    if (parsed1.ok || parsed1.isAuthError) return@withContext parsed1
                    if (parsed1.isIntegrityError) tokenStore.clearClientIntegrity()
                }
            }

            // 2. Fallback: Android Client-ID + сырая GraphQL мутация
            val androidMutation = if (follow) {
                """{"query":"mutation { followUser(input: {targetID: \"$targetId\", disableNotifications: false}) { follow { user { id } } error { code } } }"}"""
            } else {
                """{"query":"mutation { unfollowUser(input: {targetID: \"$targetId\"}) { follow { user { id } } } }"}"""
            }
            val r2 = runCatching { query(androidMutation) }.getOrNull()
            if (r2 != null) {
                val parsed2 = parseFollowResult(r2, follow)
                if (parsed2.ok || parsed2.isAuthError) return@withContext parsed2
            }

            // 3. KPSDK-подписанное выполнение прямо в скрытом WebView (www.twitch.tv)
            val r3 = runCatching {
                integrityWebView.executeWebGql(token, tokenStore.deviceId, payload)
            }.getOrNull()
            if (!r3.isNullOrBlank()) {
                val parsed3 = parseFollowResult(r3, follow)
                // Сохраним полученный KPSDK токен на будущее, если WebView его поймал
                integrityWebView.getToken(token, tokenStore.deviceId, forceRefresh = false)?.let { fresh ->
                    tokenStore.saveClientIntegrity(fresh.token, fresh.expirationMs, cid, fresh.deviceId)
                }
                return@withContext parsed3
            }

            GqlMutationResult(ok = false, isIntegrityError = true, rawError = "Follow mutation rejected by Twitch integrity check")
        }

    private fun postWebRaw(
        token: String,
        cid: String,
        did: String,
        integrity: String,
        payload: String
    ): String {
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val request = Request.Builder()
            .url("https://gql.twitch.tv/gql")
            .post(payload.toRequestBody(mediaType))
            .header("Authorization", "OAuth $token")
            .header("Client-Id", cid)
            .header("X-Device-Id", did)
            .header("Origin", "https://www.twitch.tv")
            .header("Referer", "https://www.twitch.tv/")
            .header("User-Agent", WEB_UA)
            .apply {
                if (integrity.isNotBlank()) header("Client-Integrity", integrity)
            }
            .build()

        return http.newCall(request).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful && raw.isBlank()) {
                JSONObject().put("error", "HTTP ${resp.code}").put("status", resp.code).toString()
            } else {
                raw
            }
        }
    }

    private fun isIntegrityFailure(raw: String): Boolean =
        raw.contains("IntegrityCheckFailed", ignoreCase = true) ||
            raw.contains("failed integrity check", ignoreCase = true)

    private fun parseFollowResult(raw: String, follow: Boolean): GqlMutationResult {
        if (raw.isBlank()) return GqlMutationResult(ok = false, rawError = "Empty GQL response")
        val trimmed = raw.trim()
        val obj = try {
            if (trimmed.startsWith("[")) JSONArray(trimmed).optJSONObject(0)
            else JSONObject(trimmed)
        } catch (_: Exception) {
            return GqlMutationResult(ok = false, rawError = raw.take(200))
        } ?: return GqlMutationResult(ok = false, rawError = raw.take(200))

        if (obj.has("error") && !obj.isNull("error")) {
            val msg = obj.optString("message").ifBlank { obj.optString("error") }
            val status = obj.optInt("status", 0)
            return GqlMutationResult(
                ok = false,
                isAuthError = status == 401 || msg.contains("invalid oauth", true),
                rawError = msg
            )
        }

        val errors = obj.optJSONArray("errors")
        if (errors != null && errors.length() > 0) {
            val errStr = errors.toString()
            return GqlMutationResult(
                ok = false,
                isAuthError = errStr.contains("unauthenticated", true) || errStr.contains("invalid oauth", true),
                isIntegrityError = isIntegrityFailure(errStr),
                rawError = errors.optJSONObject(0)?.optString("message") ?: errStr.take(200)
            )
        }

        val field = if (follow) "followUser" else "unfollowUser"
        val payload = obj.optJSONObject("data")?.optJSONObject(field)
            ?: return GqlMutationResult(ok = false, rawError = "Missing $field in GQL response")
        val payloadErr = payload.optJSONObject("error")
        if (payloadErr != null) {
            return GqlMutationResult(ok = false, rawError = payloadErr.optString("code", "Follow rejected"))
        }
        return GqlMutationResult(ok = true)
    }

    suspend fun query(jsonBody: String): String {
        val token = tokenStore.accessToken ?: error("No access token")
        val cid = TwitchAuth.ANDROID_CLIENT_ID
        val did = tokenStore.deviceId
        refreshIfStale(token, cid, did)
        Log.d("TeaTV-GQL", "query with token len=${token.length}, cid=$cid, integrity=${integrityToken?.take(20)}")
        return ic.gql(token, cid, did, integrityToken.orEmpty(), jsonBody)
    }

    /** Список фоллоу-каналов (live + offline) через GQL — резервный источник при падении Helix. */
    suspend fun getFollowedStreamersGql(): List<StreamerItem>? = withContext(Dispatchers.IO) {
        val out = linkedMapOf<String, StreamerItem>()
        var cursor: String? = null
        var page = 0
        try {
            do {
                val afterArg = if (cursor != null) ", after: \"$cursor\"" else ""
                val q = """{"query":"query { currentUser { follows(first: 100$afterArg) { pageInfo { hasNextPage } edges { cursor node { id login displayName profileImageURL(width: 300) stream { id title viewersCount createdAt previewImageURL(width: 440, height: 248) game { id displayName name } } } } } } }"}"""
                val r = query(q)
                val root = runCatching { JSONObject(r) }.getOrNull() ?: return@withContext null
                if (root.has("errors") && root.optJSONObject("data")?.optJSONObject("currentUser") == null) {
                    Log.w("TeaTV-GQL", "getFollowedStreamersGql error: ${r.take(250)}")
                    return@withContext null
                }
                val curUser = root.optJSONObject("data")?.optJSONObject("currentUser")
                    ?: return@withContext null
                val follows = curUser.optJSONObject("follows") ?: break
                val edges = follows.optJSONArray("edges") ?: break
                for (i in 0 until edges.length()) {
                    val edge = edges.optJSONObject(i) ?: continue
                    val node = edge.optJSONObject("node") ?: continue
                    val id = node.optString("id")
                    val login = node.optString("login")
                    if (id.isBlank() || login.isBlank()) continue
                    val display = node.optString("displayName", login).ifBlank { login }
                    val avatar = node.optString("profileImageURL", "")
                    val st = node.optJSONObject("stream")
                    val live = st != null
                    val liveStream = if (st != null) {
                        val g = st.optJSONObject("game")
                        LiveStream(
                            userId = id,
                            userName = display,
                            gameId = g?.optString("id", "").orEmpty(),
                            gameName = g?.optString("displayName")?.takeIf { it.isNotBlank() }
                                ?: g?.optString("name", "").orEmpty(),
                            title = st.optString("title", ""),
                            viewerCount = st.optInt("viewersCount", 0),
                            thumbnailUrl = st.optString("previewImageURL", ""),
                            startedAt = st.optString("createdAt", "")
                        )
                    } else null

                    out[id] = StreamerItem(
                        id = id,
                        login = login,
                        name = display,
                        avatarUrl = avatar,
                        isLive = live,
                        stream = liveStream
                    )
                }
                val hasNext = follows.optJSONObject("pageInfo")?.optBoolean("hasNextPage", false) == true
                val lastCursor = if (edges.length() > 0) {
                    edges.optJSONObject(edges.length() - 1)?.optString("cursor")?.takeIf { it.isNotBlank() }
                } else null
                cursor = if (hasNext && lastCursor != null) lastCursor else null
                page++
            } while (cursor != null && page < 5)

            out.values.sortedWith(compareByDescending<StreamerItem> { it.isLive }.thenByDescending { it.stream?.viewerCount ?: 0 })
        } catch (e: Exception) {
            Log.w("TeaTV-GQL", "getFollowedStreamersGql failed", e)
            null
        }
    }

    /** Проверка фоллоу конкретного канала через GQL (null при сбое сети/авторизации). */
    suspend fun isFollowingUser(targetId: String): Boolean? = withContext(Dispatchers.IO) {
        try {
            val r = query("""{"query":"query { user(id: \"$targetId\") { self { follower { followedAt } } } }"}""")
            val root = JSONObject(r)
            if (root.has("errors")) return@withContext null
            val self = root.optJSONObject("data")?.optJSONObject("user")?.optJSONObject("self")
                ?: return@withContext null
            self.optJSONObject("follower") != null
        } catch (_: Exception) {
            null
        }
    }



    /** Только настоящие зафоловленные категории пользователя (до 100). */
    suspend fun followedGames(userId: String): List<FollowedCategory> {
        val r = query(
            """{"query":"query { user(id: \"$userId\") { followedGames(first: 100) { nodes { id name boxArtURL(width: 188, height: 250) } } } }"}"""
        )
        if (r.contains("\"errors\"")) {
            Log.e("TeaTV-GQL", "followedGames errors: $r")
            return emptyList()
        }
        val nodes = JSONObject(r)
            .getJSONObject("data").getJSONObject("user")
            .getJSONObject("followedGames").getJSONArray("nodes")
        return List(nodes.length()) { i ->
            val n = nodes.getJSONObject(i)
            FollowedCategory(
                id = n.getString("id"),
                name = n.getString("name"),
                boxArtUrl = n.optString("boxArtURL", "")
            )
        }
    }

    /** Все платные и подарочные подписки пользователя через Twitch GQL со всеми страницами. */
    suspend fun getSubscribedChannels(): List<MySubscription> = withContext(Dispatchers.IO) {
        val out = mutableListOf<MySubscription>()
        var cursor: String? = null
        var page = 0
        try {
            do {
                val afterArg = if (cursor != null) ", after: \"$cursor\"" else ""
                val q = """{"query":"query { currentUser { subscribedChannels(first: 100$afterArg) { totalCount pageInfo { hasNextPage } edges { cursor node { id login displayName profileImageURL(width: 150) self { subscriptionBenefit { id tier endsAt purchasedWithPrime renewsAt gift { gifter { displayName } } } } } } } } }"}"""
                val resp = query(q)
                if (resp.contains("\"errors\"") && !resp.contains("\"subscribedChannels\"")) {
                    Log.w("TeaTV-GQL", "getSubscribedChannels errors: $resp")
                    break
                }
                val data = JSONObject(resp).optJSONObject("data")
                val curUser = data?.optJSONObject("currentUser") ?: break
                val subChannels = curUser.optJSONObject("subscribedChannels") ?: break
                val edges = subChannels.optJSONArray("edges") ?: break

                for (i in 0 until edges.length()) {
                    val edge = edges.optJSONObject(i) ?: continue
                    val node = edge.optJSONObject("node") ?: continue
                    val broadcasterId = node.optString("id")
                    val broadcasterLogin = node.optString("login")
                    val broadcasterName = node.optString("displayName", broadcasterLogin)
                    val benefit = node.optJSONObject("self")?.optJSONObject("subscriptionBenefit")
                    val tier = benefit?.optString("tier", "TIER_1") ?: "TIER_1"
                    val isPrime = benefit?.optBoolean("purchasedWithPrime", false) ?: false
                    val gifter = benefit?.optJSONObject("gift")?.optJSONObject("gifter")?.optString("displayName")
                    val planName = when {
                        !gifter.isNullOrBlank() -> "Подарочная от $gifter"
                        isPrime -> "Prime Gaming"
                        tier == "TIER_3" || tier == "3000" -> "Tier 3"
                        tier == "TIER_2" || tier == "2000" -> "Tier 2"
                        else -> "Tier 1"
                    }
                    val createdAt = benefit?.optString("renewsAt")?.takeIf { it.isNotBlank() }
                        ?: benefit?.optString("endsAt")?.takeIf { it.isNotBlank() }

                    if (broadcasterId.isNotBlank()) {
                        out += MySubscription(
                            broadcasterId = broadcasterId,
                            broadcasterLogin = broadcasterLogin,
                            broadcasterName = broadcasterName,
                            tier = tier,
                            planName = planName,
                            createdAt = createdAt
                        )
                    }
                    cursor = edge.optString("cursor").takeIf { it.isNotBlank() }
                }

                val hasNext = subChannels.optJSONObject("pageInfo")?.optBoolean("hasNextPage", false) ?: false
                if (!hasNext) break
                page++
            } while (cursor != null && page < 10)
        } catch (e: Exception) {
            Log.w("TeaTV-GQL", "getSubscribedChannels exception", e)
        }
        out
    }

    /** Детали игры: имя, бокс-арт, зрители, фолловеры. Один точный запрос. */
    suspend fun getCategoryDetails(gameId: String): CategoryDetails? {
        return try {
            val r = query(
                """{"query":"query CategoryDetails(${'$'}id: ID!) { game(id: ${'$'}id) { id name boxArtURL(width: 188, height: 250) viewersCount followersCount } }","variables":{"id":"$gameId"}}"""
            )
            if (r.contains("\"errors\"")) {
                Log.w("TeaTV-GQL", "categoryDetails errors: $r")
                null
            } else {
                val node = JSONObject(r).optJSONObject("data")?.optJSONObject("game")
                if (node == null) {
                    null
                } else {
                    CategoryDetails(
                        id = node.optString("id", gameId),
                        name = node.optString("name", ""),
                        boxArtUrl = node.optString("boxArtURL", ""),
                        viewersCount = node.optInt("viewersCount", -1),
                        followersCount = node.optInt("followersCount", -1),
                        tags = emptyList(),
                        isFollowed = false
                    )
                }
            }
        } catch (e: Exception) {
            Log.w("TeaTV-GQL", "categoryDetails failed", e)
            null
        }
    }

    /** Фолоу игры. */
    suspend fun followGame(gameId: String): Boolean = try {
        val r = query(
            """{"query":"mutation FollowGame(${'$'}id: ID!) { followGame(input: {gameID: ${'$'}id}) { game { id } } }","variables":{"id":"$gameId"}}"""
        )
        r.contains("\"data\"") && !r.contains("\"errors\"")
    } catch (e: Exception) {
        Log.e("TeaTV-GQL", "followGame failed", e)
        false
    }

    /** Анфолоу игры. */
    suspend fun unfollowGame(gameId: String): Boolean = try {
        val r = query(
            """{"query":"mutation UnfollowGame(${'$'}id: ID!) { unfollowGame(input: {gameID: ${'$'}id}) { game { id } } }","variables":{"id":"$gameId"}}"""
        )
        r.contains("\"data\"") && !r.contains("\"errors\"")
    } catch (e: Exception) {
        Log.e("TeaTV-GQL", "unfollowGame failed", e)
        false
    }

    /** Текущий пользователь + явный статус авторизации (отличает сеть от отозванного токена). */
    suspend fun currentUserWithStatus(): Pair<TwitchUser?, WebAuthCheck> {
        if (tokenStore.accessToken.isNullOrBlank()) {
            return null to WebAuthCheck.Unauthenticated
        }
        return try {
            val r = query(
                """{"query":"query { currentUser { id login displayName profileImageURL(width: 300) } }"}"""
            )
            if (r.isBlank()) return null to WebAuthCheck.NetworkError
            val root = runCatching { JSONObject(r) }.getOrNull()
                ?: return null to WebAuthCheck.NetworkError

            if (root.has("error") && !root.isNull("error")) {
                val status = root.optInt("status", 0)
                return if (status == 401) null to WebAuthCheck.Unauthenticated
                else null to WebAuthCheck.NetworkError
            }
            if (root.has("errors")) {
                val errStr = root.optJSONArray("errors")?.toString().orEmpty()
                return if (errStr.contains("unauthenticated", true) || errStr.contains("invalid oauth", true)) {
                    null to WebAuthCheck.Unauthenticated
                } else {
                    null to WebAuthCheck.NetworkError
                }
            }
            val data = root.optJSONObject("data") ?: return null to WebAuthCheck.NetworkError
            val u = data.optJSONObject("currentUser")
            if (u == null) {
                // От Twitch пришёл чистый {"data":{"currentUser":null}} — кука протухла/отозвана
                null to WebAuthCheck.Unauthenticated
            } else {
                TwitchUser(
                    id = u.getString("id"),
                    login = u.getString("login"),
                    displayName = u.optString("displayName", u.getString("login")),
                    avatarUrl = u.optString("profileImageURL", "")
                ) to WebAuthCheck.Valid
            }
        } catch (e: Exception) {
            Log.e("TeaTV-GQL", "currentUser failed", e)
            null to WebAuthCheck.NetworkError
        }
    }

    /** Текущий пользователь (работает и с веб-кукой, и с OAuth-токеном). */
    suspend fun currentUser(): TwitchUser? = currentUserWithStatus().first

    /** Токен воспроизведения (value+signature) для live. */
    suspend fun playbackAccessToken(login: String): Pair<String, String>? {
        for (playerType in listOf("android", "embed")) {
            val r = query(
                """{"query":"query PlaybackAccessToken(${'$'}login: String!, ${'$'}playerType: String!) { streamPlaybackAccessToken(channelName: ${'$'}login, params: {platform: \"android\", playerType: ${'$'}playerType}) { value signature } }","variables":{"login":"$login","playerType":"$playerType"}}"""
            )
            if (r.contains("\"errors\"")) {
                Log.w("TeaTV-GQL", "pat rejected playerType=$playerType: $r")
                continue
            }
            return try {
                val o = JSONObject(r)
                    .optJSONObject("data")?.optJSONObject("streamPlaybackAccessToken")
                    ?: return null.also { Log.w("TeaTV-GQL", "pat no data: $r") }
                o.getString("value") to o.getString("signature")
            } catch (e: Exception) {
                Log.e("TeaTV-GQL", "pat parse failed: $r", e)
                null
            }
        }
        return null
    }

    /** Счётчик фоловеров канала. Каскад: отказ → -1. */
    suspend fun getFollowersCount(userId: String): Int {
        val r = try {
            query("""{"query":"query { user(id: \"$userId\") { followers(first: 1) { totalCount } } }"}""")
        } catch (_: Exception) {
            ""
        }
        if (r.isBlank() || r.contains("\"errors\"")) {
            Log.w("TeaTV-GQL", "followers rejected: $r")
            return -1
        }
        return JSONObject(r).optJSONObject("data")?.optJSONObject("user")
            ?.optJSONObject("followers")?.optInt("totalCount", -1) ?: -1
    }

    /** Клипы канала по просмотрам. Каскад: отказ → пусто. */
    suspend fun getClips(userId: String): List<ChannelClip> {
        val r = try {
            query(
                """{"query":"query { user(id: \"$userId\") { clips(first: 20) { edges { node { id title viewCount thumbnailURL url durationSeconds createdAt } } } } }"}"""
            )
        } catch (_: Exception) {
            ""
        }
        if (r.isBlank() || r.contains("\"errors\"")) {
            Log.w("TeaTV-GQL", "clips rejected: $r")
            return emptyList()
        }
        val edges = JSONObject(r).optJSONObject("data")?.optJSONObject("user")
            ?.optJSONObject("clips")?.optJSONArray("edges") ?: return emptyList()
        val out = mutableListOf<ChannelClip>()
        for (i in 0 until edges.length()) {
            val n = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
            out.add(
                ChannelClip(
                    id = n.optString("id", ""),
                    title = n.optString("title", ""),
                    viewCount = n.optInt("viewCount", 0),
                    thumbnailUrl = n.optString("thumbnailURL", ""),
                    url = n.optString("url", ""),
                    durationSeconds = n.optInt("durationSeconds", 0),
                    createdAt = n.optString("createdAt", "")
                )
            )
        }
        return out
    }

    /** Цвет бренда канала (primaryColorHex). Каскад: отказ → пусто. */
    suspend fun getBrandColor(userId: String): String {
        val r = try {
            query("""{"query":"query { user(id: \"$userId\") { primaryColorHex } }"}""")
        } catch (_: Exception) {
            ""
        }
        if (r.isBlank() || r.contains("\"errors\"")) {
            Log.w("TeaTV-GQL", "brandColor rejected: $r")
            return ""
        }
        return JSONObject(r).optJSONObject("data")?.optJSONObject("user")
            ?.optString("primaryColorHex", "") ?: ""
    }

    /** Ссылки канала: channel.socialMedias. Каскад: отказ → пусто. */
    suspend fun getSocialMedias(userId: String): List<SocialLink> {
        val r = try {
            query(
                """{"query":"query { user(id: \"$userId\") { channel { socialMedias { name title url } } } }"}"""
            )
        } catch (_: Exception) {
            ""
        }
        if (r.isBlank() || r.contains("\"errors\"")) {
            Log.w("TeaTV-GQL", "socialMedias rejected: $r")
            return emptyList()
        }
        val arr = JSONObject(r).optJSONObject("data")?.optJSONObject("user")
            ?.optJSONObject("channel")?.optJSONArray("socialMedias") ?: return emptyList()
        val out = mutableListOf<SocialLink>()
        for (i in 0 until arr.length()) {
            val n = arr.optJSONObject(i) ?: continue
            val url = n.optString("url", "")
            if (url.isNotBlank()) {
                out.add(SocialLink(n.optString("title", "").ifBlank { n.optString("name", "") }, url))
            }
        }
        return out
    }

    /** Плашки стримера: через queryWeb (web client-id kimne...). */
    suspend fun getChannelPanels(channelLogin: String): List<ChannelPanel> {
        val query = "query GetChannelPanels(\$login: String!) { user(login: \$login) { id login displayName panels { id ... on DefaultPanel { id title description linkURL imageURL } ... on ExtensionPanel { id slotID } } } }"
        val body = """[{"operationName":"GetChannelPanels","variables":{"login":"$channelLogin"},"query":"$query"}]"""
        val r = try {
            queryWeb(body)
        } catch (_: Exception) {
            ""
        }
        if (r.isBlank() || r.contains("\"errors\"")) {
            Log.w("TeaTV-GQL", "channelPanels rejected: $r")
            return emptyList()
        }
        val root = JSONArray(r).optJSONObject(0) ?: return emptyList()
        val arr = root.optJSONObject("data")?.optJSONObject("user")
            ?.optJSONArray("panels") ?: return emptyList()
        val out = mutableListOf<ChannelPanel>()
        for (i in 0 until arr.length()) {
            val node = arr.optJSONObject(i) ?: continue
            val desc = node.optString("description", "").takeIf { it != "null" }?.replace(Regex("<[^>]+>"), "")?.trim().orEmpty()
            val img = node.optString("imageURL", "").takeIf { it != "null" }.orEmpty()
            val link = node.optString("linkURL", "").takeIf { it != "null" }.orEmpty()
            val title = node.optString("title", "").takeIf { it != "null" }.orEmpty()
            if (img.isBlank() && desc.isBlank() && title.isBlank() && link.isBlank()) continue
            out.add(
                ChannelPanel(title = title, description = desc, imageUrl = img, linkUrl = link)
            )
        }
        return out
    }

    /** Баннер канала. socialMedia схемой отклонён — не запрашиваем. */
    suspend fun getChannelExtras(userId: String): Pair<String, List<SocialLink>> {
        val r = try {
            query("""{"query":"query { user(id: \"$userId\") { bannerImageURL } }"}""")
        } catch (_: Exception) {
            ""
        }
        if (r.isBlank() || r.contains("\"errors\"")) {
            Log.w("TeaTV-GQL", "channelExtras errors: $r")
            return "" to emptyList()
        }
        val banner = JSONObject(r).optJSONObject("data")?.optJSONObject("user")
            ?.optString("bannerImageURL", "") ?: ""
        return banner to emptyList()
    }

    /** Токен воспроизведения для VOD: перебор platform/playerType, как у лайва. */
    suspend fun getVodPlaybackAccessToken(videoId: String): Pair<String, String>? {
        for (platform in listOf("android", "web")) {
            for (playerType in listOf("embed", "site")) {
                val r = try {
                    query(
                        """{"query":"query VodPat(${'$'}id: ID!, ${'$'}p: String!, ${'$'}t: String!) { videoPlaybackAccessToken(id: ${'$'}id, params: {platform: ${'$'}p, playerType: ${'$'}t}) { value signature } }","variables":{"id":"$videoId","p":"$platform","t":"$playerType"}}"""
                    )
                } catch (e: Exception) {
                    Log.w("TeaTV-GQL", "vod pat exception $platform/$playerType: ${e.message}")
                    continue
                }
                if (r.contains("\"errors\"")) {
                    Log.w("TeaTV-GQL", "vod pat rejected $platform/$playerType")
                    continue
                }
                val o = JSONObject(r).optJSONObject("data")
                    ?.optJSONObject("videoPlaybackAccessToken") ?: continue
                val value = o.optString("value", "")
                val sig = o.optString("signature", "")
                if (value.isNotBlank() && sig.isNotBlank()) {
                    Log.i("TeaTV-GQL", "vod pat ok via $platform/$playerType")
                    return value to sig
                }
            }
        }
        Log.w("TeaTV-GQL", "vod pat: all combinations failed")
        return null
    }

    /** Ссылка на клип + подпись: sourceURL с путём /nauth/ требует sig+token. */
    suspend fun getClipPlaybackUrl(clipSlug: String): String? {
        for (platform in listOf("web", "android")) {
            for (playerType in listOf("site", "embed")) {
                val r = try {
                    query(
                        """{"query":"query ClipUrl(${'$'}slug: ID!, ${'$'}p: String!, ${'$'}t: String!) { clip(slug: ${'$'}slug) { playbackAccessToken(params: {platform: ${'$'}p, playerType: ${'$'}t}) { value signature } videoQualities { sourceURL quality } } }","variables":{"slug":"$clipSlug","p":"$platform","t":"$playerType"}}"""
                    )
                } catch (e: Exception) {
                    Log.w("TeaTV-GQL", "clip url exception $platform/$playerType: ${e.message}")
                    continue
                }
                if (r.contains("\"errors\"")) {
                    Log.w("TeaTV-GQL", "clip url rejected $platform/$playerType: $r")
                    continue
                }
                val clip = JSONObject(r).optJSONObject("data")?.optJSONObject("clip") ?: continue
                val pat = clip.optJSONObject("playbackAccessToken") ?: continue
                val sig = pat.optString("signature", "")
                val value = pat.optString("value", "")
                if (sig.isBlank() || value.isBlank()) {
                    Log.w("TeaTV-GQL", "clip pat empty $platform/$playerType")
                    continue
                }
                val arr = clip.optJSONArray("videoQualities") ?: continue
                var bestUrl: String? = null
                var bestQ = -1
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val url = o.optString("sourceURL", "")
                    if (url.isBlank()) continue
                    val q = Regex("(\\d+)p").find(o.optString("quality", ""))
                        ?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    if (q > bestQ) { bestQ = q; bestUrl = url }
                }
                val base = bestUrl ?: continue
                val sep = if (base.contains("?")) "&" else "?"
                Log.i("TeaTV-GQL", "clip url ok via $platform/$playerType")
                return base + sep + "sig=" + sig +
                        "&token=" + java.net.URLEncoder.encode(value, "UTF-8")
            }
        }
        Log.w("TeaTV-GQL", "clip url: all combinations failed")
        return null
    }

    private val NickColors = listOf(
        "#E91E63", "#9C27B0", "#673AB7", "#3F51B5", "#2196F3",
        "#03A9F4", "#00BCD4", "#009688", "#4CAF50", "#8BC34A",
        "#FF9800", "#FF5722", "#F44336", "#26A69A", "#AB47BC"
    )

    private fun resolveNickColor(sender: String, rawColor: String?): String {
        if (!rawColor.isNullOrBlank()) return rawColor
        val idx = kotlin.math.abs(sender.hashCode()) % NickColors.size
        return NickColors[idx]
    }

    /** Чат VOD по таймкоду: каскад GQL(web) → REST v5. */
    suspend fun getVodChatComments(
        videoId: String,
        contentOffsetSeconds: Int
    ): Pair<List<ChatMessage>, String?> {
        // Ветка 1: GQL через веб-ключ.
        try {
            val r = queryWeb(
                """{"query":"query VideoCommentsByOffset(${'$'}id: ID!, ${'$'}off: Int!) { video(id: ${'$'}id) { comments(contentOffsetSeconds: ${'$'}off, first: 50) { edges { node { id contentOffsetSeconds commenter { id login displayName } message { userColor fragments { text } } } } } } }","variables":{"id":"$videoId","off":$contentOffsetSeconds}}"""
            )
            if (!r.contains("\"errors\"")) {
                val edges = JSONObject(r).optJSONObject("data")
                    ?.optJSONObject("video")
                    ?.optJSONObject("comments")
                    ?.optJSONArray("edges")
                if (edges != null && edges.length() > 0) {
                    val out = mutableListOf<ChatMessage>()
                    for (i in 0 until edges.length()) {
                        val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                        val frags = node.optJSONObject("message")?.optJSONArray("fragments")
                        val text = buildString {
                            if (frags != null) {
                                for (j in 0 until frags.length()) {
                                    append(frags.optJSONObject(j)?.optString("text").orEmpty())
                                }
                            }
                        }
                        val commenterObj = node.optJSONObject("commenter")
                        val sender = commenterObj?.optString("displayName") ?: "Unknown"
                        val senderId = commenterObj?.optString("id")?.takeIf { it.isNotBlank() }
                        val senderLogin = commenterObj?.optString("login")?.takeIf { it.isNotBlank() }
                        val userColor = node.optJSONObject("message")?.optString("userColor")
                        val offSec = node.optInt("contentOffsetSeconds", contentOffsetSeconds)
                        out += ChatMessage(
                            id = node.optString("id"),
                            sender = sender,
                            color = resolveNickColor(sender, userColor),
                            text = text,
                            badges = emptyList(),
                            replyToId = null,
                            replyToName = null,
                            replyToBody = null,
                            senderId = senderId,
                            senderLogin = senderLogin,
                            offsetSeconds = offSec
                        )
                    }
                    if (out.isNotEmpty()) {
                        Log.i("TeaTV-GQL", "vod chat ok via gql (${out.size} msgs)")
                        return out to null
                    }
                }
            } else {
                Log.w("TeaTV-GQL", "vod chat gql rejected: ${r.take(300)}")
            }
        } catch (e: Exception) {
            Log.w("TeaTV-GQL", "vod chat gql failed: ${e.message}")
        }

        return emptyList<ChatMessage>() to null
    }

    private suspend fun refreshWebIfNeeded(token: String, cid: String, did: String) {
        val now = System.currentTimeMillis()
        if (!webIntegrity.isNullOrBlank() && now < webExp) return
        if (now < webRetryAt) return
        val res = runCatching { ic.fetchIntegrity(token, cid, did) }.getOrNull()
        if (res != null && res.ok && !res.token.isNullOrBlank()) {
            webIntegrity = res.token
            webExp = if (res.expirationMs > now) res.expirationMs - 60_000L
            else now + 3 * 60 * 60 * 1000L
        } else {
            webIntegrity = null
            webRetryAt = now + 2 * 60 * 1000L
        }
    }

    private suspend fun refreshIfStale(token: String, cid: String, did: String) {
        val now = System.currentTimeMillis()
        if (!integrityToken.isNullOrBlank() && now < integrityExp) return
        if (now < integrityRetryAt) return
        val res = runCatching { ic.fetchIntegrity(token, cid, did) }.getOrNull()
        if (res != null && res.ok && !res.token.isNullOrBlank()) {
            integrityToken = res.token
            integrityExp = if (res.expirationMs > now) res.expirationMs - 60_000L
            else now + 3 * 60 * 60 * 1000L
        } else {
            integrityToken = null
            integrityRetryAt = now + 2 * 60 * 1000L
        }
    }
}