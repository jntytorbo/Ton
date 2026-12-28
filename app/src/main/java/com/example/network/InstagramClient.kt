package com.example.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Unofficial Web-session client for Instagram's internal web JSON/GraphQL/SSR endpoints.
 * Uses adaptive route memory, fast low-latency API timeouts, bounded concurrency, and
 * seamless WebView-bridge fallback for edge-blocked endpoints.
 */
object InstagramClient {
    const val BASE_URL = "https://www.instagram.com"
    const val LOGIN_URL = "https://www.instagram.com/accounts/login/"
    private const val IG_WEB_APP_ID = "936619743392459"
    private const val IG_ASBD_ID = "129477"
    private const val MIN_REQUEST_INTERVAL_MS = 140L
    private const val MIN_HIGH_PRIORITY_INTERVAL_MS = 60L
    private const val RATE_LIMIT_BACKOFF_MS = 4_000L
    const val CACHE_TTL_MS = 60L * 60L * 1000L
    private const val BOOTSTRAP_CACHE_TTL_MS = 5L * 60L * 1000L
    private const val DOC_IDS_CACHE_TTL_MS = 24L * 60L * 60L * 1000L
    private const val ROUTE_COOLDOWN_MS = 10L * 60L * 1000L
    private const val ROUTE_FAILURE_THRESHOLD = 2
    private const val MAX_BUNDLE_BYTES = 2 * 1024 * 1024
    private const val DOC_IDS_PREFS_NAME = "ig_doc_ids_cache_v1"
    private const val MAX_BUNDLE_SCAN_COUNT = 4

    private val apiHttpClient: OkHttpClient by lazy {
        NetworkClient.mediaHttpClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private val bundleHttpClient: OkHttpClient by lazy {
        NetworkClient.mediaHttpClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    private val apiSemaphore = Semaphore(3)
    private val highPrioritySemaphore = Semaphore(2)
    private val bootstrapMutex = Mutex()
    private val bundleScanMutex = Mutex()
    private val throttleLock = Any()
    private val lastRequestAtMs = AtomicLong(0L)
    private val lastHighPriorityAtMs = AtomicLong(0L)
    @Volatile
    private var rateLimitBackoffUntilMs: Long = 0L

    private data class RouteHealth(
        val consecutiveFailures: Int = 0,
        val cooldownUntilMs: Long = 0L
    )

    private val routeHealthMap = ConcurrentHashMap<String, RouteHealth>()
    @Volatile
    private var preferredSaveRouteUserId: String = ""
    @Volatile
    private var preferredSaveRouteKey: String = ""
    @Volatile
    private var okhttpSaveBlockedUserId: String = ""
    @Volatile
    private var okhttpSaveBlockedUntilMs: Long = 0L
    private const val OKHTTP_SAVE_BLOCK_COOLDOWN_MS = 10L * 60L * 1000L

    private fun isOkhttpSaveBlocked(dsUserId: String): Boolean {
        return okhttpSaveBlockedUserId == dsUserId && okhttpSaveBlockedUntilMs > System.currentTimeMillis()
    }

    private fun markOkhttpSaveBlocked(dsUserId: String) {
        okhttpSaveBlockedUserId = dsUserId
        okhttpSaveBlockedUntilMs = System.currentTimeMillis() + OKHTTP_SAVE_BLOCK_COOLDOWN_MS
    }

    private fun routeMapKey(route: String, dsUserId: String): String = "${dsUserId.ifBlank { "_" }}::$route"

    private fun shouldSkipRoute(route: String, dsUserId: String): Boolean {
        val h = routeHealthMap[routeMapKey(route, dsUserId)] ?: return false
        return h.cooldownUntilMs > System.currentTimeMillis()
    }

    private fun recordRouteFailure(route: String, dsUserId: String, immediateCooldown: Boolean = false) {
        val key = routeMapKey(route, dsUserId)
        val now = System.currentTimeMillis()
        routeHealthMap.compute(key) { _, prev ->
            val fails = (prev?.consecutiveFailures ?: 0) + 1
            val cooldown = if (immediateCooldown || fails >= ROUTE_FAILURE_THRESHOLD) {
                now + ROUTE_COOLDOWN_MS
            } else {
                prev?.cooldownUntilMs ?: 0L
            }
            RouteHealth(consecutiveFailures = fails, cooldownUntilMs = cooldown)
        }
    }

    private fun recordRouteSuccess(route: String, dsUserId: String) {
        routeHealthMap.remove(routeMapKey(route, dsUserId))
    }

    private val fallbackDeviceId: String by lazy { UUID.randomUUID().toString() }
    private val clientSessionId: String by lazy { UUID.randomUUID().toString() }

    @Volatile
    private var cachedBootstrapUserId: String = ""
    @Volatile
    private var cachedBootstrap: InstagramHomeBootstrapData? = null
    @Volatile
    private var cachedDocIds: InstagramDiscoveredDocIds = InstagramDiscoveredDocIds()
    @Volatile
    private var cachedDocIdsAtMs: Long = 0L
    @Volatile
    private var cachedDocIdsUserId: String = ""
    @Volatile
    private var cachedBridgeStories: List<InstagramStoryReel>? = null
    @Volatile
    private var cachedBridgeStoriesUserId: String = ""
    @Volatile
    private var cachedBridgeStoriesAtMs: Long = 0L
    private val bridgePageSeq = AtomicLong(1L)
    private const val MAX_SEEN_FEED_POSTS = 60
    private const val MAX_FEED_VIEW_INFO_ITEMS = 20
    private val seenFeedPostsMap = ConcurrentHashMap<String, LinkedHashMap<String, Long>>()

    private fun seenMapKey(dsUserId: String, variant: InstagramFeedVariant): String =
        "${dsUserId.ifBlank { "_" }}::${variant.name}"

    fun recordSeenFeedPosts(
        dsUserId: String,
        postIds: Collection<String>,
        variant: InstagramFeedVariant = InstagramFeedVariant.HOME
    ) {
        if (dsUserId.isBlank() || postIds.isEmpty()) return
        val key = seenMapKey(dsUserId, variant)
        val now = System.currentTimeMillis()
        val map = seenFeedPostsMap.getOrPut(key) { LinkedHashMap() }
        synchronized(map) {
            for (rawId in postIds) {
                val numeric = rawId.substringBefore('_').trim()
                if (numeric.isEmpty() || !numeric.all { it.isDigit() }) continue
                map.remove(numeric)
                map[numeric] = now
            }
            while (map.size > MAX_SEEN_FEED_POSTS) {
                val firstKey = map.entries.firstOrNull()?.key ?: break
                map.remove(firstKey)
            }
        }
    }

    private fun getRecentSeenNumericIds(
        dsUserId: String,
        variant: InstagramFeedVariant,
        limit: Int = MAX_FEED_VIEW_INFO_ITEMS
    ): List<String> {
        val map = seenFeedPostsMap[seenMapKey(dsUserId, variant)] ?: return emptyList()
        return synchronized(map) {
            if (map.isEmpty()) emptyList()
            else map.keys.toList().takeLast(limit).reversed()
        }
    }

    private fun buildFeedViewInfoJson(dsUserId: String, variant: InstagramFeedVariant): String {
        val seenIds = getRecentSeenNumericIds(dsUserId, variant, MAX_FEED_VIEW_INFO_ITEMS)
        if (seenIds.isEmpty()) return "[]"
        val arr = JSONArray()
        for (mediaId in seenIds) {
            arr.put(
                JSONObject().apply {
                    put("media_id", mediaId)
                    put("version", 24)
                    put("media_pct", 1.0)
                    put(
                        "time_info",
                        JSONObject().apply {
                            put("10", 1200)
                            put("25", 1200)
                            put("50", 1200)
                            put("75", 1200)
                        }
                    )
                }
            )
        }
        return arr.toString()
    }

    private fun buildSeenPostsParam(dsUserId: String, variant: InstagramFeedVariant): String {
        return getRecentSeenNumericIds(dsUserId, variant, MAX_FEED_VIEW_INFO_ITEMS).joinToString(",")
    }

    private val emptyFormBody = "".toRequestBody("application/x-www-form-urlencoded".toMediaType())

    @Volatile
    private var lastCacheUpdatedAtMs: Long = 0L

    fun markCacheUpdated() {
        lastCacheUpdatedAtMs = System.currentTimeMillis()
    }

    fun isCacheExpired(nowMs: Long = System.currentTimeMillis()): Boolean {
        val last = lastCacheUpdatedAtMs
        return last > 0L && (nowMs - last) >= CACHE_TTL_MS
    }

    fun purgeCacheIfExpired(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!isCacheExpired(nowMs)) return false
        clearCache(clearDocIds = false, destroyBridge = false)
        return true
    }

    fun clearCache(clearDocIds: Boolean = true, destroyBridge: Boolean = true) {
        cachedBootstrapUserId = ""
        cachedBootstrap = null
        if (clearDocIds) {
            cachedDocIds = InstagramDiscoveredDocIds()
            cachedDocIdsAtMs = 0L
            cachedDocIdsUserId = ""
            docIdsLoadedFromDisk = false
            clearPersistedDocIds()
            routeHealthMap.clear()
            preferredSaveRouteUserId = ""
            preferredSaveRouteKey = ""
            okhttpSaveBlockedUserId = ""
            okhttpSaveBlockedUntilMs = 0L
            InstagramWebBridge.clearAllSaveTemplates()
        }
        cachedBridgeStories = null
        cachedBridgeStoriesUserId = ""
        cachedBridgeStoriesAtMs = 0L
        seenFeedPostsMap.clear()
        lastCacheUpdatedAtMs = 0L
        rateLimitBackoffUntilMs = 0L
        if (destroyBridge) {
            InstagramWebBridge.destroy()
        }
    }

    internal fun getCachedBridgeStories(dsUserId: String): List<InstagramStoryReel>? {
        if (dsUserId.isBlank() || cachedBridgeStoriesUserId != dsUserId) return null
        if (System.currentTimeMillis() - cachedBridgeStoriesAtMs > BRIDGE_STORIES_CACHE_TTL_MS) return null
        return cachedBridgeStories?.takeIf { it.isNotEmpty() }
    }

    private fun storeBridgeStories(dsUserId: String, reels: List<InstagramStoryReel>) {
        if (dsUserId.isBlank() || reels.isEmpty()) return
        cachedBridgeStoriesUserId = dsUserId
        cachedBridgeStories = sortStoryReels(reels)
        cachedBridgeStoriesAtMs = System.currentTimeMillis()
    }

    private fun tagBridgeCursor(rawCursor: String?, moreAvailable: Boolean): Pair<String?, Boolean> {
        if (!moreAvailable) return null to false
        val clean = rawCursor?.trim()?.takeIf { it.isNotBlank() && it != "null" }
        val cursor = if (clean != null) {
            if (clean.startsWith(WB_CURSOR_PREFIX)) clean else "$WB_CURSOR_PREFIX$clean"
        } else {
            "${WB_CURSOR_PREFIX}scroll_${bridgePageSeq.getAndIncrement()}"
        }
        return cursor to true
    }

    private fun parseBridgeJsonResult(res: InstagramWebBridge.SameOriginFetchResult): InstagramApiResult<JSONObject> {
        if (res.status <= 0) {
            return InstagramApiResult.Error(res.error.ifBlank { "Instagram Web request failed." })
        }
        return parseHttpResponse(res.status, res.body, res.url)
    }

    private suspend fun bridgeGetJson(
        url: String,
        session: InstagramSession,
        referer: String = ""
    ): InstagramApiResult<JSONObject>? {
        val ctx = InstagramSessionStore.getAppContext() ?: return null
        val res = InstagramWebBridge.sameOriginFetch(ctx, session, url, method = "GET", referer = referer)
        return parseBridgeJsonResult(res)
    }

    private suspend fun bridgePostJson(
        url: String,
        session: InstagramSession,
        formBody: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        referer: String = "",
        fastOriginOnly: Boolean = false
    ): InstagramApiResult<JSONObject>? {
        val ctx = InstagramSessionStore.getAppContext() ?: return null
        val res = InstagramWebBridge.sameOriginFetch(
            ctx,
            session,
            url,
            method = "POST",
            formBody = formBody,
            extraHeaders = extraHeaders,
            referer = referer,
            fastOriginOnly = fastOriginOnly
        )
        return parseBridgeJsonResult(res)
    }

    @Volatile
    private var docIdsLoadedFromDisk = false

    private fun hydrateDocIdsFromDiskIfNeeded() {
        if (docIdsLoadedFromDisk) return
        val ctx = InstagramSessionStore.getAppContext() ?: return
        docIdsLoadedFromDisk = true
        runCatching {
            val prefs = ctx.getSharedPreferences(DOC_IDS_PREFS_NAME, android.content.Context.MODE_PRIVATE)
            val savedAt = prefs.getLong("saved_at_ms", 0L)
            if (savedAt <= 0L || System.currentTimeMillis() - savedAt > DOC_IDS_CACHE_TTL_MS) return
            val userId = prefs.getString("user_id", "").orEmpty()
            if (userId.isBlank()) return
            val hydrated = InstagramDiscoveredDocIds(
                feedTimeline = prefs.getString("feed_timeline", "").orEmpty(),
                feedPagination = prefs.getString("feed_pagination", "").orEmpty(),
                storiesTray = prefs.getString("stories_tray", "").orEmpty(),
                storiesMedia = prefs.getString("stories_media", "").orEmpty(),
                profilePage = prefs.getString("profile_page", "").orEmpty(),
                profilePosts = prefs.getString("profile_posts", "").orEmpty()
            )
            cachedDocIdsUserId = userId
            cachedDocIds = hydrated
            cachedDocIdsAtMs = savedAt
        }
    }

    private fun persistDocIds(dsUserId: String, docIds: InstagramDiscoveredDocIds, savedAtMs: Long) {
        val ctx = InstagramSessionStore.getAppContext() ?: return
        runCatching {
            ctx.getSharedPreferences(DOC_IDS_PREFS_NAME, android.content.Context.MODE_PRIVATE)
                .edit()
                .putString("user_id", dsUserId)
                .putLong("saved_at_ms", savedAtMs)
                .putString("feed_timeline", docIds.feedTimeline)
                .putString("feed_pagination", docIds.feedPagination)
                .putString("stories_tray", docIds.storiesTray)
                .putString("stories_media", docIds.storiesMedia)
                .putString("profile_page", docIds.profilePage)
                .putString("profile_posts", docIds.profilePosts)
                .apply()
        }
    }

    private fun clearPersistedDocIds() {
        val ctx = InstagramSessionStore.getAppContext() ?: return
        runCatching {
            ctx.getSharedPreferences(DOC_IDS_PREFS_NAME, android.content.Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
        }
    }

    private fun getCachedDocIds(dsUserId: String): InstagramDiscoveredDocIds {
        hydrateDocIdsFromDiskIfNeeded()
        if (cachedDocIdsUserId != dsUserId ||
            System.currentTimeMillis() - cachedDocIdsAtMs > DOC_IDS_CACHE_TTL_MS
        ) {
            return InstagramDiscoveredDocIds()
        }
        return cachedDocIds
    }

    private fun mergeCachedDocIds(dsUserId: String, discovered: InstagramDiscoveredDocIds): InstagramDiscoveredDocIds {
        val base = getCachedDocIds(dsUserId)
        val merged = discovered.mergeWith(base)
        val nowMs = System.currentTimeMillis()
        val changed = merged != base || cachedDocIdsUserId != dsUserId
        cachedDocIdsUserId = dsUserId
        cachedDocIds = merged
        cachedDocIdsAtMs = nowMs
        if (changed && dsUserId.isNotBlank()) {
            persistDocIds(dsUserId, merged, nowMs)
        }
        return merged
    }

    private fun invalidateDocIdIfQueryError(
        dsUserId: String,
        message: String,
        isFeed: Boolean = false,
        isProfilePosts: Boolean = false,
        isProfilePage: Boolean = false
    ) {
        val lower = message.lowercase(Locale.US)
        val isPersistedQueryError = lower.contains("persisted query") ||
            lower.contains("persisted_query") ||
            lower.contains("persistedquery") ||
            lower.contains("unknown query") ||
            lower.contains("query not found") ||
            lower.contains("invalid doc_id") ||
            lower.contains("doc_id") ||
            lower.contains("queryid") ||
            lower.contains("query_id")
        if (isPersistedQueryError) {
            val cur = getCachedDocIds(dsUserId)
            val updated = cur.copy(
                feedTimeline = if (isFeed) "" else cur.feedTimeline,
                feedPagination = if (isFeed) "" else cur.feedPagination,
                profilePosts = if (isProfilePosts) "" else cur.profilePosts,
                profilePage = if (isProfilePage) "" else cur.profilePage
            )
            val nowMs = System.currentTimeMillis()
            cachedDocIds = updated
            cachedDocIdsAtMs = nowMs
            persistDocIds(dsUserId, updated, nowMs)
        }
    }

    private suspend fun discoverDocIdsFromHtmlAndBundles(
        html: String,
        session: InstagramSession,
        needFeed: Boolean = false,
        needProfilePosts: Boolean = false,
        needProfilePage: Boolean = false
    ): InstagramDiscoveredDocIds {
        var current = mergeCachedDocIds(
            session.dsUserId,
            InstagramWebParser.extractDocIdsFromText(html)
        )
        val isSatisfied = (!needFeed || current.hasFeedPagination) &&
            (!needProfilePosts || current.hasProfilePosts) &&
            (!needProfilePage || current.hasProfilePage)
        if (isSatisfied || html.isBlank()) return current

        val bundleUrls = InstagramWebParser.extractScriptBundleUrls(html, MAX_BUNDLE_SCAN_COUNT)
        if (bundleUrls.isEmpty()) return current

        return withContext(Dispatchers.IO) {
            bundleScanMutex.withLock {
                current = getCachedDocIds(session.dsUserId)
                val stillNeed = (needFeed && !current.hasFeedPagination) ||
                    (needProfilePosts && !current.hasProfilePosts) ||
                    (needProfilePage && !current.hasProfilePage)
                if (!stillNeed) return@withLock current

                val effectiveUa = session.userAgent.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT }
                for (bundleUrl in bundleUrls) {
                    val found = runCatching {
                        val req = Request.Builder()
                            .url(bundleUrl)
                            .header("User-Agent", effectiveUa)
                            .header("Accept", "*/*")
                            .header("Referer", "$BASE_URL/")
                            .get()
                            .build()
                        bundleHttpClient.newCall(req).execute().use { resp ->
                            if (resp.code !in 200..299) return@use null
                            val contentLen = resp.body?.contentLength() ?: -1L
                            if (contentLen > MAX_BUNDLE_BYTES) return@use null
                            val source = resp.body?.source() ?: return@use null
                            source.request(MAX_BUNDLE_BYTES.toLong())
                            val readLen = minOf(source.buffer.size, MAX_BUNDLE_BYTES.toLong())
                            val js = source.buffer.snapshot(readLen.toInt()).utf8()
                            if (js.contains("PolarisFeedTimeline") ||
                                js.contains("PolarisProfilePosts") ||
                                js.contains("PolarisProfilePageContent") ||
                                js.contains("PolarisStoriesV3")
                            ) {
                                InstagramWebParser.extractDocIdsFromText(js)
                            } else null
                        }
                    }.getOrNull()
                    if (found != null) {
                        current = mergeCachedDocIds(session.dsUserId, current.mergeWith(found))
                        val nowDone = (!needFeed || current.hasFeedPagination) &&
                            (!needProfilePosts || current.hasProfilePosts) &&
                            (!needProfilePage || current.hasProfilePage)
                        if (nowDone) break
                    }
                }
                current
            }
        }
    }

    private sealed class BootstrapFetchResult {
        data class Ready(val data: InstagramHomeBootstrapData, val session: InstagramSession) : BootstrapFetchResult()
        data class AuthRequired(val message: String) : BootstrapFetchResult()
        data class ChallengeRequired(val challengeUrl: String) : BootstrapFetchResult()
        data class RateLimited(val message: String) : BootstrapFetchResult()
        data class Error(val message: String) : BootstrapFetchResult()
    }

    /**
     * Verifies a captured cookie session live against Instagram before persisting or closing login,
     * returning both the user profile and the session enriched with response headers (`csrftoken`, `wwwClaim`).
     */
    suspend fun verifySessionWithMetadata(
        session: InstagramSession
    ): InstagramApiResult<Pair<InstagramUser, InstagramSession>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired("Missing sessionid or user ID.")
        var enrichedSession = session

        suspend fun trackedGet(url: String): InstagramApiResult<JSONObject> = withContext(Dispatchers.IO) {
            apiSemaphore.withPermit {
                throttleIfNeeded()
                runCatching {
                    val request = buildAuthenticatedRequest(url, enrichedSession, "$BASE_URL/", isPost = false).get().build()
                    apiHttpClient.newCall(request).execute().use { response ->
                        enrichedSession = InstagramSessionStore.applyMetadataToSession(
                            base = enrichedSession,
                            setCookieHeaders = response.headers("Set-Cookie"),
                            wwwClaimHeader = response.header("x-ig-set-www-claim")
                        )
                        parseHttpResponse(response.code, response.body?.string().orEmpty(), response.request.url.toString())
                    }
                }.getOrElse { e ->
                    InstagramApiResult.Error(e.message ?: "Network error while contacting Instagram.")
                }
            }
        }

        val infoUrl = "$BASE_URL/api/v1/users/${URLEncoder.encode(session.dsUserId, "UTF-8")}/info/"
        val infoRes = trackedGet(infoUrl)
        val userRes: InstagramApiResult<InstagramUser> = when (infoRes) {
            is InstagramApiResult.Success -> {
                val userObj = infoRes.data.optJSONObject("user")
                if (userObj != null) InstagramApiResult.Success(InstagramWebParser.parseUser(userObj))
                else InstagramApiResult.Error("Could not read account profile.")
            }
            is InstagramApiResult.AuthRequired -> infoRes
            is InstagramApiResult.ChallengeRequired -> infoRes
            is InstagramApiResult.RateLimited -> infoRes
            is InstagramApiResult.Error -> {
                val fallbackUrl = "$BASE_URL/api/v1/accounts/current_user/?edit=true"
                when (val fb = trackedGet(fallbackUrl)) {
                    is InstagramApiResult.Success -> {
                        val userObj = fb.data.optJSONObject("user")
                        if (userObj != null) InstagramApiResult.Success(InstagramWebParser.parseUser(userObj))
                        else InstagramApiResult.Error(infoRes.message)
                    }
                    is InstagramApiResult.AuthRequired -> fb
                    is InstagramApiResult.ChallengeRequired -> fb
                    is InstagramApiResult.RateLimited -> fb
                    is InstagramApiResult.Error -> infoRes
                }
            }
        }

        if (userRes is InstagramApiResult.Success) {
            return InstagramApiResult.Success(userRes.data to enrichedSession)
        }
        if (userRes is InstagramApiResult.AuthRequired ||
            userRes is InstagramApiResult.ChallengeRequired ||
            userRes is InstagramApiResult.RateLimited
        ) {
            return userRes
        }

        // Confirm cookie validity via stories tray in case profile info endpoint is temporarily restricted
        return when (val trayRes = trackedGet("$BASE_URL/api/v1/feed/reels_tray/")) {
            is InstagramApiResult.Success -> {
                InstagramApiResult.Success(
                    InstagramUser(
                        id = enrichedSession.dsUserId,
                        username = enrichedSession.username,
                        fullName = enrichedSession.fullName,
                        profilePicUrl = enrichedSession.profilePicUrl,
                        countsKnown = false
                    ) to enrichedSession
                )
            }
            is InstagramApiResult.AuthRequired -> trayRes
            is InstagramApiResult.ChallengeRequired -> trayRes
            is InstagramApiResult.RateLimited -> trayRes
            is InstagramApiResult.Error -> userRes as InstagramApiResult.Error
        }
    }

    suspend fun verifySession(session: InstagramSession): InstagramApiResult<InstagramUser> {
        return when (val res = verifySessionWithMetadata(session)) {
            is InstagramApiResult.Success -> InstagramApiResult.Success(res.data.first)
            is InstagramApiResult.AuthRequired -> res
            is InstagramApiResult.ChallengeRequired -> res
            is InstagramApiResult.RateLimited -> res
            is InstagramApiResult.Error -> res
        }
    }

    suspend fun fetchCurrentUser(
        session: InstagramSession,
        skipInfoEndpoint: Boolean = false
    ): InstagramApiResult<InstagramUser> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val activeSession = ensureWebSessionReady(session)
        val infoUrl = "$BASE_URL/api/v1/users/${URLEncoder.encode(activeSession.dsUserId, "UTF-8")}/info/"
        val fallbackUrl = "$BASE_URL/api/v1/accounts/current_user/?edit=true"
        val infoRes: InstagramApiResult<JSONObject>? = if (skipInfoEndpoint) null else executeJsonGet(infoUrl, activeSession)
        when (infoRes) {
            is InstagramApiResult.Success -> {
                val userObj = infoRes.data.optJSONObject("user")
                if (userObj != null) return InstagramApiResult.Success(InstagramWebParser.parseUser(userObj))
            }
            is InstagramApiResult.AuthRequired -> return infoRes
            is InstagramApiResult.ChallengeRequired -> return infoRes
            is InstagramApiResult.RateLimited -> return infoRes
            is InstagramApiResult.Error -> Unit
            null -> Unit
        }
        val fb = executeJsonGet(fallbackUrl, activeSession)
        when (fb) {
            is InstagramApiResult.Success -> {
                val userObj = fb.data.optJSONObject("user")
                if (userObj != null) return InstagramApiResult.Success(InstagramWebParser.parseUser(userObj))
            }
            is InstagramApiResult.AuthRequired -> return fb
            is InstagramApiResult.ChallengeRequired -> return fb
            is InstagramApiResult.RateLimited -> return fb
            is InstagramApiResult.Error -> Unit
        }
        // Fallback via authenticated WebView Same-Origin fetch
        for (bridgeUrl in listOf(infoUrl, fallbackUrl)) {
            val br = bridgeGetJson(bridgeUrl, activeSession) ?: break
            if (br is InstagramApiResult.Success) {
                val userObj = br.data.optJSONObject("user")
                if (userObj != null) return InstagramApiResult.Success(InstagramWebParser.parseUser(userObj))
            }
            if (br is InstagramApiResult.AuthRequired || br is InstagramApiResult.ChallengeRequired) {
                return br
            }
        }
        return (infoRes as? InstagramApiResult.Error)
            ?: (fb as? InstagramApiResult.Error)
            ?: InstagramApiResult.Error("Could not read account profile.")
    }

    private const val GQL_CURSOR_PREFIX = "gql:"
    private const val WB_CURSOR_PREFIX = "wb:"
    private const val BRIDGE_STORIES_CACHE_TTL_MS = 3L * 60L * 1000L
    private const val INITIAL_FEED_TARGET_POSTS = 10
    private const val MAX_INITIAL_AUTO_PAGES = 2
    private const val MAX_EMPTY_SKIP_PAGES = 1

    suspend fun fetchTimelineFeed(
        session: InstagramSession,
        maxId: String? = null,
        existingIds: Set<String> = emptySet(),
        variant: InstagramFeedVariant = InstagramFeedVariant.HOME,
        isPullToRefresh: Boolean = false
    ): InstagramApiResult<InstagramPagedResult<InstagramPost>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val activeSession = ensureWebSessionReady(session)
        val appCtx = InstagramSessionStore.getAppContext()

        // Route WebView-bridge cursors directly to the warm WebView scroll/template paginator
        if (maxId?.startsWith(WB_CURSOR_PREFIX) == true) {
            if (appCtx == null) {
                return InstagramApiResult.Error("Could not load more feed posts from Instagram.")
            }
            val rawHint = maxId.removePrefix(WB_CURSOR_PREFIX).takeIf { it.isNotBlank() && it != "null" }
            val bridgeRes = InstagramWebBridge.loadMoreHomeFeed(
                context = appCtx,
                session = activeSession,
                existingIds = existingIds,
                cursorHint = rawHint,
                variant = variant
            )
            if (bridgeRes.authRequired) {
                return InstagramApiResult.AuthRequired(bridgeRes.error ?: "Session expired. Please sign in again.")
            }
            if (bridgeRes.challengeUrl.isNotBlank()) {
                return InstagramApiResult.ChallengeRequired(challengeUrl = bridgeRes.challengeUrl)
            }
            if (bridgeRes.stories.isNotEmpty() && variant == InstagramFeedVariant.HOME) {
                storeBridgeStories(activeSession.dsUserId, bridgeRes.stories)
            }
            val (nextTag, more) = tagBridgeCursor(bridgeRes.nextMaxId, bridgeRes.moreAvailable)
            return InstagramApiResult.Success(
                InstagramPagedResult(
                    items = bridgeRes.posts,
                    nextMaxId = nextTag,
                    moreAvailable = more
                )
            )
        }

        // Chronological variants (Following / Favorites) skip generic REST/Home SSR caches
        // and either replay the variant's own captured live template or load ?variant= via WebView.
        if (variant != InstagramFeedVariant.HOME) {
            val isPagination = !maxId.isNullOrBlank()
            val rawCursor = maxId?.removePrefix(GQL_CURSOR_PREFIX)?.takeIf { it.isNotBlank() && it != "null" }
            val liveTpl = InstagramWebBridge.getLiveFeedTemplate(variant, isPagination = isPagination)
            if (liveTpl != null) {
                val replayRes = replayLiveFeedTemplate(
                    session = activeSession,
                    tpl = liveTpl,
                    rawCursor = rawCursor,
                    variant = variant,
                    isPullToRefresh = isPullToRefresh && !isPagination
                )
                when (replayRes) {
                    is InstagramApiResult.AuthRequired,
                    is InstagramApiResult.ChallengeRequired,
                    is InstagramApiResult.RateLimited -> {
                        if (replayRes is InstagramApiResult.RateLimited) triggerRateLimitBackoff()
                        return replayRes
                    }
                    is InstagramApiResult.Success -> {
                        val page = InstagramWebParser.extractFeedPageFromJson(replayRes.data)
                        if (page.items.isNotEmpty() || InstagramWebParser.hasRecognizedFeedContainer(replayRes.data)) {
                            val tagged = tagGraphQlCursor(page)
                            return InstagramApiResult.Success(tagged)
                        }
                    }
                    is InstagramApiResult.Error -> Unit
                }
            }
            if (appCtx != null) {
                val bridgeRes = if (isPagination) {
                    InstagramWebBridge.loadMoreHomeFeed(
                        context = appCtx,
                        session = activeSession,
                        existingIds = existingIds,
                        cursorHint = rawCursor,
                        variant = variant
                    )
                } else {
                    InstagramWebBridge.fetchHomeFeedAndStories(
                        context = appCtx,
                        session = activeSession,
                        targetPosts = INITIAL_FEED_TARGET_POSTS,
                        variant = variant
                    )
                }
                if (bridgeRes.authRequired) {
                    return InstagramApiResult.AuthRequired(bridgeRes.error ?: "Session expired. Please sign in again.")
                }
                if (bridgeRes.challengeUrl.isNotBlank()) {
                    return InstagramApiResult.ChallengeRequired(challengeUrl = bridgeRes.challengeUrl)
                }
                if (bridgeRes.posts.isNotEmpty() || bridgeRes.error == null) {
                    val (nextTag, more) = tagBridgeCursor(bridgeRes.nextMaxId, bridgeRes.moreAvailable)
                    return InstagramApiResult.Success(
                        InstagramPagedResult(
                            items = bridgeRes.posts,
                            nextMaxId = nextTag,
                            moreAvailable = more
                        )
                    )
                }
                return InstagramApiResult.Error(bridgeRes.error)
            }
            return InstagramApiResult.Error("Could not load ${variant.queryParam} feed from Instagram.")
        }

        val firstPageRes = fetchSingleTimelinePage(
            activeSession = activeSession,
            maxId = maxId,
            variant = variant,
            isPullToRefresh = isPullToRefresh && maxId.isNullOrBlank()
        )
        val collected = LinkedHashMap<String, InstagramPost>()
        var nextCursor: String? = null
        var hasMore = false
        var hardFailure: InstagramApiResult<InstagramPagedResult<InstagramPost>>? = null

        if (firstPageRes is InstagramApiResult.Success) {
            firstPageRes.data.items.forEach { collected[it.id] = it }
            nextCursor = firstPageRes.data.nextMaxId
            hasMore = firstPageRes.data.moreAvailable && !nextCursor.isNullOrBlank()
            val seenCursors = mutableSetOf<String>()
            if (!maxId.isNullOrBlank()) seenCursors.add(maxId)

            val maxExtraPages = if (maxId.isNullOrBlank()) MAX_INITIAL_AUTO_PAGES else MAX_EMPTY_SKIP_PAGES
            var extraFetched = 0
            while (hasMore && !nextCursor.isNullOrBlank() && extraFetched < maxExtraPages) {
                val needMore = if (maxId.isNullOrBlank()) {
                    collected.size < INITIAL_FEED_TARGET_POSTS
                } else {
                    collected.isEmpty()
                }
                if (!needMore) break
                if (!seenCursors.add(nextCursor)) {
                    hasMore = false
                    nextCursor = null
                    break
                }
                extraFetched += 1
                val latestSession = InstagramSessionStore.session.value
                    .takeIf { it.isLoggedIn && it.sessionId == activeSession.sessionId } ?: activeSession
                val nextRes = fetchSingleTimelinePage(
                    activeSession = latestSession,
                    maxId = nextCursor,
                    variant = variant,
                    isPullToRefresh = false
                )
                if (nextRes is InstagramApiResult.Success) {
                    nextRes.data.items.forEach { collected[it.id] = it }
                    val candidateCursor = nextRes.data.nextMaxId
                    if (candidateCursor.isNullOrBlank() || candidateCursor == nextCursor || candidateCursor in seenCursors) {
                        nextCursor = null
                        hasMore = false
                    } else {
                        nextCursor = candidateCursor
                        hasMore = nextRes.data.moreAvailable
                    }
                } else {
                    break
                }
            }
        } else if (firstPageRes is InstagramApiResult.AuthRequired ||
            firstPageRes is InstagramApiResult.ChallengeRequired ||
            firstPageRes is InstagramApiResult.RateLimited
        ) {
            return firstPageRes
        } else {
            hardFailure = firstPageRes
        }

        // Definitive WebView bridge fallback:
        // - On initial load: if OkHttp failed OR only returned 0..3 SSR posts
        // - On pagination: if OkHttp/GraphQL failed OR returned 0 items
        val shouldUseBridge = appCtx != null && if (maxId.isNullOrBlank()) {
            hardFailure != null || collected.size < 4
        } else {
            hardFailure != null || collected.isEmpty()
        }

        if (shouldUseBridge && appCtx != null) {
            if (maxId.isNullOrBlank()) {
                val bridgeRes = InstagramWebBridge.fetchHomeFeedAndStories(
                    context = appCtx,
                    session = activeSession,
                    targetPosts = INITIAL_FEED_TARGET_POSTS,
                    variant = variant
                )
                if (bridgeRes.authRequired) {
                    return InstagramApiResult.AuthRequired(bridgeRes.error ?: "Session expired. Please sign in again.")
                }
                if (bridgeRes.challengeUrl.isNotBlank()) {
                    return InstagramApiResult.ChallengeRequired(challengeUrl = bridgeRes.challengeUrl)
                }
                if (bridgeRes.stories.isNotEmpty()) {
                    storeBridgeStories(activeSession.dsUserId, bridgeRes.stories)
                }
                bridgeRes.currentUser?.let { cu ->
                    if (cu.username.isNotBlank()) {
                        InstagramSessionStore.updateAccountIdentity(
                            context = appCtx,
                            username = cu.username,
                            fullName = cu.fullName,
                            profilePicUrl = cu.profilePicUrl
                        )
                    }
                }
                if (bridgeRes.posts.isNotEmpty()) {
                    // Preserve exact live Instagram Web order whenever bridge returns a full batch
                    val finalItems = if (bridgeRes.posts.size >= 4 || collected.isEmpty()) {
                        bridgeRes.posts
                    } else {
                        val merged = LinkedHashMap<String, InstagramPost>()
                        bridgeRes.posts.forEach { merged[it.id] = it }
                        collected.values.forEach { merged[it.id] = it }
                        merged.values.toList()
                    }
                    val (nextTag, more) = tagBridgeCursor(
                        bridgeRes.nextMaxId,
                        bridgeRes.moreAvailable
                    )
                    return InstagramApiResult.Success(
                        InstagramPagedResult(
                            items = finalItems,
                            nextMaxId = nextTag,
                            moreAvailable = more
                        )
                    )
                }
            } else {
                val rawHint = maxId.removePrefix(GQL_CURSOR_PREFIX).takeIf { it.isNotBlank() && it != "null" }
                val bridgeRes = InstagramWebBridge.loadMoreHomeFeed(
                    context = appCtx,
                    session = activeSession,
                    existingIds = existingIds,
                    cursorHint = rawHint,
                    variant = variant
                )
                if (bridgeRes.authRequired) {
                    return InstagramApiResult.AuthRequired(bridgeRes.error ?: "Session expired. Please sign in again.")
                }
                if (bridgeRes.challengeUrl.isNotBlank()) {
                    return InstagramApiResult.ChallengeRequired(challengeUrl = bridgeRes.challengeUrl)
                }
                if (bridgeRes.stories.isNotEmpty()) {
                    storeBridgeStories(activeSession.dsUserId, bridgeRes.stories)
                }
                if (bridgeRes.posts.isNotEmpty() || bridgeRes.moreAvailable) {
                    val (nextTag, more) = tagBridgeCursor(bridgeRes.nextMaxId, bridgeRes.moreAvailable)
                    return InstagramApiResult.Success(
                        InstagramPagedResult(
                            items = bridgeRes.posts,
                            nextMaxId = nextTag,
                            moreAvailable = more
                        )
                    )
                }
            }
        }

        if (collected.isEmpty() && hardFailure != null) {
            return hardFailure
        }

        return InstagramApiResult.Success(
            InstagramPagedResult(
                items = collected.values.toList(),
                nextMaxId = if (hasMore) nextCursor else null,
                moreAvailable = hasMore && !nextCursor.isNullOrBlank()
            )
        )
    }

    private suspend fun fetchSingleTimelinePage(
        activeSession: InstagramSession,
        maxId: String?,
        variant: InstagramFeedVariant = InstagramFeedVariant.HOME,
        isPullToRefresh: Boolean = false
    ): InstagramApiResult<InstagramPagedResult<InstagramPost>> {
        val isGqlCursor = maxId?.startsWith(GQL_CURSOR_PREFIX) == true
        val rawCursor = if (isGqlCursor) maxId?.removePrefix(GQL_CURSOR_PREFIX) else maxId
        val deviceId = activeSession.igDid.ifBlank { fallbackDeviceId }
        val isPagination = !rawCursor.isNullOrBlank()

        // If cursor came from GraphQL or REST timeline is cooling down, skip dead REST endpoint
        var restRes: InstagramApiResult<JSONObject>? = null
        val skipRestTimeline = isGqlCursor || shouldSkipRoute("REST_TIMELINE", activeSession.dsUserId)
        if (!skipRestTimeline) {
            val postUrl = "$BASE_URL/api/v1/feed/timeline/"
            val reason = when {
                isPagination -> "pagination"
                isPullToRefresh -> "pull_to_refresh"
                else -> "cold_start_fetch"
            }
            val tzOffsetSeconds = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000
            val feedViewInfoJson = buildFeedViewInfoJson(activeSession.dsUserId, variant)
            val seenPostsParam = if (isPullToRefresh && !isPagination) {
                buildSeenPostsParam(activeSession.dsUserId, variant)
            } else ""
            val formBodyStr = buildString {
                append("is_async_ads_in_headload_enabled=0")
                append("&is_async_ads_double_request=0")
                append("&is_async_ads_rti=0")
                append("&rti_delivery_backend=0")
                append("&reason=").append(reason)
                append("&is_pull_to_refresh=").append(if (isPullToRefresh && !isPagination) "1" else "0")
                append("&feed_view_info=").append(URLEncoder.encode(feedViewInfoJson, "UTF-8"))
                append("&timezone_offset=").append(tzOffsetSeconds)
                append("&device_id=").append(URLEncoder.encode(deviceId, "UTF-8"))
                append("&_uuid=").append(URLEncoder.encode(deviceId, "UTF-8"))
                append("&client_session_id=").append(URLEncoder.encode(clientSessionId, "UTF-8"))
                if (seenPostsParam.isNotBlank()) {
                    append("&seen_posts=").append(URLEncoder.encode(seenPostsParam, "UTF-8"))
                }
                if (!rawCursor.isNullOrBlank()) {
                    append("&max_id=").append(URLEncoder.encode(rawCursor, "UTF-8"))
                }
            }
            val postBody = formBodyStr.toRequestBody("application/x-www-form-urlencoded".toMediaType())
            val postRes = executeJsonPost(postUrl, activeSession, body = postBody)
            restRes = postRes

            if (postRes is InstagramApiResult.AuthRequired ||
                postRes is InstagramApiResult.ChallengeRequired ||
                postRes is InstagramApiResult.RateLimited
            ) {
                if (postRes is InstagramApiResult.RateLimited) triggerRateLimitBackoff()
                return postRes
            }

            if (postRes is InstagramApiResult.Success) {
                val page = InstagramWebParser.extractFeedPageFromJson(postRes.data)
                if (page.items.isNotEmpty() || (isPagination && page.moreAvailable && !page.nextMaxId.isNullOrBlank())) {
                    recordRouteSuccess("REST_TIMELINE", activeSession.dsUserId)
                    return InstagramApiResult.Success(page)
                }
                recordRouteFailure("REST_TIMELINE", activeSession.dsUserId)
            } else if (postRes is InstagramApiResult.Error) {
                recordRouteFailure("REST_TIMELINE", activeSession.dsUserId)
            }
        }

        // 2) Live captured Web template replay + GraphQL fallback
        val cachedIdsBefore = getCachedDocIds(activeSession.dsUserId)
        val cachedBoot = getFreshBootstrap(activeSession.dsUserId)
        var lastGqlError: InstagramApiResult.Error? = null
        val liveTpl = InstagramWebBridge.getLiveFeedTemplate(variant, isPagination = isPagination)

        // Fast path: replay live captured template or hit cached doc_id directly without refetching full HTML
        val canUseFastGql = liveTpl != null || if (rawCursor.isNullOrBlank()) {
            cachedIdsBefore.feedTimeline.isNotBlank() && activeSession.csrfToken.isNotBlank()
        } else {
            isGqlCursor && cachedIdsBefore.hasFeedPagination && activeSession.lsdToken.isNotBlank()
        }
        if (canUseFastGql && !shouldSkipRoute("GQL_FEED", activeSession.dsUserId)) {
            val fastDocId = if (rawCursor.isNullOrBlank()) {
                cachedIdsBefore.feedTimeline
            } else {
                cachedIdsBefore.feedPagination.ifBlank { cachedIdsBefore.feedTimeline }
            }
            val fastGqlRes = executeFeedGraphQl(
                session = activeSession,
                docId = fastDocId,
                rawCursor = rawCursor,
                deviceId = deviceId,
                variant = variant,
                isPullToRefresh = isPullToRefresh && !isPagination
            )
            when (fastGqlRes) {
                is InstagramApiResult.AuthRequired,
                is InstagramApiResult.ChallengeRequired,
                is InstagramApiResult.RateLimited -> {
                    if (fastGqlRes is InstagramApiResult.RateLimited) triggerRateLimitBackoff()
                    return fastGqlRes
                }
                is InstagramApiResult.Success -> {
                    val gqlPage = InstagramWebParser.extractFeedPageFromJson(fastGqlRes.data)
                    if (gqlPage.items.isNotEmpty() || InstagramWebParser.hasRecognizedFeedContainer(fastGqlRes.data)) {
                        recordRouteSuccess("GQL_FEED", activeSession.dsUserId)
                        return InstagramApiResult.Success(tagGraphQlCursor(gqlPage))
                    }
                    recordRouteFailure("GQL_FEED", activeSession.dsUserId)
                }
                is InstagramApiResult.Error -> {
                    invalidateDocIdIfQueryError(activeSession.dsUserId, fastGqlRes.message, isFeed = true)
                    recordRouteFailure("GQL_FEED", activeSession.dsUserId)
                    lastGqlError = fastGqlRes
                }
            }
        }

        if (shouldSkipRoute("GQL_FEED", activeSession.dsUserId) && cachedBoot == null) {
            return lastGqlError
                ?: (restRes as? InstagramApiResult.Error)
                ?: InstagramApiResult.Error("Using Web engine for feed.")
        }

        val needForceRefresh = cachedBoot == null ||
            (rawCursor.isNullOrBlank() && cachedBoot.ssrFeedPage?.items.isNullOrEmpty() && !cachedIdsBefore.hasFeedPagination)
        val bootstrapResult = fetchHomePageBootstrap(
            activeSession,
            forceRefresh = needForceRefresh
        )
        when (bootstrapResult) {
            is BootstrapFetchResult.AuthRequired -> return InstagramApiResult.AuthRequired(bootstrapResult.message)
            is BootstrapFetchResult.ChallengeRequired -> return InstagramApiResult.ChallengeRequired(challengeUrl = bootstrapResult.challengeUrl)
            is BootstrapFetchResult.RateLimited -> return InstagramApiResult.RateLimited(bootstrapResult.message)
            is BootstrapFetchResult.Ready -> {
                val bootData = bootstrapResult.data
                val updatedSession = bootstrapResult.session
                if (rawCursor.isNullOrBlank() && !isPullToRefresh && bootData.ssrFeedPage != null && bootData.ssrFeedPage.items.isNotEmpty()) {
                    return InstagramApiResult.Success(tagGraphQlCursor(bootData.ssrFeedPage))
                }
                var docIds = getCachedDocIds(updatedSession.dsUserId)
                if (!docIds.hasFeedPagination && bootData.html.isNotBlank()) {
                    docIds = discoverDocIdsFromHtmlAndBundles(
                        html = bootData.html,
                        session = updatedSession,
                        needFeed = true
                    )
                }
                val docId = if (rawCursor.isNullOrBlank()) {
                    docIds.feedTimeline.ifBlank { bootData.feedTimelineDocId }
                } else {
                    docIds.feedPagination.ifBlank { docIds.feedTimeline }.ifBlank {
                        bootData.feedPaginationDocId.ifBlank { bootData.feedTimelineDocId }
                    }
                }
                if (docId.isNotBlank() && (rawCursor.isNullOrBlank() || isGqlCursor)) {
                    val gqlRes = executeFeedGraphQl(
                        session = updatedSession,
                        docId = docId,
                        rawCursor = rawCursor,
                        deviceId = deviceId,
                        variant = variant,
                        isPullToRefresh = isPullToRefresh && !isPagination
                    )
                    when (gqlRes) {
                        is InstagramApiResult.AuthRequired,
                        is InstagramApiResult.ChallengeRequired,
                        is InstagramApiResult.RateLimited -> return gqlRes
                        is InstagramApiResult.Success -> {
                            val gqlPage = InstagramWebParser.extractFeedPageFromJson(gqlRes.data)
                            if (gqlPage.items.isNotEmpty() || InstagramWebParser.hasRecognizedFeedContainer(gqlRes.data)) {
                                return InstagramApiResult.Success(tagGraphQlCursor(gqlPage))
                            }
                        }
                        is InstagramApiResult.Error -> {
                            invalidateDocIdIfQueryError(updatedSession.dsUserId, gqlRes.message, isFeed = true)
                            lastGqlError = gqlRes
                        }
                    }
                }
                if (rawCursor.isNullOrBlank() && bootData.ssrFeedPage != null) {
                    return InstagramApiResult.Success(tagGraphQlCursor(bootData.ssrFeedPage))
                }
            }
            is BootstrapFetchResult.Error -> Unit
        }

        // Only return empty success if server explicitly returned a recognized feed container with 0 items
        if (restRes is InstagramApiResult.Success && InstagramWebParser.hasRecognizedFeedContainer(restRes.data)) {
            return InstagramApiResult.Success(InstagramWebParser.extractFeedPageFromJson(restRes.data))
        }
        return when {
            lastGqlError != null -> lastGqlError
            restRes is InstagramApiResult.Error -> restRes
            else -> InstagramApiResult.Error("Could not load more feed posts from Instagram.")
        }
    }

    private suspend fun replayLiveFeedTemplate(
        session: InstagramSession,
        tpl: InstagramWebBridge.LiveFeedTemplateSnapshot,
        rawCursor: String?,
        variant: InstagramFeedVariant,
        isPullToRefresh: Boolean
    ): InstagramApiResult<JSONObject> {
        val patchedBody = patchLiveFeedTemplateFormBody(
            formBody = tpl.formBody,
            rawCursor = rawCursor,
            variant = variant,
            isPullToRefresh = isPullToRefresh,
            dsUserId = session.dsUserId
        )
        val referer = if (variant.queryParam != null) "$BASE_URL/?variant=${variant.queryParam}" else "$BASE_URL/"
        return executeRawFormPost(
            endpoint = tpl.url,
            session = session,
            formStr = patchedBody,
            referer = referer,
            friendlyName = tpl.friendlyName
        )
    }

    private fun patchLiveFeedTemplateFormBody(
        formBody: String,
        rawCursor: String?,
        variant: InstagramFeedVariant,
        isPullToRefresh: Boolean,
        dsUserId: String
    ): String {
        val isPagination = !rawCursor.isNullOrBlank()
        val seenParam = if (isPullToRefresh && !isPagination) buildSeenPostsParam(dsUserId, variant) else ""
        val feedViewInfoJson = if (!isPagination) buildFeedViewInfoJson(dsUserId, variant) else ""
        val reasonValue = when {
            isPagination -> "pagination"
            isPullToRefresh -> "pull_to_refresh"
            else -> null
        }

        return formBody.split('&').joinToString("&") { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) return@joinToString pair
            val k = pair.substring(0, idx)
            val v = pair.substring(idx + 1)
            when (k) {
                "variables" -> {
                    val decoded = runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
                    val obj = runCatching { JSONObject(decoded) }.getOrNull()
                    if (obj != null) {
                        if (obj.has("after")) {
                            obj.put("after", if (isPagination) rawCursor else JSONObject.NULL)
                        }
                        // Only mutate keys that already exist in the captured template's `data`
                        // to avoid GraphQL persisted-query schema validation rejections.
                        val dataObj = obj.optJSONObject("data")
                        if (dataObj != null) {
                            if (variant.queryParam != null && dataObj.has("variant")) {
                                dataObj.put("variant", variant.queryParam)
                            }
                            if (reasonValue != null && dataObj.has("reason")) {
                                dataObj.put("reason", reasonValue)
                            }
                            if (dataObj.has("is_pull_to_refresh")) {
                                val existing = dataObj.opt("is_pull_to_refresh")
                                val pullFlag = isPullToRefresh && !isPagination
                                when (existing) {
                                    is Boolean -> dataObj.put("is_pull_to_refresh", pullFlag)
                                    is String -> dataObj.put("is_pull_to_refresh", if (pullFlag) "1" else "0")
                                    else -> dataObj.put("is_pull_to_refresh", if (pullFlag) 1 else 0)
                                }
                            }
                            if (dataObj.has("feed_view_info") && feedViewInfoJson.isNotBlank()) {
                                val existing = dataObj.opt("feed_view_info")
                                if (existing is JSONArray) {
                                    dataObj.put("feed_view_info", JSONArray(feedViewInfoJson))
                                } else {
                                    dataObj.put("feed_view_info", feedViewInfoJson)
                                }
                            }
                            if (dataObj.has("seen_posts") && seenParam.isNotBlank()) {
                                dataObj.put("seen_posts", seenParam)
                            }
                        }
                        "variables=" + URLEncoder.encode(obj.toString(), "UTF-8")
                    } else pair
                }
                "max_id" -> if (isPagination) "max_id=" + URLEncoder.encode(rawCursor, "UTF-8") else ""
                "reason" -> if (reasonValue != null) "reason=$reasonValue" else pair
                "is_pull_to_refresh" -> "is_pull_to_refresh=" + (if (isPullToRefresh && !isPagination) "1" else "0")
                "feed_view_info" -> if (feedViewInfoJson.isNotBlank()) {
                    "feed_view_info=" + URLEncoder.encode(feedViewInfoJson, "UTF-8")
                } else pair
                "seen_posts" -> if (seenParam.isNotBlank()) {
                    "seen_posts=" + URLEncoder.encode(seenParam, "UTF-8")
                } else pair
                else -> pair
            }
        }.split('&').filter { it.isNotBlank() }.joinToString("&")
    }

    private suspend fun executeFeedGraphQl(
        session: InstagramSession,
        docId: String,
        rawCursor: String?,
        deviceId: String,
        variant: InstagramFeedVariant = InstagramFeedVariant.HOME,
        isPullToRefresh: Boolean = false
    ): InstagramApiResult<JSONObject> {
        val isPagination = !rawCursor.isNullOrBlank()
        // 1) Replay the live captured Web template for exact parity with Instagram Web's rollout flags
        val liveTpl = InstagramWebBridge.getLiveFeedTemplate(variant, isPagination = isPagination)
        if (liveTpl != null) {
            val replayRes = replayLiveFeedTemplate(
                session = session,
                tpl = liveTpl,
                rawCursor = rawCursor,
                variant = variant,
                isPullToRefresh = isPullToRefresh
            )
            if (replayRes is InstagramApiResult.Success ||
                replayRes is InstagramApiResult.AuthRequired ||
                replayRes is InstagramApiResult.ChallengeRequired ||
                replayRes is InstagramApiResult.RateLimited
            ) {
                return replayRes
            }
        }

        // 2) Fallback: hardcoded doc_id query shape if no live template exists or replay errored
        if (docId.isBlank()) {
            return InstagramApiResult.Error("No feed GraphQL template available.")
        }
        val friendlyName = if (isPagination) {
            "PolarisFeedTimelinePaginationQuery"
        } else {
            "PolarisFeedTimelineRootV2Query"
        }
        val variablesJson = JSONObject().apply {
            put("after", rawCursor ?: JSONObject.NULL)
            put("before", JSONObject.NULL)
            put("first", 12)
            put("last", JSONObject.NULL)
            put(
                "data",
                JSONObject().apply {
                    put("device_id", "web_${deviceId.take(12)}")
                    put("is_async_ads_double_request", "0")
                    put("is_async_ads_in_headload_enabled", "0")
                    put("is_async_ads_rti", "0")
                    put("rti_delivery_backend", "0")
                }
            )
            put("__relay_internal__pv__PolarisIsLoggedInrelayprovider", true)
            put("__relay_internal__pv__PolarisFeedShareMenurelayprovider", false)
        }.toString()
        val referer = if (variant.queryParam != null) "$BASE_URL/?variant=${variant.queryParam}" else "$BASE_URL/"
        return executeGraphQlPost(session, docId, friendlyName, variablesJson, referer = referer)
    }

    private fun tagGraphQlCursor(page: InstagramPagedResult<InstagramPost>): InstagramPagedResult<InstagramPost> {
        val raw = page.nextMaxId?.takeIf { it.isNotBlank() && it != "null" } ?: return page
        val tagged = if (raw.startsWith(GQL_CURSOR_PREFIX)) raw else "$GQL_CURSOR_PREFIX$raw"
        return page.copy(nextMaxId = tagged)
    }

    suspend fun fetchStoriesTray(
        session: InstagramSession
    ): InstagramApiResult<List<InstagramStoryReel>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val activeSession = ensureWebSessionReady(session)

        val primaryUrl = "$BASE_URL/api/v1/feed/reels_tray/"
        var firstRes: InstagramApiResult<JSONObject>? = null
        var secondRes: InstagramApiResult<JSONObject>? = null
        if (!shouldSkipRoute("REST_STORIES", activeSession.dsUserId)) {
            val res1 = executeJsonGet(primaryUrl, activeSession)
            firstRes = res1
            if (res1 is InstagramApiResult.AuthRequired ||
                res1 is InstagramApiResult.ChallengeRequired ||
                res1 is InstagramApiResult.RateLimited
            ) {
                if (res1 is InstagramApiResult.RateLimited) triggerRateLimitBackoff()
                return res1
            }
            if (res1 is InstagramApiResult.Success) {
                val reels = InstagramWebParser.extractStoryReels(res1.data)
                if (reels.isNotEmpty()) {
                    recordRouteSuccess("REST_STORIES", activeSession.dsUserId)
                    return InstagramApiResult.Success(sortStoryReels(reels))
                }
                recordRouteFailure("REST_STORIES", activeSession.dsUserId)
            } else if (res1 is InstagramApiResult.Error) {
                recordRouteFailure("REST_STORIES", activeSession.dsUserId)
            }
        }

        // Fast return from recently captured WebView bridge stories before doing heavy HTML/GraphQL fallbacks
        getCachedBridgeStories(activeSession.dsUserId)?.let { cached ->
            return InstagramApiResult.Success(cached)
        }

        val latestSession = InstagramSessionStore.session.value
            .takeIf { it.isLoggedIn && it.sessionId == activeSession.sessionId } ?: activeSession

        if (!shouldSkipRoute("REST_STORIES", activeSession.dsUserId)) {
            val res2 = executeJsonGet("$BASE_URL/api/v1/feed/reels_tray/?reason=pull_to_refresh", latestSession)
            secondRes = res2
            if (res2 is InstagramApiResult.AuthRequired ||
                res2 is InstagramApiResult.ChallengeRequired ||
                res2 is InstagramApiResult.RateLimited
            ) {
                if (res2 is InstagramApiResult.RateLimited) triggerRateLimitBackoff()
                return res2
            }
            if (res2 is InstagramApiResult.Success) {
                val reels = InstagramWebParser.extractStoryReels(res2.data)
                if (reels.isNotEmpty()) {
                    recordRouteSuccess("REST_STORIES", activeSession.dsUserId)
                    return InstagramApiResult.Success(sortStoryReels(reels))
                }
            }
        }

        // Web SSR Relay + GraphQL fallback (reuse cached bootstrap if available)
        val freshBoot = getFreshBootstrap(latestSession.dsUserId)
        val cachedDocId = getCachedDocIds(latestSession.dsUserId).storiesTray
        if (freshBoot == null && cachedDocId.isNotBlank() && latestSession.csrfToken.isNotBlank()) {
            val gqlRes = executeGraphQlPost(
                session = latestSession,
                docId = cachedDocId,
                friendlyName = "PolarisStoriesV3TrayContainerQuery",
                variablesJson = """{"data":{"is_following_feed":false}}"""
            )
            when (gqlRes) {
                is InstagramApiResult.AuthRequired,
                is InstagramApiResult.ChallengeRequired -> return gqlRes
                is InstagramApiResult.RateLimited -> {
                    triggerRateLimitBackoff()
                    return gqlRes
                }
                is InstagramApiResult.Success -> {
                    val reels = InstagramWebParser.extractStoryReels(gqlRes.data)
                    if (reels.isNotEmpty() || InstagramWebParser.hasRecognizedStoryTrayContainer(gqlRes.data)) {
                        return InstagramApiResult.Success(sortStoryReels(reels))
                    }
                }
                is InstagramApiResult.Error -> Unit
            }
        }

        when (val bootstrapResult = fetchHomePageBootstrap(latestSession, forceRefresh = false)) {
            is BootstrapFetchResult.AuthRequired -> return InstagramApiResult.AuthRequired(bootstrapResult.message)
            is BootstrapFetchResult.ChallengeRequired -> return InstagramApiResult.ChallengeRequired(challengeUrl = bootstrapResult.challengeUrl)
            is BootstrapFetchResult.RateLimited -> return InstagramApiResult.RateLimited(bootstrapResult.message)
            is BootstrapFetchResult.Ready -> {
                val bootData = bootstrapResult.data
                if (!bootData.ssrStoryReels.isNullOrEmpty()) {
                    return InstagramApiResult.Success(sortStoryReels(bootData.ssrStoryReels))
                }
                if (bootData.storiesTrayDocId.isNotBlank()) {
                    val gqlRes = executeGraphQlPost(
                        session = bootstrapResult.session,
                        docId = bootData.storiesTrayDocId,
                        friendlyName = "PolarisStoriesV3TrayContainerQuery",
                        variablesJson = """{"data":{"is_following_feed":false}}"""
                    )
                    when (gqlRes) {
                        is InstagramApiResult.AuthRequired,
                        is InstagramApiResult.ChallengeRequired,
                        is InstagramApiResult.RateLimited -> return gqlRes
                        is InstagramApiResult.Success -> {
                            val reels = InstagramWebParser.extractStoryReels(gqlRes.data)
                            if (reels.isNotEmpty() || InstagramWebParser.hasRecognizedStoryTrayContainer(gqlRes.data)) {
                                return InstagramApiResult.Success(sortStoryReels(reels))
                            }
                        }
                        is InstagramApiResult.Error -> Unit
                    }
                }
                if (bootData.ssrStoryReels != null) {
                    return InstagramApiResult.Success(emptyList())
                }
            }
            is BootstrapFetchResult.Error -> Unit
        }

        getCachedBridgeStories(activeSession.dsUserId)?.let { cached ->
            return InstagramApiResult.Success(cached)
        }

        // Same-Origin WebView bridge fallback for Stories tray
        when (val bridgeRes = bridgeGetJson(primaryUrl, latestSession)) {
            is InstagramApiResult.Success -> {
                val reels = InstagramWebParser.extractStoryReels(bridgeRes.data)
                if (reels.isNotEmpty()) {
                    val sorted = sortStoryReels(reels)
                    storeBridgeStories(latestSession.dsUserId, sorted)
                    return InstagramApiResult.Success(sorted)
                }
            }
            is InstagramApiResult.AuthRequired -> return bridgeRes
            is InstagramApiResult.ChallengeRequired -> return bridgeRes
            else -> Unit
        }

        if (secondRes is InstagramApiResult.Success && InstagramWebParser.hasRecognizedStoryTrayContainer(secondRes.data)) {
            return InstagramApiResult.Success(emptyList())
        }
        if (firstRes is InstagramApiResult.Success && InstagramWebParser.hasRecognizedStoryTrayContainer(firstRes.data)) {
            return InstagramApiResult.Success(emptyList())
        }
        return when {
            firstRes is InstagramApiResult.Error -> firstRes
            secondRes is InstagramApiResult.Error -> secondRes
            else -> InstagramApiResult.Error("Could not load Stories tray from Instagram.")
        }
    }

    private fun sortStoryReels(reels: List<InstagramStoryReel>): List<InstagramStoryReel> {
        return reels.sortedWith(
            compareByDescending<InstagramStoryReel> { it.hasUnseen }
                .thenByDescending { it.latestReelMedia }
        )
    }

    suspend fun fetchStoryReelMedia(
        session: InstagramSession,
        userId: String,
        username: String = ""
    ): InstagramApiResult<List<InstagramStoryItem>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val activeSession = ensureWebSessionReady(session)
        val encodedId = URLEncoder.encode(userId, "UTF-8")

        val url = "$BASE_URL/api/v1/feed/reels_media/?reel_ids=$encodedId"
        val res = executeJsonGet(url, activeSession)
        val primaryItems = (res as? InstagramApiResult.Success)
            ?.let { InstagramWebParser.extractStoryItemsFromPayload(it.data, userId) }
            .orEmpty()
        if (res is InstagramApiResult.Success && primaryItems.isNotEmpty()) {
            return InstagramApiResult.Success(primaryItems)
        }
        if (res is InstagramApiResult.AuthRequired ||
            res is InstagramApiResult.ChallengeRequired ||
            res is InstagramApiResult.RateLimited
        ) {
            return res
        }

        // Fallback 1: user story REST endpoint
        val fallbackUrl = "$BASE_URL/api/v1/feed/user/$encodedId/story/"
        val fbRes = executeJsonGet(fallbackUrl, activeSession)
        val fbItems = (fbRes as? InstagramApiResult.Success)
            ?.let { InstagramWebParser.extractStoryItemsFromPayload(it.data, userId) }
            .orEmpty()
        if (fbRes is InstagramApiResult.Success && fbItems.isNotEmpty()) {
            return InstagramApiResult.Success(fbItems)
        }
        if (fbRes is InstagramApiResult.AuthRequired ||
            fbRes is InstagramApiResult.ChallengeRequired ||
            fbRes is InstagramApiResult.RateLimited
        ) {
            return fbRes
        }

        // Fallback 2: GraphQL reels media query if doc_id was discovered
        val cachedDocId = getFreshBootstrap(activeSession.dsUserId)?.storiesMediaDocId.orEmpty()
            .ifBlank { getCachedDocIds(activeSession.dsUserId).storiesMedia }
        if (cachedDocId.isNotBlank()) {
            val vars = JSONObject().apply {
                put("reel_ids_arr", org.json.JSONArray().put(userId))
            }.toString()
            val gqlRes = executeGraphQlPost(activeSession, cachedDocId, "PolarisStoriesV3ReelPageGalleryQuery", vars)
            if (gqlRes is InstagramApiResult.Success) {
                val gqlItems = InstagramWebParser.extractStoryItemsFromPayload(gqlRes.data, userId)
                if (gqlItems.isNotEmpty()) return InstagramApiResult.Success(gqlItems)
            }
        }

        // Fallback 3: Web SSR story page (/stories/<username>/)
        if (username.isNotBlank()) {
            val storyUrl = "$BASE_URL/stories/${URLEncoder.encode(username, "UTF-8")}/"
            val htmlRes = fetchHtmlWithSession(storyUrl, activeSession)
            if (htmlRes is InstagramApiResult.Success) {
                val parsed = InstagramWebParser.parseHtmlBootstrap(htmlRes.data, targetStoryUserId = userId)
                if (!parsed.ssrStoryItems.isNullOrEmpty()) {
                    return InstagramApiResult.Success(parsed.ssrStoryItems)
                }
            }
        }

        // Fallback 4: Same-Origin WebView fetch for Story media
        for (bridgeUrl in listOf(url, fallbackUrl)) {
            val br = bridgeGetJson(bridgeUrl, activeSession) ?: break
            if (br is InstagramApiResult.Success) {
                val bItems = InstagramWebParser.extractStoryItemsFromPayload(br.data, userId)
                if (bItems.isNotEmpty()) return InstagramApiResult.Success(bItems)
            }
            if (br is InstagramApiResult.AuthRequired || br is InstagramApiResult.ChallengeRequired) return br
        }

        return when {
            res is InstagramApiResult.Success -> InstagramApiResult.Success(primaryItems)
            fbRes is InstagramApiResult.Success -> InstagramApiResult.Success(fbItems)
            res is InstagramApiResult.Error -> res
            fbRes is InstagramApiResult.Error -> fbRes
            else -> InstagramApiResult.Error("Stories unavailable.")
        }
    }

    suspend fun fetchMediaInfo(
        session: InstagramSession,
        mediaId: String
    ): InstagramApiResult<InstagramPost> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val numericId = mediaId.substringBefore('_').trim()
        if (numericId.isBlank()) return InstagramApiResult.Error("Invalid media ID.")
        val activeSession = if (session.csrfToken.isNotBlank()) session else ensureWebSessionReady(session)
        val url = "$BASE_URL/api/v1/media/${URLEncoder.encode(numericId, "UTF-8")}/info/"
        val res = executeJsonGet(url, activeSession, highPriority = true)
        when (res) {
            is InstagramApiResult.Success -> {
                val items = res.data.optJSONArray("items")
                val obj = items?.optJSONObject(0)
                val post = obj?.let(InstagramWebParser::parsePost)
                if (post != null) return InstagramApiResult.Success(post)
            }
            is InstagramApiResult.AuthRequired -> return res
            is InstagramApiResult.ChallengeRequired -> return res
            is InstagramApiResult.RateLimited -> return res
            is InstagramApiResult.Error -> Unit
        }
        // Same-Origin WebView fallback preserves full original-quality video_dash_manifest
        return when (val br = bridgeGetJson(url, activeSession)) {
            is InstagramApiResult.Success -> {
                val items = br.data.optJSONArray("items")
                val obj = items?.optJSONObject(0)
                val post = obj?.let(InstagramWebParser::parsePost)
                if (post != null) InstagramApiResult.Success(post)
                else InstagramApiResult.Error("Media details unavailable.")
            }
            is InstagramApiResult.AuthRequired -> br
            is InstagramApiResult.ChallengeRequired -> br
            is InstagramApiResult.RateLimited -> br
            is InstagramApiResult.Error -> br
            null -> (res as? InstagramApiResult.Error) ?: InstagramApiResult.Error("Media details unavailable.")
        }
    }

    suspend fun fetchSavedPosts(
        session: InstagramSession,
        maxId: String? = null
    ): InstagramApiResult<InstagramPagedResult<InstagramPost>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val activeSession = ensureWebSessionReady(session)
        val url = buildString {
            append("$BASE_URL/api/v1/feed/saved/posts/")
            if (!maxId.isNullOrBlank()) {
                append("?max_id=")
                append(URLEncoder.encode(maxId, "UTF-8"))
            }
        }
        val rawRes = executeJsonGet(url, activeSession)
        val effectiveRes = if (rawRes is InstagramApiResult.Error) {
            bridgeGetJson(url, activeSession) ?: rawRes
        } else {
            rawRes
        }
        return when (effectiveRes) {
            is InstagramApiResult.Success -> {
                val posts = mutableListOf<InstagramPost>()
                val arr = effectiveRes.data.optJSONArray("items")
                    ?: effectiveRes.data.optJSONObject("data")?.optJSONArray("items")
                    ?: effectiveRes.data.optJSONArray("feed_items")
                    ?: effectiveRes.data.optJSONObject("data")?.optJSONArray("feed_items")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val entry = arr.optJSONObject(i) ?: continue
                        val media = entry.optJSONObject("media")
                            ?: entry.optJSONObject("media_or_ad")
                            ?: entry
                        InstagramWebParser.parsePost(media)?.copy(hasSaved = true)?.let(posts::add)
                    }
                } else {
                    posts.addAll(InstagramWebParser.extractFeedPosts(effectiveRes.data).map { it.copy(hasSaved = true) })
                }
                val dataObj = effectiveRes.data.optJSONObject("data")
                val nextMaxId = effectiveRes.data.takeIf { !it.isNull("next_max_id") }
                    ?.optString("next_max_id")
                    ?.takeIf { it.isNotBlank() && it != "null" }
                    ?: dataObj?.takeIf { !it.isNull("next_max_id") }
                        ?.optString("next_max_id")
                        ?.takeIf { it.isNotBlank() && it != "null" }
                val moreAvailable = when {
                    effectiveRes.data.has("more_available") && !effectiveRes.data.isNull("more_available") ->
                        effectiveRes.data.optBoolean("more_available", nextMaxId != null)
                    dataObj != null && dataObj.has("more_available") && !dataObj.isNull("more_available") ->
                        dataObj.optBoolean("more_available", nextMaxId != null)
                    else -> nextMaxId != null
                }
                InstagramApiResult.Success(
                    InstagramPagedResult(
                        items = posts.distinctBy { it.id },
                        nextMaxId = nextMaxId,
                        moreAvailable = moreAvailable && nextMaxId != null
                    )
                )
            }
            is InstagramApiResult.AuthRequired -> effectiveRes
            is InstagramApiResult.ChallengeRequired -> effectiveRes
            is InstagramApiResult.RateLimited -> effectiveRes
            is InstagramApiResult.Error -> effectiveRes
        }
    }

    suspend fun fetchUserProfile(
        session: InstagramSession,
        username: String
    ): InstagramApiResult<InstagramProfilePayload> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val cleanInput = username.trim().removePrefix("@")
        val cleanUsername = cleanInput.lowercase(Locale.US)
        if (cleanUsername.isBlank()) {
            return InstagramApiResult.Error("Invalid username.")
        }
        val activeSession = ensureWebSessionReady(session)

        val isOwnProfile = cleanUsername == "me" ||
            cleanUsername == activeSession.dsUserId ||
            (activeSession.username.isNotBlank() && cleanUsername == activeSession.username.lowercase(Locale.US))
        val isNumericId = cleanUsername.all { it.isDigit() } && cleanUsername.length >= 4

        var lastAuthIssue: InstagramApiResult.AuthRequired? = null
        var lastRateLimitIssue: InstagramApiResult.RateLimited? = null
        var lastError: InstagramApiResult.Error? = null

        fun canViewPosts(user: InstagramUser): Boolean {
            return user.id.isNotBlank() &&
                (!user.isPrivate || user.id == activeSession.dsUserId || user.isFollowedByViewer)
        }

        fun mergeProfileUsers(base: InstagramUser?, incoming: InstagramUser?): InstagramUser? {
            if (base == null) return incoming
            if (incoming == null) return base
            return InstagramUser(
                id = incoming.id.ifBlank { base.id },
                username = incoming.username.ifBlank { base.username },
                fullName = incoming.fullName.ifBlank { base.fullName },
                profilePicUrl = incoming.profilePicUrl.ifBlank { base.profilePicUrl },
                isVerified = incoming.isVerified || base.isVerified,
                isPrivate = if (incoming.countsKnown) incoming.isPrivate else base.isPrivate,
                biography = incoming.biography.ifBlank { base.biography },
                externalUrl = incoming.externalUrl.ifBlank { base.externalUrl },
                postCount = if (incoming.countsKnown) incoming.postCount else base.postCount,
                followerCount = if (incoming.countsKnown) incoming.followerCount else base.followerCount,
                followingCount = if (incoming.countsKnown) incoming.followingCount else base.followingCount,
                hasActiveStory = incoming.hasActiveStory || base.hasActiveStory,
                isFollowedByViewer = incoming.isFollowedByViewer || base.isFollowedByViewer,
                countsKnown = incoming.countsKnown || base.countsKnown
            )
        }

        suspend fun tryBridgeProfile(
            targetName: String,
            existingUser: InstagramUser? = null
        ): InstagramApiResult<InstagramProfilePayload>? {
            val ctx = InstagramSessionStore.getAppContext() ?: return null
            if (targetName.isBlank()) return null
            val bridgeRes = InstagramWebBridge.fetchProfileWithPosts(
                context = ctx,
                session = activeSession,
                username = targetName
            )
            if (bridgeRes.authRequired) {
                return InstagramApiResult.AuthRequired(bridgeRes.error ?: "Session expired. Please sign in again.")
            }
            if (bridgeRes.challengeUrl.isNotBlank()) {
                return InstagramApiResult.ChallengeRequired(challengeUrl = bridgeRes.challengeUrl)
            }
            val mergedUser = mergeProfileUsers(existingUser, bridgeRes.user)
            if (mergedUser != null && (bridgeRes.posts.isNotEmpty() || existingUser == null || mergedUser.countsKnown || mergedUser.biography.isNotBlank())) {
                val (nextTag, more) = tagBridgeCursor(bridgeRes.nextMaxId, bridgeRes.moreAvailable)
                val finalPosts = bridgeRes.posts.map { p ->
                    if (p.owner.username.isBlank() || p.owner.id.isBlank()) {
                        p.copy(owner = mergeProfileUsers(p.owner, mergedUser) ?: mergedUser)
                    } else p
                }
                return InstagramApiResult.Success(
                    InstagramProfilePayload(
                        user = mergedUser,
                        posts = finalPosts,
                        nextMaxId = nextTag,
                        moreAvailable = more
                    )
                )
            }
            return null
        }

        suspend fun buildPayloadFromUser(user: InstagramUser, profileHtml: String = ""): InstagramProfilePayload {
            if (!canViewPosts(user)) {
                return InstagramProfilePayload(user = user, posts = emptyList())
            }
            val postsRes = fetchUserPosts(
                session = activeSession,
                userId = user.id,
                maxId = null,
                refererUsername = user.username,
                fallbackOwner = user,
                profileHtmlHint = profileHtml
            )
            val basePayload = when (postsRes) {
                is InstagramApiResult.Success -> InstagramProfilePayload(
                    user = user,
                    posts = postsRes.data.items,
                    nextMaxId = postsRes.data.nextMaxId,
                    moreAvailable = postsRes.data.moreAvailable
                )
                is InstagramApiResult.AuthRequired -> InstagramProfilePayload(
                    user = user,
                    posts = emptyList(),
                    postsError = postsRes.message
                )
                is InstagramApiResult.ChallengeRequired -> InstagramProfilePayload(
                    user = user,
                    posts = emptyList(),
                    postsError = postsRes.message
                )
                is InstagramApiResult.RateLimited -> InstagramProfilePayload(
                    user = user,
                    posts = emptyList(),
                    postsError = postsRes.message
                )
                is InstagramApiResult.Error -> InstagramProfilePayload(
                    user = user,
                    posts = emptyList(),
                    postsError = postsRes.message
                )
            }
            if (basePayload.posts.isEmpty() && user.username.isNotBlank() && (!user.countsKnown || user.postCount > 0)) {
                val br = tryBridgeProfile(user.username, user)
                if (br is InstagramApiResult.Success && (br.data.posts.isNotEmpty() || br.data.user.biography.isNotBlank())) {
                    return br.data
                }
            }
            return basePayload
        }

        // 0) Direct user-id path (own profile or numeric user ID)
        val directUserId = when {
            isOwnProfile -> activeSession.dsUserId
            isNumericId -> cleanUsername
            else -> ""
        }
        if (directUserId.isNotBlank()) {
            val infoUrl = "$BASE_URL/api/v1/users/${URLEncoder.encode(directUserId, "UTF-8")}/info/"
            when (val infoRes = executeJsonGet(infoUrl, activeSession)) {
                is InstagramApiResult.ChallengeRequired -> return infoRes
                is InstagramApiResult.AuthRequired -> lastAuthIssue = infoRes
                is InstagramApiResult.RateLimited -> lastRateLimitIssue = infoRes
                is InstagramApiResult.Error -> lastError = infoRes
                is InstagramApiResult.Success -> {
                    val userObj = infoRes.data.optJSONObject("user")
                    if (userObj != null) {
                        val user = InstagramWebParser.parseUser(userObj)
                        return InstagramApiResult.Success(buildPayloadFromUser(user))
                    }
                }
            }
        }

        // If looking up "me" and info endpoint failed, try current_user directly without repeating /info/
        if (isOwnProfile) {
            when (val meRes = fetchCurrentUser(activeSession, skipInfoEndpoint = directUserId.isNotBlank())) {
                is InstagramApiResult.ChallengeRequired -> return meRes
                is InstagramApiResult.AuthRequired -> lastAuthIssue = meRes
                is InstagramApiResult.RateLimited -> lastRateLimitIssue = meRes
                is InstagramApiResult.Error -> lastError = meRes
                is InstagramApiResult.Success -> {
                    return InstagramApiResult.Success(buildPayloadFromUser(meRes.data))
                }
            }
        }

        val lookupName = if (isOwnProfile) activeSession.username.lowercase(Locale.US) else cleanUsername
        if (lookupName.isNotBlank() && !isNumericId) {
            val encodedName = URLEncoder.encode(lookupName, "UTF-8")
            val profileReferer = "$BASE_URL/$lookupName/"

            // 1) Primary web_profile_info endpoint (skipped while cooling down after edge WAF failures)
            if (!shouldSkipRoute("REST_WEB_PROFILE", activeSession.dsUserId)) {
                val webUrl = "$BASE_URL/api/v1/users/web_profile_info/?username=$encodedName"
                when (val res = executeJsonGet(webUrl, activeSession, referer = profileReferer)) {
                    is InstagramApiResult.ChallengeRequired -> return res
                    is InstagramApiResult.AuthRequired -> lastAuthIssue = res
                    is InstagramApiResult.RateLimited -> {
                        triggerRateLimitBackoff()
                        lastRateLimitIssue = res
                    }
                    is InstagramApiResult.Error -> {
                        recordRouteFailure("REST_WEB_PROFILE", activeSession.dsUserId)
                        lastError = res
                    }
                    is InstagramApiResult.Success -> {
                        val userObj = res.data.optJSONObject("data")?.optJSONObject("user")
                        if (userObj != null) {
                            recordRouteSuccess("REST_WEB_PROFILE", activeSession.dsUserId)
                            val user = InstagramWebParser.parseGraphUser(userObj)
                            val timeline = userObj.optJSONObject("edge_owner_to_timeline_media")
                            val edges = timeline?.optJSONArray("edges")
                            val posts = mutableListOf<InstagramPost>()
                            if (edges != null) {
                                for (i in 0 until edges.length()) {
                                    val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                                    InstagramWebParser.parseGraphNodePost(node, user)?.let(posts::add)
                                }
                            }
                            val pageInfo = timeline?.optJSONObject("page_info")
                            val hasNext = pageInfo?.optBoolean("has_next_page", false) == true
                            val endCursor = pageInfo?.optString("end_cursor")?.takeIf { it.isNotBlank() && it != "null" }

                            if (posts.isEmpty() && canViewPosts(user) && (!user.countsKnown || user.postCount > 0)) {
                                return InstagramApiResult.Success(buildPayloadFromUser(user))
                            }

                            val taggedCursor = endCursor?.let { if (it.startsWith(GQL_CURSOR_PREFIX)) it else "$GQL_CURSOR_PREFIX$it" }
                            return InstagramApiResult.Success(
                                InstagramProfilePayload(
                                    user = user,
                                    posts = posts.distinctBy { it.id },
                                    nextMaxId = if (hasNext) taggedCursor else null,
                                    moreAvailable = hasNext && taggedCursor != null
                                )
                            )
                        } else {
                            recordRouteFailure("REST_WEB_PROFILE", activeSession.dsUserId)
                            lastError = InstagramApiResult.Error("Account @$lookupName was not found.")
                        }
                    }
                }
            }

            // 2) Fallback: REST v1 usernameinfo endpoint
            if (!shouldSkipRoute("REST_USERNAME_INFO", activeSession.dsUserId)) {
                val usernameInfoUrl = "$BASE_URL/api/v1/users/$encodedName/usernameinfo/"
                when (val infoRes = executeJsonGet(usernameInfoUrl, activeSession, referer = profileReferer)) {
                    is InstagramApiResult.ChallengeRequired -> return infoRes
                    is InstagramApiResult.AuthRequired -> lastAuthIssue = infoRes
                    is InstagramApiResult.RateLimited -> {
                        triggerRateLimitBackoff()
                        lastRateLimitIssue = infoRes
                    }
                    is InstagramApiResult.Error -> {
                        recordRouteFailure("REST_USERNAME_INFO", activeSession.dsUserId)
                        if (lastError == null) lastError = infoRes
                    }
                    is InstagramApiResult.Success -> {
                        val userObj = infoRes.data.optJSONObject("user")
                        if (userObj != null) {
                            recordRouteSuccess("REST_USERNAME_INFO", activeSession.dsUserId)
                            val user = InstagramWebParser.parseUser(userObj)
                            return InstagramApiResult.Success(buildPayloadFromUser(user))
                        }
                        recordRouteFailure("REST_USERNAME_INFO", activeSession.dsUserId)
                    }
                }
            }

            // 3) Fallback: web topsearch exact username match -> user info + feed
            val searchUrl = "$BASE_URL/api/v1/web/search/topsearch/?context=blended&query=$encodedName&rank_token=0.5&include_reel=true"
            when (val searchRes = executeJsonGet(searchUrl, activeSession, referer = "$BASE_URL/")) {
                is InstagramApiResult.ChallengeRequired -> return searchRes
                is InstagramApiResult.AuthRequired -> if (lastAuthIssue == null) lastAuthIssue = searchRes
                is InstagramApiResult.RateLimited -> if (lastRateLimitIssue == null) lastRateLimitIssue = searchRes
                is InstagramApiResult.Error -> Unit
                is InstagramApiResult.Success -> {
                    val usersArr = searchRes.data.optJSONArray("users")
                    var matchedUser: InstagramUser? = null
                    if (usersArr != null) {
                        for (i in 0 until usersArr.length()) {
                            val uObj = usersArr.optJSONObject(i)?.optJSONObject("user") ?: continue
                            val u = InstagramWebParser.parseUser(uObj)
                            if (u.username.equals(lookupName, ignoreCase = true)) {
                                matchedUser = u
                                break
                            }
                        }
                    }
                    if (matchedUser != null) {
                        val enriched = if (matchedUser.id.isNotBlank()) {
                            val detailRes = executeJsonGet(
                                "$BASE_URL/api/v1/users/${URLEncoder.encode(matchedUser.id, "UTF-8")}/info/",
                                activeSession,
                                referer = profileReferer
                            )
                            if (detailRes is InstagramApiResult.Success) {
                                detailRes.data.optJSONObject("user")?.let(InstagramWebParser::parseUser) ?: matchedUser
                            } else {
                                matchedUser
                            }
                        } else {
                            matchedUser
                        }
                        return InstagramApiResult.Success(buildPayloadFromUser(enriched))
                    }
                }
            }

            // 4) Fallback: Web SSR HTML profile page + GraphQL profile info discovery
            when (val htmlRes = fetchHtmlWithSession(profileReferer, activeSession)) {
                is InstagramApiResult.ChallengeRequired -> return htmlRes
                is InstagramApiResult.AuthRequired -> if (lastAuthIssue == null) lastAuthIssue = htmlRes
                is InstagramApiResult.RateLimited -> if (lastRateLimitIssue == null) lastRateLimitIssue = htmlRes
                is InstagramApiResult.Error -> Unit
                is InstagramApiResult.Success -> {
                    val html = htmlRes.data
                    val discoveredIds = mergeCachedDocIds(
                        activeSession.dsUserId,
                        InstagramWebParser.extractDocIdsFromText(html)
                    )
                    val parsed = InstagramWebParser.parseProfileFromHtml(
                        html = html,
                        targetUsername = lookupName,
                        viewerUserId = activeSession.dsUserId
                    )
                    if (parsed != null) {
                        var resolvedUser = parsed.user
                        // Enrich missing bio/counts via GraphQL PolarisProfilePageContentQuery if available
                        if (!resolvedUser.countsKnown && resolvedUser.id.isNotBlank()) {
                            val pageDocIds = if (discoveredIds.hasProfilePage) discoveredIds else {
                                discoverDocIdsFromHtmlAndBundles(html, activeSession, needProfilePage = true)
                            }
                            if (pageDocIds.hasProfilePage) {
                                val vars = JSONObject().apply {
                                    put("id", resolvedUser.id)
                                    put("render_surface", "PROFILE")
                                }.toString()
                                val gqlProfileRes = executeGraphQlPost(
                                    activeSession,
                                    pageDocIds.profilePage,
                                    "PolarisProfilePageContentQuery",
                                    vars,
                                    referer = profileReferer
                                )
                                if (gqlProfileRes is InstagramApiResult.Success) {
                                    val userNode = gqlProfileRes.data.optJSONObject("data")?.optJSONObject("user")
                                    if (userNode != null) {
                                        val enriched = InstagramWebParser.parseUser(userNode)
                                        if (enriched.id.isNotBlank() || enriched.username.isNotBlank()) {
                                            resolvedUser = enriched.copy(
                                                id = enriched.id.ifBlank { resolvedUser.id },
                                                username = enriched.username.ifBlank { resolvedUser.username },
                                                profilePicUrl = enriched.profilePicUrl.ifBlank { resolvedUser.profilePicUrl }
                                            )
                                        }
                                    }
                                } else if (gqlProfileRes is InstagramApiResult.Error) {
                                    invalidateDocIdIfQueryError(activeSession.dsUserId, gqlProfileRes.message, isProfilePage = true)
                                }
                            }
                        }

                        if (parsed.posts.isEmpty() && canViewPosts(resolvedUser)) {
                            return InstagramApiResult.Success(buildPayloadFromUser(resolvedUser, profileHtml = html))
                        }
                        val taggedCursor = parsed.nextMaxId?.takeIf { it.isNotBlank() && it != "null" }?.let {
                            if (it.startsWith(GQL_CURSOR_PREFIX)) it else "$GQL_CURSOR_PREFIX$it"
                        }
                        return InstagramApiResult.Success(
                            parsed.copy(
                                user = resolvedUser,
                                nextMaxId = taggedCursor,
                                moreAvailable = parsed.moreAvailable && taggedCursor != null
                            )
                        )
                    }
                }
            }

            // 5) Definitive fallback: authenticated Chromium WebView bridge
            tryBridgeProfile(lookupName)?.let { return it }
        }

        return lastRateLimitIssue ?: lastError ?: lastAuthIssue ?: InstagramApiResult.Error("Account @$cleanUsername could not be loaded.")
    }

    suspend fun fetchUserPosts(
        session: InstagramSession,
        userId: String,
        maxId: String? = null,
        refererUsername: String = "",
        fallbackOwner: InstagramUser? = null,
        profileHtmlHint: String = "",
        existingIds: Set<String> = emptySet()
    ): InstagramApiResult<InstagramPagedResult<InstagramPost>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val activeSession = ensureWebSessionReady(session)
        val appCtx = InstagramSessionStore.getAppContext()
        val cleanRefererUser = refererUsername.trim().removePrefix("@").lowercase(Locale.US)
        val referer = if (cleanRefererUser.isNotBlank()) "$BASE_URL/$cleanRefererUser/" else "$BASE_URL/"

        // Route WebView-bridge cursors directly to the warm profile WebView paginator
        if (maxId?.startsWith(WB_CURSOR_PREFIX) == true) {
            if (appCtx == null || cleanRefererUser.isBlank()) {
                return InstagramApiResult.Error("Could not load more posts for this profile.")
            }
            val rawCursor = maxId.removePrefix(WB_CURSOR_PREFIX).takeIf { it.isNotBlank() && it != "null" }
            val bridgeRes = InstagramWebBridge.loadMoreProfilePosts(
                context = appCtx,
                session = activeSession,
                username = cleanRefererUser,
                fallbackOwner = fallbackOwner,
                cursor = rawCursor,
                existingIds = existingIds
            )
            if (bridgeRes.authRequired) {
                return InstagramApiResult.AuthRequired(bridgeRes.error ?: "Session expired. Please sign in again.")
            }
            if (bridgeRes.challengeUrl.isNotBlank()) {
                return InstagramApiResult.ChallengeRequired(challengeUrl = bridgeRes.challengeUrl)
            }
            val (nextTag, more) = tagBridgeCursor(bridgeRes.nextMaxId, bridgeRes.moreAvailable)
            return InstagramApiResult.Success(
                InstagramPagedResult(
                    items = bridgeRes.posts,
                    nextMaxId = nextTag,
                    moreAvailable = more
                )
            )
        }

        fun parseUserPostsResponse(json: JSONObject): InstagramPagedResult<InstagramPost> {
            val posts = mutableListOf<InstagramPost>()
            val items = json.optJSONArray("items")
            if (items != null) {
                for (i in 0 until items.length()) {
                    val obj = items.optJSONObject(i) ?: continue
                    InstagramWebParser.parsePost(obj, fallbackOwner)?.let(posts::add)
                }
            }
            val nextMaxId = json.takeIf { !it.isNull("next_max_id") }
                ?.optString("next_max_id")
                ?.takeIf { it.isNotBlank() && it != "null" }
            val moreAvailable = json.optBoolean("more_available", nextMaxId != null)
            return InstagramPagedResult(
                items = posts.distinctBy { it.id },
                nextMaxId = nextMaxId,
                moreAvailable = moreAvailable && nextMaxId != null
            )
        }

        val isGqlCursor = maxId?.startsWith(GQL_CURSOR_PREFIX) == true
        val rawCursor = if (isGqlCursor) maxId?.removePrefix(GQL_CURSOR_PREFIX) else maxId

        // 1) GraphQL PolarisProfilePostsQuery (works for BOTH initial load and GraphQL pagination!)
        if (cleanRefererUser.isNotBlank() && (rawCursor.isNullOrBlank() || isGqlCursor)) {
            var docIds = getCachedDocIds(activeSession.dsUserId)
            if (!docIds.hasProfilePosts) {
                val htmlForScan = profileHtmlHint.ifBlank {
                    (fetchHtmlWithSession(referer, activeSession) as? InstagramApiResult.Success)?.data.orEmpty()
                }
                if (htmlForScan.isNotBlank()) {
                    docIds = discoverDocIdsFromHtmlAndBundles(
                        html = htmlForScan,
                        session = activeSession,
                        needProfilePosts = true
                    )
                }
            }
            if (docIds.hasProfilePosts) {
                val vars = JSONObject().apply {
                    put("after", rawCursor ?: JSONObject.NULL)
                    put("before", JSONObject.NULL)
                    put("first", 12)
                    put("last", JSONObject.NULL)
                    put("username", cleanRefererUser)
                    put(
                        "data",
                        JSONObject().apply {
                            put("count", 12)
                            put("include_reel_media_seen_timestamp", true)
                            put("include_relationship_info", true)
                            put("latest_besties_reel_media", true)
                            put("latest_reel_media", true)
                        }
                    )
                    put("__relay_internal__pv__PolarisIsLoggedInrelayprovider", true)
                    put("__relay_internal__pv__PolarisFeedShareMenurelayprovider", false)
                }.toString()
                val gqlRes = executeGraphQlPost(
                    activeSession,
                    docIds.profilePosts,
                    "PolarisProfilePostsQuery",
                    vars,
                    referer = referer
                )
                when (gqlRes) {
                    is InstagramApiResult.ChallengeRequired,
                    is InstagramApiResult.RateLimited -> return gqlRes
                    is InstagramApiResult.Success -> {
                        val page = InstagramWebParser.extractFeedPageFromJson(gqlRes.data, fallbackOwner)
                        if (page.items.isNotEmpty() ||
                            (InstagramWebParser.hasRecognizedFeedContainer(gqlRes.data) && !page.moreAvailable)
                        ) {
                            return InstagramApiResult.Success(tagGraphQlCursor(page))
                        }
                    }
                    is InstagramApiResult.Error -> {
                        invalidateDocIdIfQueryError(activeSession.dsUserId, gqlRes.message, isProfilePosts = true)
                    }
                    is InstagramApiResult.AuthRequired -> Unit
                }
            }
        }

        // 2) REST username-based endpoint (safe even if numeric userId was fallback-extracted)
        var lastErrorRes: InstagramApiResult<InstagramPagedResult<InstagramPost>>? = null
        if (cleanRefererUser.isNotBlank()) {
            val unameUrl = buildString {
                append("$BASE_URL/api/v1/feed/user/${URLEncoder.encode(cleanRefererUser, "UTF-8")}/username/?count=")
                append(if (isGqlCursor) 30 else 18)
                if (!isGqlCursor && !rawCursor.isNullOrBlank()) {
                    append("&max_id=")
                    append(URLEncoder.encode(rawCursor, "UTF-8"))
                }
            }
            val unameRes = executeJsonGet(unameUrl, activeSession, referer = referer)
            when (unameRes) {
                is InstagramApiResult.ChallengeRequired,
                is InstagramApiResult.RateLimited -> return unameRes
                is InstagramApiResult.Success -> {
                    val parsed = parseUserPostsResponse(unameRes.data)
                    if (parsed.items.isNotEmpty()) return InstagramApiResult.Success(parsed)
                    lastErrorRes = InstagramApiResult.Success(parsed)
                }
                is InstagramApiResult.AuthRequired -> lastErrorRes = unameRes
                is InstagramApiResult.Error -> lastErrorRes = unameRes
            }
        }

        // 3) REST user-id endpoint
        if (userId.isNotBlank()) {
            val url = buildString {
                append("$BASE_URL/api/v1/feed/user/${URLEncoder.encode(userId, "UTF-8")}/?count=")
                append(if (isGqlCursor) 30 else 18)
                if (!isGqlCursor && !rawCursor.isNullOrBlank()) {
                    append("&max_id=")
                    append(URLEncoder.encode(rawCursor, "UTF-8"))
                }
            }
            val res = executeJsonGet(url, activeSession, referer = referer)
            when (res) {
                is InstagramApiResult.ChallengeRequired,
                is InstagramApiResult.RateLimited -> return res
                is InstagramApiResult.Success -> return InstagramApiResult.Success(parseUserPostsResponse(res.data))
                is InstagramApiResult.AuthRequired -> return res
                is InstagramApiResult.Error -> {
                    if (lastErrorRes !is InstagramApiResult.Success) {
                        lastErrorRes = res
                    }
                }
            }
        }

        // 4) Definitive fallback: authenticated Chromium WebView bridge
        if (appCtx != null && cleanRefererUser.isNotBlank()) {
            val bridgeRes = if (rawCursor.isNullOrBlank()) {
                InstagramWebBridge.fetchProfileWithPosts(
                    context = appCtx,
                    session = activeSession,
                    username = cleanRefererUser
                )
            } else {
                InstagramWebBridge.loadMoreProfilePosts(
                    context = appCtx,
                    session = activeSession,
                    username = cleanRefererUser,
                    fallbackOwner = fallbackOwner,
                    cursor = rawCursor,
                    existingIds = existingIds
                )
            }
            if (bridgeRes.authRequired) {
                return InstagramApiResult.AuthRequired(bridgeRes.error ?: "Session expired. Please sign in again.")
            }
            if (bridgeRes.challengeUrl.isNotBlank()) {
                return InstagramApiResult.ChallengeRequired(challengeUrl = bridgeRes.challengeUrl)
            }
            if (bridgeRes.posts.isNotEmpty()) {
                val (nextTag, more) = tagBridgeCursor(bridgeRes.nextMaxId, bridgeRes.moreAvailable)
                return InstagramApiResult.Success(
                    InstagramPagedResult(
                        items = bridgeRes.posts,
                        nextMaxId = nextTag,
                        moreAvailable = more
                    )
                )
            }
        }

        return lastErrorRes ?: InstagramApiResult.Error("Could not load posts for this profile.")
    }

    suspend fun fetchUserReels(
        session: InstagramSession,
        userId: String,
        maxId: String? = null,
        refererUsername: String = "",
        fallbackOwner: InstagramUser? = null
    ): InstagramApiResult<InstagramPagedResult<InstagramPost>> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val activeSession = ensureWebSessionReady(session)
        val cleanRefererUser = refererUsername.trim().removePrefix("@").lowercase(Locale.US)
        val referer = if (cleanRefererUser.isNotBlank()) "$BASE_URL/$cleanRefererUser/reels/" else "$BASE_URL/"
        val formBodyStr = buildString {
            append("target_user_id=").append(URLEncoder.encode(userId, "UTF-8"))
            append("&page_size=12")
            append("&include_feed_video=true")
            if (!maxId.isNullOrBlank()) {
                append("&max_id=").append(URLEncoder.encode(maxId, "UTF-8"))
            }
        }
        val body = formBodyStr.toRequestBody("application/x-www-form-urlencoded".toMediaType())
        val res = executeJsonPost("$BASE_URL/api/v1/clips/user/", activeSession, referer = referer, body = body)
        when (res) {
            is InstagramApiResult.Success -> {
                val posts = mutableListOf<InstagramPost>()
                val items = res.data.optJSONArray("items")
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val entry = items.optJSONObject(i) ?: continue
                        val media = entry.optJSONObject("media") ?: entry
                        InstagramWebParser.parsePost(media, fallbackOwner)?.let { p ->
                            posts.add(if (p.productType.isBlank()) p.copy(productType = "clips") else p)
                        }
                    }
                }
                val pagingInfo = res.data.optJSONObject("paging_info")
                val nextMaxId = pagingInfo?.takeIf { !it.isNull("max_id") }
                    ?.optString("max_id")
                    ?.takeIf { it.isNotBlank() && it != "null" }
                    ?: res.data.takeIf { !it.isNull("next_max_id") }
                        ?.optString("next_max_id")
                        ?.takeIf { it.isNotBlank() && it != "null" }
                val moreAvailable = pagingInfo?.optBoolean("more_available", nextMaxId != null)
                    ?: res.data.optBoolean("more_available", nextMaxId != null)
                return InstagramApiResult.Success(
                    InstagramPagedResult(
                        items = posts.distinctBy { it.id },
                        nextMaxId = nextMaxId,
                        moreAvailable = moreAvailable && nextMaxId != null
                    )
                )
            }
            is InstagramApiResult.AuthRequired -> return res
            is InstagramApiResult.ChallengeRequired -> return res
            is InstagramApiResult.RateLimited -> return res
            is InstagramApiResult.Error -> Unit
        }
        // Fallback: WebView bridge navigates to /<username>/reels/ and captures live clips JSON
        val appCtx = InstagramSessionStore.getAppContext()
        if (appCtx != null && cleanRefererUser.isNotBlank() && maxId.isNullOrBlank()) {
            val brReels = InstagramWebBridge.fetchProfileReels(appCtx, activeSession, cleanRefererUser, fallbackOwner)
            if (brReels != null && brReels.items.isNotEmpty()) {
                return InstagramApiResult.Success(brReels)
            }
        }
        return when (res) {
            is InstagramApiResult.Error -> res
            else -> InstagramApiResult.Error("Could not load reels.")
        }
    }

    private fun shortcodeToMediaId(shortcode: String): String? {
        val clean = shortcode.trim()
        if (clean.length < 5) return null
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        var id = java.math.BigInteger.ZERO
        val base = java.math.BigInteger.valueOf(64)
        for (ch in clean) {
            val idx = alphabet.indexOf(ch)
            if (idx < 0) return null
            id = id.multiply(base).add(java.math.BigInteger.valueOf(idx.toLong()))
        }
        return if (id > java.math.BigInteger.ZERO) id.toString() else null
    }

    private fun isSaveResponseSuccess(json: JSONObject): Boolean {
        val status = json.optString("status").trim().lowercase(Locale.US)
        if (status == "ok") return true
        if (status == "fail" || json.optBoolean("spam", false) || json.optBoolean("require_login", false)) return false
        val errorsArr = json.optJSONArray("errors")
        if (errorsArr != null && errorsArr.length() > 0 && json.optJSONObject("data") == null) return false
        val msg = json.optString("message").lowercase(Locale.US)
        if (msg.contains("error") || msg.contains("fail") || msg.contains("unable") || msg.contains("not found")) {
            return false
        }
        if (json.has("saved") || json.has("has_viewer_saved") || json.has("viewer_has_saved")) {
            return true
        }
        val dataObj = json.optJSONObject("data")
        if (dataObj != null) {
            val keys = dataObj.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next()
                val k = rawKey.lowercase(Locale.US)
                if (k.contains("save_media") || k.contains("unsave_media") ||
                    k.contains("xdt_save") || k.contains("xdt_unsave") ||
                    k.contains("web__save") || k.contains("bookmark")
                ) {
                    if (!dataObj.isNull(rawKey)) return true
                }
            }
        }
        return false
    }

    private fun compactSaveErrorTag(res: InstagramApiResult<JSONObject>?): String {
        if (res == null) return "no_bridge"
        return when (res) {
            is InstagramApiResult.AuthRequired -> "401/403"
            is InstagramApiResult.ChallengeRequired -> "challenge"
            is InstagramApiResult.RateLimited -> "429"
            is InstagramApiResult.Error -> {
                val m = res.message.trim()
                val httpMatch = Regex("""HTTP\s+(\d{3})""", RegexOption.IGNORE_CASE).find(m)
                when {
                    m.contains("Content not found", ignoreCase = true) -> "404"
                    httpMatch != null -> httpMatch.groupValues[1]
                    m.contains("timeout", ignoreCase = true) -> "timeout"
                    else -> m.take(28)
                }
            }
            is InstagramApiResult.Success -> {
                val msg = res.data.optString("message").ifBlank { res.data.optString("status") }
                if (msg.isNotBlank()) "200:${msg.take(22)}" else "200:unexpected"
            }
        }
    }

    suspend fun toggleSavePost(
        session: InstagramSession,
        mediaId: String,
        shouldSave: Boolean,
        shortcode: String = "",
        ownerId: String = ""
    ): InstagramApiResult<Boolean> {
        if (!session.isLoggedIn) return InstagramApiResult.AuthRequired()
        val rawNumeric = mediaId.substringBefore('_').trim()
        val numericId = when {
            rawNumeric.isNotBlank() && rawNumeric.all { it.isDigit() } -> rawNumeric
            shortcode.isNotBlank() -> shortcodeToMediaId(shortcode).orEmpty()
            else -> ""
        }
        if (numericId.isBlank()) return InstagramApiResult.Error("Invalid post ID.")
        val resolvedOwnerId = ownerId.trim().takeIf { it.isNotBlank() && it.all(Char::isDigit) }
            ?: mediaId.substringAfter('_', "").trim().takeIf { it.isNotBlank() && it.all(Char::isDigit) }
            .orEmpty()

        val startedAtMs = System.currentTimeMillis()
        val activeSession = ensureWebSessionReady(session)
        val appCtx = InstagramSessionStore.getAppContext()
        val action = if (shouldSave) "save" else "unsave"
        val cleanCode = shortcode.trim()
        val referer = if (cleanCode.isNotBlank()) "$BASE_URL/p/$cleanCode/" else "$BASE_URL/"
        val formBodyStr = "module_name=feed_timeline"
        val formRequestBody = formBodyStr.toRequestBody("application/x-www-form-urlencoded".toMediaType())
        val savedMode = if (appCtx != null) {
            InstagramWebBridge.getPreferredSaveMode(appCtx, activeSession.dsUserId)
        } else ""

        val diagnostics = mutableListOf<String>()
        var authIssueFromBridge: InstagramApiResult.AuthRequired? = null
        var challengeIssue: InstagramApiResult.ChallengeRequired? = null

        fun logTiming(route: String, ok: Boolean) {
            runCatching {
                android.util.Log.d(
                    "InstagramSaveTiming",
                    "action=$action route=$route ok=$ok elapsedMs=${System.currentTimeMillis() - startedAtMs}"
                )
            }
        }

        // 1) Fastest path: replay learned live request template (OkHttp first to bypass bridgeMutex/WebView)
        if (appCtx != null) {
            val tpl = InstagramWebBridge.getCachedSaveTemplate(appCtx, activeSession.dsUserId, shouldSave)
            if (tpl != null) {
                val replay = InstagramWebBridge.buildSaveReplayRequest(tpl, numericId, resolvedOwnerId, activeSession)
                val replayMediaType = replay.extraHeaders["content-type"]
                    ?.takeIf { it.isNotBlank() }
                    ?: "application/x-www-form-urlencoded"
                val replayBody = replay.formBody.orEmpty().toRequestBody(replayMediaType.toMediaType())
                var tryBridgeForTemplate = true

                if (!isOkhttpSaveBlocked(activeSession.dsUserId)) {
                    val okRes = executeJsonPost(
                        url = replay.url,
                        session = activeSession,
                        referer = referer,
                        body = replayBody,
                        extraHeaders = replay.extraHeaders,
                        highPriority = true
                    )
                    when (okRes) {
                        is InstagramApiResult.Success -> {
                            if (isSaveResponseSuccess(okRes.data)) {
                                preferredSaveRouteUserId = activeSession.dsUserId
                                preferredSaveRouteKey = "LEARNED_OKHTTP"
                                InstagramWebBridge.rememberPreferredSaveMode(appCtx, activeSession.dsUserId, "LEARNED_OKHTTP")
                                logTiming("LEARNED_OKHTTP_${tpl.kind}", true)
                                return InstagramApiResult.Success(shouldSave)
                            }
                            diagnostics.add("TPL_OK:${compactSaveErrorTag(okRes)}")
                        }
                        is InstagramApiResult.RateLimited -> {
                            triggerRateLimitBackoff()
                            logTiming("LEARNED_OKHTTP_429", false)
                            return okRes
                        }
                        is InstagramApiResult.ChallengeRequired -> {
                            challengeIssue = okRes
                            tryBridgeForTemplate = false
                        }
                        is InstagramApiResult.AuthRequired -> {
                            markOkhttpSaveBlocked(activeSession.dsUserId)
                            diagnostics.add("TPL_OK:401/403")
                        }
                        is InstagramApiResult.Error -> {
                            val tag = compactSaveErrorTag(okRes)
                            diagnostics.add("TPL_OK:$tag")
                        }
                    }
                }

                if (tryBridgeForTemplate) {
                    val res = bridgePostJson(
                        url = replay.url,
                        session = activeSession,
                        formBody = replay.formBody,
                        extraHeaders = replay.extraHeaders,
                        referer = referer,
                        fastOriginOnly = true
                    )
                    when (res) {
                        is InstagramApiResult.Success -> {
                            if (isSaveResponseSuccess(res.data)) {
                                preferredSaveRouteUserId = activeSession.dsUserId
                                preferredSaveRouteKey = "LEARNED_${tpl.kind}"
                                InstagramWebBridge.rememberPreferredSaveMode(appCtx, activeSession.dsUserId, "LEARNED_BRIDGE")
                                logTiming("LEARNED_BRIDGE_${tpl.kind}", true)
                                return InstagramApiResult.Success(shouldSave)
                            }
                            diagnostics.add("TPL:${compactSaveErrorTag(res)}")
                            InstagramWebBridge.invalidateSaveTemplate(appCtx, activeSession.dsUserId, shouldSave)
                        }
                        is InstagramApiResult.RateLimited -> {
                            triggerRateLimitBackoff()
                            logTiming("LEARNED_BRIDGE_429", false)
                            return res
                        }
                        is InstagramApiResult.ChallengeRequired -> return res
                        is InstagramApiResult.AuthRequired -> {
                            authIssueFromBridge = res
                            diagnostics.add("TPL:401/403")
                        }
                        is InstagramApiResult.Error -> {
                            val tag = compactSaveErrorTag(res)
                            diagnostics.add("TPL:$tag")
                            if (tag != "timeout") {
                                InstagramWebBridge.invalidateSaveTemplate(appCtx, activeSession.dsUserId, shouldSave)
                            }
                        }
                        null -> diagnostics.add("TPL:no_bridge")
                    }
                }
            }
        }

        // 2) Direct REST /api/v1/web/save/{pk}/{action}/ (skip if account is known to require DOM_LEARN)
        val webSaveUrl = "$BASE_URL/api/v1/web/save/$numericId/$action/"
        var skipRest = savedMode == "DOM_LEARN" && cleanCode.isNotBlank()
        var emptyRestTag = ""
        if (!skipRest) {
            var triedOkhttpEmpty = false
            if (!isOkhttpSaveBlocked(activeSession.dsUserId)) {
                triedOkhttpEmpty = true
                val okRes = executeJsonPost(
                    url = webSaveUrl,
                    session = activeSession,
                    referer = referer,
                    body = emptyFormBody,
                    highPriority = true
                )
                emptyRestTag = compactSaveErrorTag(okRes)
                when (okRes) {
                    is InstagramApiResult.Success -> {
                        if (isSaveResponseSuccess(okRes.data)) {
                            preferredSaveRouteUserId = activeSession.dsUserId
                            preferredSaveRouteKey = "WEB_EMPTY_OKHTTP"
                            if (appCtx != null) {
                                InstagramWebBridge.rememberPreferredSaveMode(appCtx, activeSession.dsUserId, "WEB_EMPTY_OKHTTP")
                            }
                            logTiming("WEB_EMPTY_OKHTTP", true)
                            return InstagramApiResult.Success(shouldSave)
                        }
                        diagnostics.add("WEB_EMPTY_OK:$emptyRestTag")
                    }
                    is InstagramApiResult.RateLimited -> {
                        triggerRateLimitBackoff()
                        logTiming("WEB_EMPTY_OKHTTP_429", false)
                        return okRes
                    }
                    is InstagramApiResult.ChallengeRequired -> {
                        challengeIssue = okRes
                        skipRest = true
                    }
                    is InstagramApiResult.AuthRequired -> {
                        markOkhttpSaveBlocked(activeSession.dsUserId)
                        diagnostics.add("WEB_EMPTY_OK:401/403")
                    }
                    is InstagramApiResult.Error -> {
                        diagnostics.add("WEB_EMPTY_OK:$emptyRestTag")
                    }
                }
            }

            if (!skipRest && (!triedOkhttpEmpty || emptyRestTag != "404")) {
                val emptyBridgeRes = bridgePostJson(
                    url = webSaveUrl,
                    session = activeSession,
                    formBody = "",
                    referer = referer,
                    fastOriginOnly = true
                )
                val bridgeTag = compactSaveErrorTag(emptyBridgeRes)
                if (bridgeTag.isNotBlank()) emptyRestTag = bridgeTag
                when (emptyBridgeRes) {
                    is InstagramApiResult.Success -> {
                        if (isSaveResponseSuccess(emptyBridgeRes.data)) {
                            preferredSaveRouteUserId = activeSession.dsUserId
                            preferredSaveRouteKey = "WEB_EMPTY_BRIDGE"
                            if (appCtx != null) {
                                InstagramWebBridge.rememberPreferredSaveMode(appCtx, activeSession.dsUserId, "WEB_EMPTY_BRIDGE")
                            }
                            logTiming("WEB_EMPTY_BRIDGE", true)
                            return InstagramApiResult.Success(shouldSave)
                        }
                        diagnostics.add("WEB_EMPTY:$bridgeTag")
                    }
                    is InstagramApiResult.RateLimited -> {
                        triggerRateLimitBackoff()
                        logTiming("WEB_EMPTY_BRIDGE_429", false)
                        return emptyBridgeRes
                    }
                    is InstagramApiResult.ChallengeRequired -> return emptyBridgeRes
                    is InstagramApiResult.AuthRequired -> {
                        authIssueFromBridge = emptyBridgeRes
                        diagnostics.add("WEB_EMPTY:401/403")
                    }
                    is InstagramApiResult.Error -> diagnostics.add("WEB_EMPTY:$bridgeTag")
                    null -> Unit
                }
            }

            // 3) Retry with module_name form body only when empty-body did not return a hard 404
            if (!skipRest && emptyRestTag != "404") {
                val formRes = bridgePostJson(
                    url = webSaveUrl,
                    session = activeSession,
                    formBody = formBodyStr,
                    referer = referer,
                    fastOriginOnly = true
                )
                when (formRes) {
                    is InstagramApiResult.Success -> {
                        if (isSaveResponseSuccess(formRes.data)) {
                            preferredSaveRouteUserId = activeSession.dsUserId
                            preferredSaveRouteKey = "WEB_FORM_BRIDGE"
                            if (appCtx != null) {
                                InstagramWebBridge.rememberPreferredSaveMode(appCtx, activeSession.dsUserId, "WEB_FORM_BRIDGE")
                            }
                            logTiming("WEB_FORM_BRIDGE", true)
                            return InstagramApiResult.Success(shouldSave)
                        }
                        diagnostics.add("WEB_FORM:${compactSaveErrorTag(formRes)}")
                    }
                    is InstagramApiResult.RateLimited -> {
                        triggerRateLimitBackoff()
                        logTiming("WEB_FORM_BRIDGE_429", false)
                        return formRes
                    }
                    is InstagramApiResult.ChallengeRequired -> return formRes
                    is InstagramApiResult.AuthRequired -> {
                        authIssueFromBridge = formRes
                        diagnostics.add("WEB_FORM:401/403")
                    }
                    is InstagramApiResult.Error -> diagnostics.add("WEB_FORM:${compactSaveErrorTag(formRes)}")
                    null -> {
                        val okFormRes = executeJsonPost(
                            url = webSaveUrl,
                            session = activeSession,
                            referer = referer,
                            body = formRequestBody,
                            highPriority = true
                        )
                        when (okFormRes) {
                            is InstagramApiResult.Success -> {
                                if (isSaveResponseSuccess(okFormRes.data)) {
                                    preferredSaveRouteUserId = activeSession.dsUserId
                                    preferredSaveRouteKey = "WEB_FORM_OKHTTP"
                                    logTiming("WEB_FORM_OKHTTP", true)
                                    return InstagramApiResult.Success(shouldSave)
                                }
                                diagnostics.add("WEB_FORM_OK:${compactSaveErrorTag(okFormRes)}")
                            }
                            is InstagramApiResult.RateLimited -> {
                                triggerRateLimitBackoff()
                                return okFormRes
                            }
                            is InstagramApiResult.ChallengeRequired -> challengeIssue = okFormRes
                            is InstagramApiResult.AuthRequired -> diagnostics.add("WEB_FORM_OK:401/403")
                            is InstagramApiResult.Error -> diagnostics.add("WEB_FORM_OK:${compactSaveErrorTag(okFormRes)}")
                        }
                    }
                }
            }
        }

        // 4) Self-healing fallback: open post in hidden WebView, click real Save button, and cache its live request template
        if (appCtx != null && cleanCode.isNotBlank()) {
            val domRes = InstagramWebBridge.learnAndToggleSaveViaDom(
                context = appCtx,
                session = activeSession,
                numericId = numericId,
                ownerId = resolvedOwnerId,
                shortcode = cleanCode,
                shouldSave = shouldSave
            )
            if (domRes.succeeded) {
                preferredSaveRouteUserId = activeSession.dsUserId
                preferredSaveRouteKey = "DOM_LEARN"
                val hasLearnedTpl = InstagramWebBridge.getCachedSaveTemplate(appCtx, activeSession.dsUserId, shouldSave) != null
                InstagramWebBridge.rememberPreferredSaveMode(
                    appCtx,
                    activeSession.dsUserId,
                    if (hasLearnedTpl) "LEARNED" else "DOM_LEARN"
                )
                logTiming("DOM_LEARN${if (hasLearnedTpl) "+TPL" else ""}", true)
                return InstagramApiResult.Success(shouldSave)
            }
            if (domRes.rateLimited) {
                triggerRateLimitBackoff()
                logTiming("DOM_LEARN_429", false)
                return InstagramApiResult.RateLimited()
            }
            if (domRes.challengeUrl.isNotBlank()) {
                return InstagramApiResult.ChallengeRequired(challengeUrl = domRes.challengeUrl)
            }
            if (domRes.authRequired) {
                return InstagramApiResult.AuthRequired()
            }
            diagnostics.add(domRes.diagnostic.ifBlank { "DOM:failed" })
        }

        logTiming("FAILED", false)
        if (challengeIssue != null) return challengeIssue
        if (authIssueFromBridge != null && diagnostics.none { it.startsWith("DOM:") }) {
            return authIssueFromBridge
        }
        val summary = diagnostics.joinToString(", ").ifBlank { "unknown" }
        return InstagramApiResult.Error("Save failed ($summary)")
    }

    enum class ProfileInputValidation { VALID, EMPTY, MEDIA_URL, INVALID_CHARS }

    fun validateProfileInput(input: String): Pair<String, ProfileInputValidation> {
        val trimmed = input.trim()
        if (trimmed.isBlank()) return "" to ProfileInputValidation.EMPTY
        if (trimmed.contains("instagram.com", ignoreCase = true) || trimmed.contains("instagr.am", ignoreCase = true)) {
            val afterDomain = trimmed
                .substringAfter("instagram.com/", "")
                .ifBlank { trimmed.substringAfter("instagr.am/", "") }
            val segment = afterDomain.substringBefore('?').substringBefore('#').trim('/').substringBefore('/')
            if (segment.lowercase(Locale.US) in setOf("p", "reel", "reels", "stories", "explore", "accounts", "tv", "direct")) {
                return "" to ProfileInputValidation.MEDIA_URL
            }
            val cleaned = segment.removePrefix("@").trim()
            if (cleaned.isBlank()) return "" to ProfileInputValidation.EMPTY
            return if (USERNAME_REGEX.matches(cleaned)) {
                cleaned to ProfileInputValidation.VALID
            } else {
                "" to ProfileInputValidation.INVALID_CHARS
            }
        }
        val candidate = trimmed
            .removePrefix("@")
            .substringBefore(' ')
            .substringBefore('?')
            .substringBefore('#')
            .substringBefore('/')
            .trim()
        if (candidate.isBlank()) return "" to ProfileInputValidation.EMPTY
        return if (USERNAME_REGEX.matches(candidate)) {
            candidate to ProfileInputValidation.VALID
        } else {
            "" to ProfileInputValidation.INVALID_CHARS
        }
    }

    private val USERNAME_REGEX = Regex("^[A-Za-z0-9._]{1,30}$")

    fun extractUsernameFromUrlOrHandle(input: String): String {
        val (username, status) = validateProfileInput(input)
        return if (status == ProfileInputValidation.VALID) username else ""
    }

    private fun getFreshBootstrap(dsUserId: String): InstagramHomeBootstrapData? {
        val cached = cachedBootstrap ?: return null
        if (cachedBootstrapUserId != dsUserId) {
            cachedBootstrapUserId = ""
            cachedBootstrap = null
            return null
        }
        if (System.currentTimeMillis() - cached.fetchedAtMs > BOOTSTRAP_CACHE_TTL_MS) return null
        return cached
    }

    private suspend fun ensureWebSessionReady(session: InstagramSession): InstagramSession {
        if (session.csrfToken.isNotBlank()) {
            return session
        }

        val latest = InstagramSessionStore.session.value
            .takeIf { it.isLoggedIn && it.sessionId == session.sessionId } ?: session
        if (latest.csrfToken.isNotBlank()) {
            return latest
        }

        return when (val boot = fetchHomePageBootstrap(latest, forceRefresh = false)) {
            is BootstrapFetchResult.Ready -> boot.session
            else -> {
                val afterBoot = InstagramSessionStore.session.value
                    .takeIf { it.isLoggedIn && it.sessionId == session.sessionId } ?: latest
                afterBoot
            }
        }
    }

    private suspend fun fetchHomePageBootstrap(
        session: InstagramSession,
        forceRefresh: Boolean
    ): BootstrapFetchResult {
        if (!forceRefresh) {
            val cached = getFreshBootstrap(session.dsUserId)
            if (cached != null) {
                return BootstrapFetchResult.Ready(cached, session)
            }
        }

        return withContext(Dispatchers.IO) {
            bootstrapMutex.withLock {
                if (!forceRefresh) {
                    val cached = getFreshBootstrap(session.dsUserId)
                    if (cached != null) {
                        return@withLock BootstrapFetchResult.Ready(cached, session)
                    }
                }
                throttleIfNeeded()
                runCatching {
                    val req = buildDocumentRequest("$BASE_URL/", session).get().build()
                    apiHttpClient.newCall(req).execute().use { response ->
                        val finalUrl = response.request.url.toString()
                        val setCookies = response.headers("Set-Cookie")
                        val claimHeader = response.header("x-ig-set-www-claim")
                        val html = response.body?.string().orEmpty()

                        if (finalUrl.contains("/accounts/login", ignoreCase = true)) {
                            return@use BootstrapFetchResult.AuthRequired("Session expired. Please sign in again.")
                        }
                        if (finalUrl.contains("/challenge", ignoreCase = true) ||
                            finalUrl.contains("/checkpoint", ignoreCase = true)
                        ) {
                            return@use BootstrapFetchResult.ChallengeRequired(finalUrl)
                        }
                        if (response.code == 401 || response.code == 403) {
                            return@use BootstrapFetchResult.AuthRequired("Session expired. Please sign in again.")
                        }
                        if (response.code == 429) {
                            triggerRateLimitBackoff()
                            return@use BootstrapFetchResult.RateLimited("Instagram rate limit reached. Please wait a moment before retrying.")
                        }
                        if (response.code !in 200..299) {
                            return@use BootstrapFetchResult.Error("Instagram web request failed (HTTP ${response.code}).")
                        }

                        val parsed = InstagramWebParser.parseHtmlBootstrap(html)
                        cachedBootstrapUserId = session.dsUserId
                        cachedBootstrap = parsed
                        mergeCachedDocIds(
                            session.dsUserId,
                            InstagramDiscoveredDocIds(
                                feedTimeline = parsed.feedTimelineDocId,
                                feedPagination = parsed.feedPaginationDocId,
                                storiesTray = parsed.storiesTrayDocId,
                                storiesMedia = parsed.storiesMediaDocId,
                                profilePage = parsed.profilePageDocId,
                                profilePosts = parsed.profilePostsDocId
                            )
                        )

                        InstagramSessionStore.mergeResponseMetadata(
                            setCookieHeaders = setCookies,
                            wwwClaimHeader = claimHeader ?: parsed.wwwClaim,
                            ajaxRolloutHash = parsed.ajaxRolloutHash,
                            fbDtsg = parsed.fbDtsg,
                            lsdToken = parsed.lsdToken,
                            expectedSessionId = session.sessionId,
                            expectedDsUserId = session.dsUserId
                        )
                        val updatedSession = InstagramSessionStore.session.value
                            .takeIf { it.isLoggedIn && it.sessionId == session.sessionId }
                            ?: InstagramSessionStore.applyMetadataToSession(
                                base = session,
                                setCookieHeaders = setCookies,
                                wwwClaimHeader = claimHeader ?: parsed.wwwClaim,
                                ajaxRolloutHash = parsed.ajaxRolloutHash,
                                fbDtsg = parsed.fbDtsg,
                                lsdToken = parsed.lsdToken
                            )

                        BootstrapFetchResult.Ready(parsed, updatedSession)
                    }
                }.getOrElse { e ->
                    BootstrapFetchResult.Error(e.message ?: "Network error while contacting Instagram.")
                }
            }
        }
    }

    private suspend fun fetchHtmlWithSession(
        url: String,
        session: InstagramSession
    ): InstagramApiResult<String> = withContext(Dispatchers.IO) {
        apiSemaphore.withPermit {
            throttleIfNeeded()
            runCatching {
                val req = buildDocumentRequest(url, session).get().build()
                apiHttpClient.newCall(req).execute().use { response ->
                    val finalUrl = response.request.url.toString()
                    InstagramSessionStore.mergeResponseMetadata(
                        setCookieHeaders = response.headers("Set-Cookie"),
                        wwwClaimHeader = response.header("x-ig-set-www-claim"),
                        expectedSessionId = session.sessionId,
                        expectedDsUserId = session.dsUserId
                    )
                    if (finalUrl.contains("/accounts/login", ignoreCase = true)) {
                        return@use InstagramApiResult.AuthRequired()
                    }
                    if (finalUrl.contains("/challenge", ignoreCase = true) ||
                        finalUrl.contains("/checkpoint", ignoreCase = true)
                    ) {
                        return@use InstagramApiResult.ChallengeRequired(challengeUrl = finalUrl)
                    }
                    if (response.code == 401 || response.code == 403) {
                        return@use InstagramApiResult.AuthRequired()
                    }
                    if (response.code == 429) {
                        triggerRateLimitBackoff()
                        return@use InstagramApiResult.RateLimited()
                    }
                    if (response.code !in 200..299) {
                        return@use InstagramApiResult.Error("HTTP ${response.code}")
                    }
                    InstagramApiResult.Success(response.body?.string().orEmpty())
                }
            }.getOrElse { e ->
                InstagramApiResult.Error(e.message ?: "Network error.")
            }
        }
    }

    private suspend fun executeRawFormPost(
        endpoint: String,
        session: InstagramSession,
        formStr: String,
        referer: String = "$BASE_URL/",
        friendlyName: String = ""
    ): InstagramApiResult<JSONObject> = withContext(Dispatchers.IO) {
        val body = formStr.toRequestBody("application/x-www-form-urlencoded".toMediaType())
        apiSemaphore.withPermit {
            throttleIfNeeded()
            runCatching {
                val request = buildAuthenticatedRequest(
                    url = endpoint,
                    session = session,
                    referer = referer,
                    isPost = true,
                    friendlyName = friendlyName
                ).post(body).build()
                apiHttpClient.newCall(request).execute().use { response ->
                    InstagramSessionStore.mergeResponseMetadata(
                        setCookieHeaders = response.headers("Set-Cookie"),
                        wwwClaimHeader = response.header("x-ig-set-www-claim"),
                        expectedSessionId = session.sessionId,
                        expectedDsUserId = session.dsUserId
                    )
                    val parsed = parseHttpResponse(
                        response.code,
                        response.body?.string().orEmpty(),
                        response.request.url.toString()
                    )
                    if (parsed is InstagramApiResult.RateLimited) triggerRateLimitBackoff()
                    if (parsed is InstagramApiResult.Success) {
                        val hasData = parsed.data.optJSONObject("data") != null
                        val errorsArr = parsed.data.optJSONArray("errors")
                        if (!hasData && errorsArr != null && errorsArr.length() > 0 && !parsed.data.has("feed_items")) {
                            val errMsg = errorsArr.optJSONObject(0)?.optString("message").orEmpty()
                                .ifBlank { "Instagram GraphQL query failed." }
                            return@use InstagramApiResult.Error(errMsg)
                        }
                    }
                    parsed
                }
            }.getOrElse { e ->
                InstagramApiResult.Error(e.message ?: "Network error while contacting Instagram.")
            }
        }
    }

    private suspend fun executeGraphQlPost(
        session: InstagramSession,
        docId: String,
        friendlyName: String,
        variablesJson: String,
        referer: String = "$BASE_URL/"
    ): InstagramApiResult<JSONObject> = withContext(Dispatchers.IO) {
        val formStr = buildString {
            append("__a=1&__req=1")
            append("&__user=").append(URLEncoder.encode(session.dsUserId.ifBlank { "0" }, "UTF-8"))
            if (session.dsUserId.isNotBlank()) {
                append("&av=").append(URLEncoder.encode(session.dsUserId, "UTF-8"))
            }
            if (session.fbDtsg.isNotBlank()) {
                append("&fb_dtsg=").append(URLEncoder.encode(session.fbDtsg, "UTF-8"))
            }
            if (session.lsdToken.isNotBlank()) {
                append("&lsd=").append(URLEncoder.encode(session.lsdToken, "UTF-8"))
            }
            append("&fb_api_caller_class=RelayModern")
            append("&fb_api_req_friendly_name=").append(URLEncoder.encode(friendlyName, "UTF-8"))
            append("&variables=").append(URLEncoder.encode(variablesJson, "UTF-8"))
            append("&server_timestamps=true")
            append("&doc_id=").append(URLEncoder.encode(docId, "UTF-8"))
        }
        val body = formStr.toRequestBody("application/x-www-form-urlencoded".toMediaType())

        suspend fun postTo(endpoint: String): InstagramApiResult<JSONObject> = apiSemaphore.withPermit {
            throttleIfNeeded()
            runCatching {
                val request = buildAuthenticatedRequest(
                    url = endpoint,
                    session = session,
                    referer = referer,
                    isPost = true,
                    friendlyName = friendlyName
                ).post(body).build()
                apiHttpClient.newCall(request).execute().use { response ->
                    InstagramSessionStore.mergeResponseMetadata(
                        setCookieHeaders = response.headers("Set-Cookie"),
                        wwwClaimHeader = response.header("x-ig-set-www-claim"),
                        expectedSessionId = session.sessionId,
                        expectedDsUserId = session.dsUserId
                    )
                    val parsed = parseHttpResponse(
                        response.code,
                        response.body?.string().orEmpty(),
                        response.request.url.toString()
                    )
                    if (parsed is InstagramApiResult.RateLimited) triggerRateLimitBackoff()
                    if (parsed is InstagramApiResult.Success) {
                        val hasData = parsed.data.optJSONObject("data") != null
                        val errorsArr = parsed.data.optJSONArray("errors")
                        if (!hasData && errorsArr != null && errorsArr.length() > 0) {
                            val errMsg = errorsArr.optJSONObject(0)?.optString("message").orEmpty()
                                .ifBlank { "Instagram GraphQL query failed." }
                            return@use InstagramApiResult.Error(errMsg)
                        }
                    }
                    parsed
                }
            }.getOrElse { e ->
                InstagramApiResult.Error(e.message ?: "Network error while contacting Instagram.")
            }
        }

        val primary = postTo("$BASE_URL/graphql/query")
        if (primary is InstagramApiResult.Success ||
            primary is InstagramApiResult.AuthRequired ||
            primary is InstagramApiResult.ChallengeRequired ||
            primary is InstagramApiResult.RateLimited
        ) {
            return@withContext primary
        }
        // Only retry alternate endpoint for transport/404-like errors, not explicit GraphQL schema/query errors
        if (primary is InstagramApiResult.Error &&
            (primary.message.contains("doc_id", ignoreCase = true) ||
                primary.message.contains("persisted query", ignoreCase = true) ||
                primary.message.contains("variable", ignoreCase = true))
        ) {
            return@withContext primary
        }
        val secondary = postTo("$BASE_URL/api/graphql")
        if (secondary is InstagramApiResult.Error) primary else secondary
    }

    private suspend fun executeJsonGet(
        url: String,
        session: InstagramSession,
        referer: String = "$BASE_URL/",
        highPriority: Boolean = false
    ): InstagramApiResult<JSONObject> = withContext(Dispatchers.IO) {
        val sem = if (highPriority) highPrioritySemaphore else apiSemaphore
        sem.withPermit {
            if (highPriority) throttleHighPriorityIfNeeded() else throttleIfNeeded()
            runCatching {
                val request = buildAuthenticatedRequest(url, session, referer, isPost = false).get().build()
                apiHttpClient.newCall(request).execute().use { response ->
                    InstagramSessionStore.mergeResponseMetadata(
                        setCookieHeaders = response.headers("Set-Cookie"),
                        wwwClaimHeader = response.header("x-ig-set-www-claim"),
                        expectedSessionId = session.sessionId,
                        expectedDsUserId = session.dsUserId
                    )
                    parseHttpResponse(response.code, response.body?.string().orEmpty(), response.request.url.toString())
                        .also { if (it is InstagramApiResult.RateLimited) triggerRateLimitBackoff() }
                }
            }.getOrElse { e ->
                InstagramApiResult.Error(e.message ?: "Network error while contacting Instagram.")
            }
        }
    }

    private suspend fun executeJsonPost(
        url: String,
        session: InstagramSession,
        referer: String = "$BASE_URL/",
        body: okhttp3.RequestBody = emptyFormBody,
        extraHeaders: Map<String, String> = emptyMap(),
        highPriority: Boolean = false
    ): InstagramApiResult<JSONObject> = withContext(Dispatchers.IO) {
        val sem = if (highPriority) highPrioritySemaphore else apiSemaphore
        sem.withPermit {
            if (highPriority) throttleHighPriorityIfNeeded() else throttleIfNeeded()
            runCatching {
                val request = buildAuthenticatedRequest(url, session, referer, isPost = true)
                    .apply {
                        extraHeaders.forEach { (k, v) ->
                            if (v.isNotBlank() && !k.equals("cookie", ignoreCase = true) &&
                                !k.equals("content-length", ignoreCase = true) &&
                                !k.equals("host", ignoreCase = true)
                            ) {
                                header(k, v)
                            }
                        }
                    }
                    .post(body)
                    .build()
                apiHttpClient.newCall(request).execute().use { response ->
                    InstagramSessionStore.mergeResponseMetadata(
                        setCookieHeaders = response.headers("Set-Cookie"),
                        wwwClaimHeader = response.header("x-ig-set-www-claim"),
                        expectedSessionId = session.sessionId,
                        expectedDsUserId = session.dsUserId
                    )
                    parseHttpResponse(response.code, response.body?.string().orEmpty(), response.request.url.toString())
                        .also { if (it is InstagramApiResult.RateLimited) triggerRateLimitBackoff() }
                }
            }.getOrElse { e ->
                InstagramApiResult.Error(e.message ?: "Network error while contacting Instagram.")
            }
        }
    }

    private fun triggerRateLimitBackoff() {
        rateLimitBackoffUntilMs = maxOf(rateLimitBackoffUntilMs, System.currentTimeMillis() + RATE_LIMIT_BACKOFF_MS)
    }

    private suspend fun throttleIfNeeded() {
        val waitMs = synchronized(throttleLock) {
            val now = System.currentTimeMillis()
            val minNextFromInterval = lastRequestAtMs.get() + MIN_REQUEST_INTERVAL_MS
            val target = maxOf(now, minNextFromInterval, rateLimitBackoffUntilMs)
            lastRequestAtMs.set(target)
            (target - now).coerceAtLeast(0L)
        }
        if (waitMs > 0L) delay(waitMs)
    }

    private suspend fun throttleHighPriorityIfNeeded() {
        val waitMs = synchronized(throttleLock) {
            val now = System.currentTimeMillis()
            val minNextFromInterval = lastHighPriorityAtMs.get() + MIN_HIGH_PRIORITY_INTERVAL_MS
            val target = maxOf(now, minNextFromInterval, rateLimitBackoffUntilMs)
            lastHighPriorityAtMs.set(target)
            (target - now).coerceAtLeast(0L)
        }
        if (waitMs > 0L) delay(waitMs)
    }

    private fun buildAcceptLanguage(): String {
        val locale = Locale.getDefault()
        val lang = locale.language.ifBlank { "en" }
        val tag = locale.toLanguageTag().ifBlank { "en-US" }
        return if (lang.equals("en", ignoreCase = true)) {
            "$tag,en;q=0.9"
        } else {
            "$tag,$lang;q=0.9,en-US;q=0.8,en;q=0.7"
        }
    }

    private fun resolveClientHints(effectiveUa: String): Triple<String, String, String> {
        val chromeMajor = Regex("""Chrome/(\d+)""").find(effectiveUa)?.groupValues?.getOrNull(1) ?: "131"
        val isAndroid = effectiveUa.contains("Android", ignoreCase = true)
        val platform = when {
            isAndroid -> "\"Android\""
            effectiveUa.contains("Mac OS X", ignoreCase = true) -> "\"macOS\""
            effectiveUa.contains("Linux", ignoreCase = true) -> "\"Linux\""
            else -> "\"Windows\""
        }
        val secChUa = "\"Chromium\";v=\"$chromeMajor\", \"Not;A=Brand\";v=\"24\", \"Google Chrome\";v=\"$chromeMajor\""
        val mobile = if (isAndroid) "?1" else "?0"
        return Triple(secChUa, mobile, platform)
    }

    private fun buildDocumentRequest(
        url: String,
        session: InstagramSession
    ): Request.Builder {
        val effectiveUa = session.userAgent.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT }
        val (secChUa, mobile, platform) = resolveClientHints(effectiveUa)
        val fetchSite = if (session.csrfToken.isNotBlank() && session.wwwClaim.isNotBlank()) "same-origin" else "none"
        return Request.Builder()
            .url(url)
            .header("User-Agent", effectiveUa)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,image/apng,*/*;q=0.8")
            .header("Accept-Language", buildAcceptLanguage())
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", fetchSite)
            .header("Sec-Fetch-User", "?1")
            .header("Upgrade-Insecure-Requests", "1")
            .header("Sec-Ch-Ua", secChUa)
            .header("Sec-Ch-Ua-Mobile", mobile)
            .header("Sec-Ch-Ua-Platform", platform)
            .header("Cookie", session.buildCookieHeader())
    }

    private fun buildAuthenticatedRequest(
        url: String,
        session: InstagramSession,
        referer: String,
        isPost: Boolean,
        friendlyName: String = ""
    ): Request.Builder {
        val effectiveUa = session.userAgent.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT }
        val (secChUa, mobile, platform) = resolveClientHints(effectiveUa)
        return Request.Builder()
            .url(url)
            .header("User-Agent", effectiveUa)
            .header("Accept", "*/*")
            .header("Accept-Language", buildAcceptLanguage())
            .header("X-IG-App-ID", IG_WEB_APP_ID)
            .header("X-ASBD-ID", IG_ASBD_ID)
            .header("X-IG-WWW-Claim", session.wwwClaim.ifBlank { "0" })
            .header("X-Instagram-AJAX", session.ajaxRolloutHash.ifBlank { "1" })
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", referer)
            .header("Sec-Fetch-Site", "same-origin")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Dest", "empty")
            .header("Sec-Ch-Ua", secChUa)
            .header("Sec-Ch-Ua-Mobile", mobile)
            .header("Sec-Ch-Ua-Platform", platform)
            .header("Cookie", session.buildCookieHeader())
            .apply {
                if (session.igDid.isNotBlank()) {
                    header("X-Web-Device-Id", session.igDid)
                }
                if (session.lsdToken.isNotBlank()) {
                    header("X-FB-LSD", session.lsdToken)
                }
                if (friendlyName.isNotBlank()) {
                    header("X-FB-Friendly-Name", friendlyName)
                }
                if (isPost) {
                    header("Origin", BASE_URL)
                }
                if (session.csrfToken.isNotBlank()) {
                    header("X-CSRFToken", session.csrfToken)
                }
            }
    }

    private fun parseHttpResponse(
        statusCode: Int,
        body: String,
        finalUrl: String
    ): InstagramApiResult<JSONObject> {
        if (finalUrl.contains("/accounts/login", ignoreCase = true)) {
            return InstagramApiResult.AuthRequired()
        }
        if (finalUrl.contains("/challenge", ignoreCase = true) || finalUrl.contains("/checkpoint", ignoreCase = true)) {
            return InstagramApiResult.ChallengeRequired(challengeUrl = finalUrl)
        }
        if (statusCode == 429) {
            return InstagramApiResult.RateLimited()
        }
        var normalized = body.trim()
        if (normalized.startsWith("for (;;);")) {
            normalized = normalized.removePrefix("for (;;);").trim()
        }
        if (normalized.isEmpty() || !normalized.startsWith("{")) {
            return when (statusCode) {
                401, 403 -> InstagramApiResult.AuthRequired()
                404 -> InstagramApiResult.Error("Content not found on Instagram.")
                else -> InstagramApiResult.Error("Unexpected response from Instagram (HTTP $statusCode).")
            }
        }
        val json = runCatching { JSONObject(normalized) }.getOrNull()
            ?: parseNdjsonResponse(normalized)
            ?: return InstagramApiResult.Error("Could not parse Instagram response.")
        val message = json.optString("message").lowercase(Locale.US)
        val errorsFirstMsg = json.optJSONArray("errors")
            ?.optJSONObject(0)
            ?.optString("message")
            ?.lowercase(Locale.US)
            .orEmpty()
        val combinedMessage = listOf(message, errorsFirstMsg).filter { it.isNotBlank() }.joinToString(" ")
        if (combinedMessage.contains("challenge_required") ||
            combinedMessage.contains("checkpoint_required") ||
            json.optBoolean("checkpoint", false)
        ) {
            val rawChallengeUrl = json.optString("checkpoint_url")
                .ifBlank { json.optJSONObject("challenge")?.optString("url").orEmpty() }
            val resolvedUrl = when {
                rawChallengeUrl.startsWith("http://") || rawChallengeUrl.startsWith("https://") -> rawChallengeUrl
                rawChallengeUrl.startsWith("/") -> "$BASE_URL$rawChallengeUrl"
                else -> ""
            }
            return InstagramApiResult.ChallengeRequired(challengeUrl = resolvedUrl)
        }
        if (combinedMessage.contains("login_required") ||
            combinedMessage.contains("not logged in") ||
            json.optBoolean("require_login", false)
        ) {
            return InstagramApiResult.AuthRequired()
        }
        if (combinedMessage.contains("please wait a few minutes") || combinedMessage.contains("rate limit")) {
            return InstagramApiResult.RateLimited()
        }
        if (statusCode == 401 || statusCode == 403) {
            return InstagramApiResult.AuthRequired(
                json.optString("message").ifBlank { "Session expired. Please sign in again." }
            )
        }
        if (statusCode !in 200..299) {
            return InstagramApiResult.Error(
                json.optString("message").ifBlank { "Instagram request failed (HTTP $statusCode)." }
            )
        }
        return InstagramApiResult.Success(json)
    }

    private fun parseNdjsonResponse(normalized: String): JSONObject? {
        val objects = mutableListOf<JSONObject>()
        normalized.lineSequence().forEach { line ->
            val t = line.trim().removePrefix("for (;;);").trim()
            if (t.startsWith("{")) {
                runCatching { JSONObject(t) }.getOrNull()?.let(objects::add)
            }
        }
        if (objects.isEmpty()) return null
        if (objects.size == 1) return objects[0]
        // Merge streamed Relay/GraphQL JSON chunks, preferring objects containing data/feed fields
        val merged = JSONObject()
        val mergedData = JSONObject()
        var hasData = false
        for (obj in objects) {
            val dataObj = obj.optJSONObject("data")
            if (dataObj != null) {
                hasData = true
                val keys = dataObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (!mergedData.has(k) || mergedData.isNull(k)) {
                        mergedData.put(k, dataObj.opt(k))
                    }
                }
            }
            val topKeys = obj.keys()
            while (topKeys.hasNext()) {
                val k = topKeys.next()
                if (k == "data") continue
                if (!merged.has(k) || merged.isNull(k)) {
                    merged.put(k, obj.opt(k))
                }
            }
        }
        if (hasData) {
            merged.put("data", mergedData)
        }
        return merged
    }
}
