package com.example.network

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/**
 * Warm headless Chromium WebView bridge for Instagram Web.
 *
 * Why this exists: Instagram's edge WAF frequently rejects direct OkHttp calls to
 * `/api/v1/users/web_profile_info/`, `/api/v1/feed/user/`, and `/api/v1/feed/timeline/`
 * with HTTP 404 or empty payloads, and rotates GraphQL `doc_id`s inside dynamic JS bundles.
 * Running inside the authenticated WebView (with real Chromium TLS/HTTP2, live cookies,
 * and an injected fetch/XHR spy) captures Instagram's own genuine responses, live `doc_id`s,
 * and executes Same-Origin `fetch()` or native scroll pagination reliably.
 */
internal object InstagramWebBridge {
    private const val BASE_URL = "https://www.instagram.com"
    private const val JS_BRIDGE_NAME = "__IgWebBridge"
    private const val IDLE_DESTROY_MS = 8L * 60L * 1000L
    private const val MAX_CAPTURED_PAYLOADS = 64
    private const val DESKTOP_FALLBACK_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val bridgeMutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bridgeParseScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fetchCounter = AtomicInteger(1)
    private val captureSeq = AtomicLong(0L)
    private val captureEpoch = AtomicLong(0L)
    private val captureSignals = MutableSharedFlow<Long>(extraBufferCapacity = 64)

    @Volatile
    private var webView: WebView? = null
    @Volatile
    private var currentLoadedUserId: String = ""
    @Volatile
    private var currentLoadedSessionId: String = ""
    @Volatile
    private var currentPageKind: String = "" // "home", "profile:<username>", "reels:<username>", "other"
    @Volatile
    private var currentPageFinishedAtMs: Long = 0L
    @Volatile
    private var idleRunnable: Runnable? = null

    private data class CapturedPayload(
        val url: String,
        val status: Int,
        val body: String,
        val requestBody: String,
        val friendlyName: String,
        val parsedJson: JSONObject? = null,
        val seq: Long = 0L,
        val timestampMs: Long = System.currentTimeMillis()
    )

    data class SameOriginFetchResult(
        val status: Int,
        val url: String,
        val body: String,
        val error: String = ""
    )

    data class HomeCaptureResult(
        val posts: List<InstagramPost> = emptyList(),
        val nextMaxId: String? = null,
        val moreAvailable: Boolean = false,
        val stories: List<InstagramStoryReel> = emptyList(),
        val currentUser: InstagramUser? = null,
        val authRequired: Boolean = false,
        val challengeUrl: String = "",
        val error: String? = null
    )

    data class ProfileCaptureResult(
        val user: InstagramUser? = null,
        val posts: List<InstagramPost> = emptyList(),
        val nextMaxId: String? = null,
        val moreAvailable: Boolean = false,
        val authRequired: Boolean = false,
        val challengeUrl: String = "",
        val error: String? = null
    )

    private val capturedPayloads = Collections.synchronizedList(mutableListOf<CapturedPayload>())
    private val pendingFetches = ConcurrentHashMap<String, (SameOriginFetchResult) -> Unit>()

    private fun snapshotPayloads(): List<CapturedPayload> = synchronized(capturedPayloads) {
        capturedPayloads.toList()
    }

    private fun snapshotPayloadCount(): Int = synchronized(capturedPayloads) {
        capturedPayloads.size
    }

    private fun snapshotPayloadsSince(minSeq: Long): List<CapturedPayload> = synchronized(capturedPayloads) {
        capturedPayloads.filter { it.seq > minSeq }
    }

    @Volatile
    private var lastFeedScrollCount = 0
    @Volatile
    private var lastProfileScrollCount = 0
    @Volatile
    private var lastCapturedHeaders: Map<String, String> = emptyMap()

    /**
     * Captured live request metadata so pagination can replay the exact request shape
     * Instagram Web just used (with its live `doc_id` and variables).
     */
    private data class CapturedGraphTemplate(
        val url: String,
        val friendlyName: String,
        val formBody: String,
        val headers: Map<String, String>
    )

    data class LiveFeedTemplateSnapshot(
        val url: String,
        val friendlyName: String,
        val formBody: String,
        val headers: Map<String, String>
    )

    private val feedTimelineTemplates = ConcurrentHashMap<InstagramFeedVariant, CapturedGraphTemplate>()
    private val feedPaginationTemplates = ConcurrentHashMap<InstagramFeedVariant, CapturedGraphTemplate>()
    @Volatile
    private var currentFeedVariant: InstagramFeedVariant = InstagramFeedVariant.HOME
    @Volatile
    private var profilePostsTemplate: CapturedGraphTemplate? = null
    @Volatile
    private var profileReelsTemplate: CapturedGraphTemplate? = null

    internal fun getLiveFeedTemplate(
        variant: InstagramFeedVariant,
        isPagination: Boolean
    ): LiveFeedTemplateSnapshot? {
        val tpl = if (isPagination) {
            feedPaginationTemplates[variant] ?: feedTimelineTemplates[variant]
        } else {
            feedTimelineTemplates[variant]
        } ?: return null
        return LiveFeedTemplateSnapshot(
            url = tpl.url,
            friendlyName = tpl.friendlyName,
            formBody = tpl.formBody,
            headers = tpl.headers
        )
    }

    private fun feedUrlForVariant(variant: InstagramFeedVariant): String {
        val qp = variant.queryParam ?: return "$BASE_URL/"
        return "$BASE_URL/?variant=$qp"
    }

    private fun feedPageKindForVariant(variant: InstagramFeedVariant): String {
        val qp = variant.queryParam ?: return "home"
        return "home:$qp"
    }

    private const val SAVE_TPL_PREFS_NAME = "ig_save_tpl_cache_v1"
    private const val SAVE_TPL_TTL_MS = 7L * 24L * 60L * 60L * 1000L

    data class CapturedSaveTemplate(
        val kind: String, // "REST" or "GRAPHQL"
        val isSaveAction: Boolean,
        val urlTemplate: String,
        val friendlyName: String,
        val formBodyTemplate: String,
        val contentType: String,
        val headers: Map<String, String>,
        val capturedAtMs: Long = System.currentTimeMillis()
    )

    data class SaveReplayRequest(
        val url: String,
        val formBody: String?,
        val extraHeaders: Map<String, String>,
        val kind: String
    )

    data class SaveLearnResult(
        val succeeded: Boolean = false,
        val alreadyInDesiredState: Boolean = false,
        val authRequired: Boolean = false,
        val challengeUrl: String = "",
        val rateLimited: Boolean = false,
        val capturedStatus: Int = 0,
        val capturedUrl: String = "",
        val capturedBodySnippet: String = "",
        val diagnostic: String = ""
    )

    @Volatile
    private var saveTplUserId: String = ""
    @Volatile
    private var saveTplLoadedFromDisk: Boolean = false
    @Volatile
    private var saveActionTemplate: CapturedSaveTemplate? = null
    @Volatile
    private var unsaveActionTemplate: CapturedSaveTemplate? = null
    @Volatile
    private var activeLearnMediaId: String = ""
    @Volatile
    private var activeLearnOwnerId: String = ""
    @Volatile
    private var activeLearnTargetSave: Boolean? = null

    private val REST_SAVE_PATH_REGEX = Regex(
        """(/(?:api/v1/)?(?:web/save|media)/)(\d+(?:_\d+)?)(/(?:save|unsave)/?)(?:\?.*)?$""",
        RegexOption.IGNORE_CASE
    )

    private const val SPY_INSTALL_JS = """
(function() {
  if (window.__igSpyInstalled) return;
  window.__igSpyInstalled = true;
  window.__igCapturedHeaders = window.__igCapturedHeaders || {};

  function shouldCaptureUrl(u) {
    if (!u || typeof u !== 'string') return false;
    var l = u.toLowerCase();
    return l.indexOf('/graphql/query') >= 0 ||
      l.indexOf('/api/graphql') >= 0 ||
      l.indexOf('/api/v1/feed/') >= 0 ||
      l.indexOf('/api/v1/users/web_profile_info') >= 0 ||
      l.indexOf('/api/v1/users/') >= 0 ||
      l.indexOf('/api/v1/clips/user') >= 0 ||
      l.indexOf('/api/v1/accounts/current_user') >= 0 ||
      l.indexOf('/api/v1/web/save/') >= 0 ||
      l.indexOf('/web/save/') >= 0 ||
      (l.indexOf('/api/v1/media/') >= 0 && (l.indexOf('/save') >= 0 || l.indexOf('/unsave') >= 0));
  }

  function recordHeaders(h) {
    try {
      if (!h) return;
      var interested = ['x-ig-app-id','x-asbd-id','x-csrftoken','x-fb-lsd','x-instagram-ajax','x-ig-www-claim','x-web-device-id','x-fb-friendly-name'];
      if (typeof h.forEach === 'function') {
        h.forEach(function(v, k) {
          var lk = String(k || '').toLowerCase();
          if (interested.indexOf(lk) >= 0 && v) window.__igCapturedHeaders[lk] = String(v);
        });
      } else if (typeof h === 'object') {
        Object.keys(h).forEach(function(k) {
          var lk = String(k || '').toLowerCase();
          if (interested.indexOf(lk) >= 0 && h[k]) window.__igCapturedHeaders[lk] = String(h[k]);
        });
      }
    } catch (e) {}
  }

  function headerValue(h, target) {
    try {
      if (!h) return '';
      var t = target.toLowerCase();
      if (typeof h.get === 'function') {
        return h.get(target) || h.get(t) || '';
      }
      var keys = Object.keys(h);
      for (var i = 0; i < keys.length; i++) {
        if (keys[i].toLowerCase() === t) return String(h[keys[i]] || '');
      }
    } catch (e) {}
    return '';
  }

  function extractReqBody(body) {
    try {
      if (!body) return '';
      if (typeof body === 'string') return body;
      if (typeof URLSearchParams !== 'undefined' && body instanceof URLSearchParams) return body.toString();
      if (typeof FormData !== 'undefined' && body instanceof FormData) {
        var parts = [];
        body.forEach(function(v, k) { parts.push(encodeURIComponent(k) + '=' + encodeURIComponent(String(v))); });
        return parts.join('&');
      }
    } catch (e) {}
    return '';
  }

  function emitCapture(url, status, text, reqBody, friendlyName) {
    try {
      if (window.__IgWebBridge && typeof window.__IgWebBridge.onCaptured === 'function') {
        if (text && text.length > 2) {
          window.__IgWebBridge.onCaptured(
            String(url || ''),
            Number(status || 0),
            String(text),
            String(reqBody || ''),
            String(friendlyName || ''),
            JSON.stringify(window.__igCapturedHeaders || {})
          );
        }
      }
    } catch (e) {}
  }

  function pauseVideos() {
    try {
      var vids = document.querySelectorAll('video, audio');
      for (var i = 0; i < vids.length; i++) {
        vids[i].muted = true;
        vids[i].preload = 'none';
        if (!vids[i].paused) vids[i].pause();
        if (vids[i].getAttribute('src')) vids[i].removeAttribute('src');
      }
    } catch (e) {}
  }
  setInterval(pauseVideos, 1200);

  // Hook window.fetch
  var origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function(input, init) {
      var url = '';
      var reqBody = '';
      var friendlyName = '';
      try {
        url = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
        var headers = (init && init.headers) || (input && input.headers) || null;
        recordHeaders(headers);
        friendlyName = headerValue(headers, 'x-fb-friendly-name');
        reqBody = extractReqBody(init && init.body);
      } catch (e) {}
      var p = origFetch.apply(this, arguments);
      if (shouldCaptureUrl(url)) {
        p.then(function(resp) {
          try {
            var clone = resp.clone();
            clone.text().then(function(txt) {
              emitCapture(resp.url || url, resp.status, txt, reqBody, friendlyName);
            }).catch(function(){});
          } catch (e) {}
        }).catch(function(){});
      }
      return p;
    };
  }

  // Hook XMLHttpRequest
  var OrigXHR = window.XMLHttpRequest;
  if (OrigXHR) {
    var origOpen = OrigXHR.prototype.open;
    var origSetHeader = OrigXHR.prototype.setRequestHeader;
    var origSend = OrigXHR.prototype.send;

    OrigXHR.prototype.open = function(method, url) {
      this.__igUrl = String(url || '');
      this.__igHeaders = {};
      return origOpen.apply(this, arguments);
    };
    OrigXHR.prototype.setRequestHeader = function(name, value) {
      try {
        if (this.__igHeaders) this.__igHeaders[String(name).toLowerCase()] = String(value);
        var obj = {};
        obj[String(name).toLowerCase()] = String(value);
        recordHeaders(obj);
      } catch (e) {}
      return origSetHeader.apply(this, arguments);
    };
    OrigXHR.prototype.send = function(body) {
      var self = this;
      try {
        var reqBody = extractReqBody(body);
        var u = self.__igUrl || '';
        var fn = (self.__igHeaders && self.__igHeaders['x-fb-friendly-name']) || '';
        if (shouldCaptureUrl(u)) {
          self.addEventListener('load', function() {
            try {
              var txt = (self.responseType === '' || self.responseType === 'text') ? self.responseText : '';
              emitCapture(self.responseURL || u, self.status, txt, reqBody, fn);
            } catch (e) {}
          });
        }
      } catch (e) {}
      return origSend.apply(this, arguments);
    };
  }
})();
"""

    private class BridgeJsInterface {
        @JavascriptInterface
        fun onCaptured(
            url: String,
            status: Int,
            body: String,
            reqBody: String,
            friendlyName: String,
            headersJson: String
        ) {
            if (body.isBlank() || status <= 0) return
            val parsedHeaders = runCatching {
                val obj = JSONObject(headersJson)
                val map = linkedMapOf<String, String>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k)
                    if (v.isNotBlank()) map[k] = v
                }
                map
            }.getOrDefault(emptyMap())
            if (parsedHeaders.isNotEmpty()) {
                lastCapturedHeaders = lastCapturedHeaders + parsedHeaders
                // Sync fresh CSRF / claim tokens into InstagramSessionStore
                val claim = parsedHeaders["x-ig-www-claim"]
                val ajax = parsedHeaders["x-instagram-ajax"]
                val lsd = parsedHeaders["x-fb-lsd"]
                val csrf = parsedHeaders["csrftoken"] ?: parsedHeaders["x-csrftoken"]
                val setCookie = if (!csrf.isNullOrBlank()) listOf("csrftoken=$csrf") else emptyList()
                val curSession = InstagramSessionStore.session.value
                if (curSession.isLoggedIn) {
                    InstagramSessionStore.mergeResponseMetadata(
                        setCookieHeaders = setCookie,
                        wwwClaimHeader = claim,
                        ajaxRolloutHash = ajax,
                        lsdToken = lsd,
                        expectedSessionId = curSession.sessionId,
                        expectedDsUserId = curSession.dsUserId
                    )
                }
            }

            val lowerUrl = url.lowercase(Locale.US)
            val lowerFn = friendlyName.lowercase(Locale.US)
            val bodyHasTimeline = body.contains("xdt_api__v1__feed__timeline__connection") ||
                lowerUrl.contains("/api/v1/feed/timeline")
            val bodyHasProfilePosts = body.contains("xdt_api__v1__feed__user_timeline_graphql_connection") ||
                lowerFn.contains("polarisprofileposts")
            val bodyHasProfileReels = lowerUrl.contains("/api/v1/clips/user") ||
                lowerFn.contains("polarisprofilereels") ||
                body.contains("xdt_api__v1__clips__user__connection_v2")

            if (reqBody.isNotBlank() && (lowerUrl.contains("graphql") || lowerUrl.contains("/api/v1/feed/timeline") || lowerUrl.contains("/api/v1/clips/user"))) {
                val tpl = CapturedGraphTemplate(
                    url = url,
                    friendlyName = friendlyName,
                    formBody = reqBody,
                    headers = parsedHeaders
                )
                when {
                    lowerFn.contains("feedtimelinepagination") -> {
                        val v = detectFeedVariant(url, reqBody)
                        feedPaginationTemplates[v] = tpl
                    }
                    lowerFn.contains("feedtimeline") || bodyHasTimeline -> {
                        val v = detectFeedVariant(url, reqBody)
                        if (hasNonNullAfterCursor(reqBody)) {
                            feedPaginationTemplates[v] = tpl
                        } else {
                            feedTimelineTemplates[v] = tpl
                        }
                    }
                    bodyHasProfilePosts -> profilePostsTemplate = tpl
                    bodyHasProfileReels -> profileReelsTemplate = tpl
                }
            }

            captureSaveTemplateIfMatch(
                url = url,
                status = status,
                body = body,
                reqBody = reqBody,
                friendlyName = friendlyName,
                headers = parsedHeaders
            )

            captureSaveTemplateIfMatch(
                url = url,
                status = status,
                body = body,
                reqBody = reqBody,
                friendlyName = friendlyName,
                headers = parsedHeaders
            )

            val myEpoch = captureEpoch.get()
            // Parse JSON once on a background thread and signal waiting coroutines immediately
            bridgeParseScope.launch {
                val parsedJson = parseJsonBodySafe(body)
                if (captureEpoch.get() != myEpoch) return@launch
                val seq = captureSeq.incrementAndGet()
                val payload = CapturedPayload(
                    url = url,
                    status = status,
                    body = body,
                    requestBody = reqBody,
                    friendlyName = friendlyName,
                    parsedJson = parsedJson,
                    seq = seq
                )
                synchronized(capturedPayloads) {
                    if (captureEpoch.get() != myEpoch) return@launch
                    capturedPayloads.add(payload)
                    while (capturedPayloads.size > MAX_CAPTURED_PAYLOADS) {
                        val evictIdx = capturedPayloads.indexOfFirst {
                            val u = it.url.lowercase(Locale.US)
                            !u.contains("reels_tray") && !it.friendlyName.contains("Stories", ignoreCase = true)
                        }
                        if (evictIdx >= 0) capturedPayloads.removeAt(evictIdx)
                        else capturedPayloads.removeAt(0)
                    }
                }
                captureSignals.tryEmit(seq)
            }
        }

        @JavascriptInterface
        fun onFetchResult(requestId: String, status: Int, url: String, body: String, error: String) {
            val cb = pendingFetches.remove(requestId) ?: return
            cb(SameOriginFetchResult(status = status, url = url, body = body, error = error))
        }
    }

    private fun detectFeedVariant(url: String, formBody: String): InstagramFeedVariant {
        val lowerUrl = url.lowercase(Locale.US)
        if (lowerUrl.contains("variant=favorites")) return InstagramFeedVariant.FAVORITES
        if (lowerUrl.contains("variant=following")) return InstagramFeedVariant.FOLLOWING
        val decodedBody = runCatching { java.net.URLDecoder.decode(formBody, "UTF-8") }
            .getOrDefault(formBody)
            .lowercase(Locale.US)
        return when {
            decodedBody.contains("\"variant\":\"favorites\"") ||
                decodedBody.contains("\"feed_view_type\":\"favorites\"") -> InstagramFeedVariant.FAVORITES
            decodedBody.contains("\"variant\":\"following\"") ||
                decodedBody.contains("\"feed_view_type\":\"following\"") -> InstagramFeedVariant.FOLLOWING
            else -> currentFeedVariant
        }
    }

    private fun hasNonNullAfterCursor(formBody: String): Boolean {
        for (pair in formBody.split('&')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            if (pair.substring(0, idx) == "variables") {
                val rawVal = pair.substring(idx + 1)
                val decoded = runCatching { java.net.URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal)
                val obj = runCatching { JSONObject(decoded) }.getOrNull() ?: return false
                if (!obj.has("after") || obj.isNull("after")) return false
                val after = obj.optString("after").trim()
                return after.isNotEmpty() && !after.equals("null", ignoreCase = true)
            }
        }
        return false
    }

    fun destroy() {
        mainHandler.post {
            idleRunnable?.let { mainHandler.removeCallbacks(it) }
            idleRunnable = null
            destroyWebViewNow()
        }
        clearState()
    }

    private fun clearCapturedPayloads() {
        captureEpoch.incrementAndGet()
        synchronized(capturedPayloads) { capturedPayloads.clear() }
    }

    private fun clearState() {
        clearCapturedPayloads()
        feedTimelineTemplates.clear()
        feedPaginationTemplates.clear()
        currentFeedVariant = InstagramFeedVariant.HOME
        profilePostsTemplate = null
        profileReelsTemplate = null
        lastCapturedHeaders = emptyMap()
        saveActionTemplate = null
        unsaveActionTemplate = null
        saveTplUserId = ""
        saveTplLoadedFromDisk = false
        activeLearnMediaId = ""
        activeLearnOwnerId = ""
        activeLearnTargetSave = null
        currentLoadedUserId = ""
        currentLoadedSessionId = ""
        currentPageKind = ""
        currentPageFinishedAtMs = 0L
        lastFeedScrollCount = 0
        lastProfileScrollCount = 0
        pendingFetches.values.forEach { cb ->
            runCatching { cb(SameOriginFetchResult(0, "", "", "Bridge destroyed")) }
        }
        pendingFetches.clear()
    }

    private fun scheduleIdleDestroy() {
        mainHandler.post {
            idleRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = Runnable {
                destroyWebViewNow()
                clearState()
            }
            idleRunnable = r
            mainHandler.postDelayed(r, IDLE_DESTROY_MS)
        }
    }

    private fun destroyWebViewNow() {
        val wv = webView ?: return
        webView = null
        runCatching { wv.stopLoading() }
        runCatching {
            wv.webViewClient = WebViewClient()
            wv.webChromeClient = null
            wv.removeJavascriptInterface(JS_BRIDGE_NAME)
            wv.removeAllViews()
            wv.destroy()
        }
    }

    private fun emptyWebResponse(mimeType: String): WebResourceResponse {
        return WebResourceResponse(
            mimeType,
            "UTF-8",
            200,
            "OK",
            emptyMap(),
            ByteArrayInputStream(ByteArray(0))
        )
    }

    private suspend fun syncSessionCookies(session: InstagramSession) = withContext(Dispatchers.IO) {
        runCatching {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            val cookieHeader = session.buildCookieHeader()
            if (cookieHeader.isNotBlank()) {
                val pairs = cookieHeader.split(';')
                for (pair in pairs) {
                    val idx = pair.indexOf('=')
                    if (idx <= 0) continue
                    val name = pair.substring(0, idx).trim()
                    val value = pair.substring(idx + 1).trim()
                    if (name.isEmpty() || value.isEmpty()) continue
                    val encoded = "$name=$value; Path=/; Domain=.instagram.com; Secure"
                    cm.setCookie("https://www.instagram.com", encoded)
                    cm.setCookie("https://instagram.com", encoded)
                }
                cm.flush()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun ensureWebView(
        context: Context,
        session: InstagramSession,
        useDesktopUa: Boolean = false
    ): WebView? {
        val existing = webView
        if (existing != null && currentLoadedUserId == session.dsUserId && currentLoadedSessionId == session.sessionId) {
            scheduleIdleDestroy()
            return existing
        }
        syncSessionCookies(session)
        return withContext(Dispatchers.Main) {
            val cur = webView
            if (cur != null && currentLoadedUserId == session.dsUserId && currentLoadedSessionId == session.sessionId) {
                scheduleIdleDestroy()
                return@withContext cur
            }
            if (cur != null) {
                destroyWebViewNow()
                clearState()
            }
            try {
                val wv = WebView(context.applicationContext)
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(wv, true)
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    databaseEnabled = true
                    loadsImagesAutomatically = false
                    blockNetworkImage = true
                    mediaPlaybackRequiresUserGesture = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    cacheMode = WebSettings.LOAD_DEFAULT
                    userAgentString = if (useDesktopUa) {
                        DESKTOP_FALLBACK_UA
                    } else {
                        session.userAgent.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT }
                    }
                }
                wv.addJavascriptInterface(BridgeJsInterface(), JS_BRIDGE_NAME)
                wv.webChromeClient = WebChromeClient()
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                        currentPageFinishedAtMs = 0L
                        view?.evaluateJavascript(SPY_INSTALL_JS, null)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        view?.evaluateJavascript(SPY_INSTALL_JS, null)
                        currentPageFinishedAtMs = System.currentTimeMillis()
                        captureSignals.tryEmit(captureSeq.incrementAndGet())
                    }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val req = request ?: return null
                    if (req.isForMainFrame) return null
                    val url = req.url?.toString()?.lowercase(Locale.US).orEmpty()
                    if (url.isBlank()) return null
                    val path = req.url?.encodedPath?.lowercase(Locale.US).orEmpty()
                    val accept = req.requestHeaders?.entries
                        ?.firstOrNull { it.key.equals("accept", ignoreCase = true) }
                        ?.value?.lowercase(Locale.US).orEmpty()

                    val isTelemetry = url.contains("/logging_client_events") ||
                        url.contains("/ajax/bz") ||
                        url.contains("/ajax/qm") ||
                        url.contains("/api/v1/loom/") ||
                        url.contains("facebook.com/tr") ||
                        url.contains("doubleclick.net") ||
                        url.contains("google-analytics.com") ||
                        url.contains("sentry.io")
                    val isVideoOrAudio = path.endsWith(".mp4") ||
                        path.endsWith(".m4v") ||
                        path.endsWith(".m4a") ||
                        path.endsWith(".webm") ||
                        path.endsWith(".mp3") ||
                        path.endsWith(".aac") ||
                        path.endsWith(".ogg") ||
                        path.endsWith(".m3u8") ||
                        path.endsWith(".mpd") ||
                        accept.startsWith("video/") ||
                        accept.startsWith("audio/") ||
                        (url.contains("bytestart=") && (url.contains("cdninstagram.com") || url.contains("fbcdn.net")))
                    val isFont = path.endsWith(".woff2") ||
                        path.endsWith(".woff") ||
                        path.endsWith(".ttf") ||
                        path.endsWith(".otf") ||
                        path.endsWith(".eot") ||
                        accept.contains("font/")
                    val isCss = path.endsWith(".css") || accept.contains("text/css")
                    val isCdnImage = (path.endsWith(".jpg") ||
                        path.endsWith(".jpeg") ||
                        path.endsWith(".png") ||
                        path.endsWith(".webp") ||
                        path.endsWith(".avif") ||
                        path.endsWith(".gif") ||
                        path.endsWith(".ico") ||
                        path.endsWith(".svg")) &&
                        (url.contains("cdninstagram.com") || url.contains("fbcdn.net") || url.contains("scontent"))

                    return when {
                        isCss -> emptyWebResponse("text/css")
                        isTelemetry || isVideoOrAudio || isFont || isCdnImage -> emptyWebResponse("text/plain")
                        else -> null
                    }
                }
            }
            // Give the headless WebView a realistic phone viewport so IntersectionObserver
            // and infinite-scroll triggers fire natively!
            wv.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(2400, android.view.View.MeasureSpec.EXACTLY)
            )
            wv.layout(0, 0, 1080, 2400)
            webView = wv
            currentLoadedUserId = session.dsUserId
            currentLoadedSessionId = session.sessionId
            scheduleIdleDestroy()
            wv
        } catch (_: Throwable) {
            null
        }
        }
    }

    private suspend fun waitForCaptureSignal(timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs.coerceAtLeast(50L)) {
            captureSignals.first()
        }
    }

    private suspend fun navigateAndWait(
        wv: WebView,
        url: String,
        pageKind: String,
        timeoutMs: Long,
        isSatisfied: () -> Boolean
    ): String {
        val navStartedAt = System.currentTimeMillis()
        currentPageFinishedAtMs = 0L
        withContext(Dispatchers.Main) {
            currentPageKind = pageKind
            wv.evaluateJavascript(SPY_INSTALL_JS, null)
            wv.loadUrl(url)
        }
        val deadline = navStartedAt + timeoutMs
        var injectedAgain = false
        while (System.currentTimeMillis() < deadline) {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtMost(350L)
            if (remaining > 0L) {
                waitForCaptureSignal(remaining)
            }
            val currentUrl = withContext(Dispatchers.Main) { runCatching { wv.url.orEmpty() }.getOrDefault("") }
            if (currentUrl.contains("/accounts/login", ignoreCase = true) ||
                currentUrl.contains("/challenge", ignoreCase = true) ||
                currentUrl.contains("/checkpoint", ignoreCase = true)
            ) {
                return currentUrl
            }
            if (!injectedAgain && System.currentTimeMillis() - navStartedAt > 1_200L) {
                injectedAgain = true
                withContext(Dispatchers.Main) { wv.evaluateJavascript(SPY_INSTALL_JS, null) }
            }
            if (isSatisfied()) {
                // Brief coalesce window so parallel responses (e.g. stories + posts) land together
                delay(220L)
                break
            }
            // If page finished loading and no XHRs satisfy within 650ms, return early so caller can parse SSR HTML!
            val finishedAt = currentPageFinishedAtMs
            if (finishedAt > 0L && System.currentTimeMillis() - finishedAt >= 650L) {
                break
            }
        }
        return withContext(Dispatchers.Main) { runCatching { wv.url.orEmpty() }.getOrDefault("") }
    }

    private suspend fun readCurrentHtml(wv: WebView): String = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            wv.evaluateJavascript(
                "(function(){ return document.documentElement ? document.documentElement.outerHTML : ''; })();"
            ) { jsonStr ->
                if (cont.isActive) {
                    cont.resume(decodeJsString(jsonStr))
                }
            }
        }
    }

    private suspend fun scrollWebView(wv: WebView, scrollIndex: Int) {
        withContext(Dispatchers.Main) {
            val yExpr = "(document.body ? document.body.scrollHeight : 3000) + ${(scrollIndex + 1) * 1800}"
            wv.evaluateJavascript(
                """
                (function() {
                  try {
                    window.scrollTo(0, $yExpr);
                    var main = document.querySelector('main');
                    if (main && main.scrollHeight > main.clientHeight) {
                      main.scrollTop = main.scrollHeight;
                    }
                    window.dispatchEvent(new Event('scroll'));
                  } catch (e) {}
                })();
                """.trimIndent(),
                null
            )
        }
    }

    private fun decodeJsString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return runCatching {
            org.json.JSONTokener(raw).nextValue() as? String ?: ""
        }.getOrDefault("")
    }

    private fun parseJsonBodySafe(body: String): JSONObject? {
        var norm = body.trim()
        if (norm.startsWith("for (;;);")) {
            norm = norm.removePrefix("for (;;);").trim()
        }
        if (!norm.startsWith("{")) {
            // Try NDJSON merge
            val objects = mutableListOf<JSONObject>()
            norm.lineSequence().forEach { line ->
                val t = line.trim().removePrefix("for (;;);").trim()
                if (t.startsWith("{")) {
                    runCatching { JSONObject(t) }.getOrNull()?.let(objects::add)
                }
            }
            if (objects.isEmpty()) return null
            if (objects.size == 1) return objects[0]
            val merged = JSONObject()
            val mergedData = JSONObject()
            var hasData = false
            for (o in objects) {
                val d = o.optJSONObject("data")
                if (d != null) {
                    hasData = true
                    val ks = d.keys()
                    while (ks.hasNext()) {
                        val k = ks.next()
                        if (!mergedData.has(k) || mergedData.isNull(k)) mergedData.put(k, d.opt(k))
                    }
                }
                val tk = o.keys()
                while (tk.hasNext()) {
                    val k = tk.next()
                    if (k != "data" && (!merged.has(k) || merged.isNull(k))) merged.put(k, o.opt(k))
                }
            }
            if (hasData) merged.put("data", mergedData)
            return merged
        }
        return runCatching { JSONObject(norm) }.getOrNull() ?: run {
            val objects = mutableListOf<JSONObject>()
            norm.lineSequence().forEach { line ->
                val t = line.trim().removePrefix("for (;;);").trim()
                if (t.startsWith("{")) {
                    runCatching { JSONObject(t) }.getOrNull()?.let(objects::add)
                }
            }
            objects.firstOrNull { it.has("data") || it.has("feed_items") || it.has("items") } ?: objects.firstOrNull()
        }
    }

    private fun extractFromPayloadsForHome(
        payloads: List<CapturedPayload>
    ): Triple<List<InstagramPost>, Pair<String?, Boolean>, Pair<List<InstagramStoryReel>, InstagramUser?>> {
        val posts = LinkedHashMap<String, InstagramPost>()
        var nextCursor: String? = null
        var moreAvailable = false
        val stories = LinkedHashMap<String, InstagramStoryReel>()
        var currentUser: InstagramUser? = null

        for (p in payloads) {
            if (p.status !in 200..299) continue
            val json = p.parsedJson ?: parseJsonBodySafe(p.body) ?: continue
            val lowerUrl = p.url.lowercase(Locale.US)

            if (lowerUrl.contains("/accounts/current_user") || (currentUser == null && lowerUrl.contains("/api/v1/users/"))) {
                val uObj = json.optJSONObject("user")
                if (uObj != null) {
                    val parsed = InstagramWebParser.parseUser(uObj)
                    if (parsed.username.isNotBlank()) currentUser = parsed
                }
            }

            if (lowerUrl.contains("/reels_tray") || p.body.contains("xdt_api__v1__feed__reels_tray")) {
                InstagramWebParser.extractStoryReels(json).forEach { stories[it.user.id] = it }
            }

            if (lowerUrl.contains("/feed/timeline") ||
                p.body.contains("xdt_api__v1__feed__timeline__connection") ||
                p.body.contains("\"feed_items\"")
            ) {
                val page = InstagramWebParser.extractFeedPageFromJson(json)
                page.items.forEach { posts[it.id] = it }
                if (!page.nextMaxId.isNullOrBlank()) {
                    nextCursor = page.nextMaxId
                    moreAvailable = page.moreAvailable
                }
            }
        }
        return Triple(posts.values.toList(), (nextCursor to moreAvailable), (stories.values.toList() to currentUser))
    }

    private fun extractFromPayloadsForProfile(
        payloads: List<CapturedPayload>,
        targetUsername: String,
        viewerUserId: String
    ): ProfileCaptureResult {
        val targetLower = targetUsername.trim().removePrefix("@").lowercase(Locale.US)
        var resolvedUser: InstagramUser? = null
        val posts = LinkedHashMap<String, InstagramPost>()
        var nextCursor: String? = null
        var moreAvailable = false

        for (p in payloads) {
            if (p.status !in 200..299) continue
            val json = p.parsedJson ?: parseJsonBodySafe(p.body) ?: continue
            val lowerUrl = p.url.lowercase(Locale.US)

            // 1) web_profile_info
            val webProfileUser = json.optJSONObject("data")?.optJSONObject("user")
                ?.takeIf { it.has("edge_owner_to_timeline_media") || it.has("edge_followed_by") }
            if (webProfileUser != null) {
                val u = InstagramWebParser.parseGraphUser(webProfileUser)
                if (u.username.equals(targetLower, true) || resolvedUser == null) {
                    resolvedUser = mergeBetterUser(resolvedUser, u)
                    val tl = webProfileUser.optJSONObject("edge_owner_to_timeline_media")
                    val edges = tl?.optJSONArray("edges")
                    if (edges != null) {
                        for (i in 0 until edges.length()) {
                            val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                            InstagramWebParser.parseGraphNodePost(node, resolvedUser!!)?.let { posts[it.id] = it }
                        }
                        val pi = tl.optJSONObject("page_info")
                        val c = pi?.takeIf { !it.isNull("end_cursor") }?.optString("end_cursor")?.takeIf { it.isNotBlank() && it != "null" }
                        if (c != null) {
                            nextCursor = c
                            moreAvailable = pi.optBoolean("has_next_page", true)
                        }
                    }
                }
            }

            // 2) PolarisProfilePageContentQuery / REST user info
            val dataUser = json.optJSONObject("data")?.optJSONObject("user")
                ?: json.optJSONObject("user")
            if (dataUser != null && (dataUser.has("follower_count") || dataUser.has("media_count") || dataUser.has("biography") || dataUser.has("full_name"))) {
                val u = InstagramWebParser.parseUser(dataUser)
                val matchesTarget = targetLower.isBlank() ||
                    u.username.equals(targetLower, true) ||
                    (u.id.isNotBlank() && u.id != viewerUserId && lowerUrl.contains("graphql") && p.friendlyName.contains("Profile", true))
                if (matchesTarget) {
                    resolvedUser = mergeBetterUser(resolvedUser, u)
                }
            }

            // 3) PolarisProfilePostsQuery / xdt_api__v1__feed__user_timeline_graphql_connection / REST /api/v1/feed/user/
            val hasUserPosts = p.body.contains("xdt_api__v1__feed__user_timeline_graphql_connection") ||
                lowerUrl.contains("/api/v1/feed/user/")
            if (hasUserPosts) {
                val page = InstagramWebParser.extractFeedPageFromJson(json, fallbackOwner = resolvedUser)
                page.items.forEach { posts[it.id] = it }
                if (!page.nextMaxId.isNullOrBlank()) {
                    nextCursor = page.nextMaxId
                    moreAvailable = page.moreAvailable
                }
            }
        }
        val finalOwner = resolvedUser
        val finalPosts = if (finalOwner != null) {
            posts.values.map { post ->
                if (post.owner.username.isBlank() || post.owner.id.isBlank()) {
                    post.copy(owner = mergeBetterUser(post.owner, finalOwner))
                } else post
            }
        } else {
            posts.values.toList()
        }
        return ProfileCaptureResult(
            user = finalOwner,
            posts = finalPosts,
            nextMaxId = nextCursor,
            moreAvailable = moreAvailable
        )
    }

    private fun mergeBetterUser(existing: InstagramUser?, incoming: InstagramUser): InstagramUser {
        if (existing == null) return incoming
        return InstagramUser(
            id = incoming.id.ifBlank { existing.id },
            username = incoming.username.ifBlank { existing.username },
            fullName = incoming.fullName.ifBlank { existing.fullName },
            profilePicUrl = incoming.profilePicUrl.ifBlank { existing.profilePicUrl },
            isVerified = incoming.isVerified || existing.isVerified,
            isPrivate = if (incoming.countsKnown) incoming.isPrivate else existing.isPrivate,
            biography = incoming.biography.ifBlank { existing.biography },
            externalUrl = incoming.externalUrl.ifBlank { existing.externalUrl },
            postCount = if (incoming.countsKnown) incoming.postCount else existing.postCount,
            followerCount = if (incoming.countsKnown) incoming.followerCount else existing.followerCount,
            followingCount = if (incoming.countsKnown) incoming.followingCount else existing.followingCount,
            hasActiveStory = incoming.hasActiveStory || existing.hasActiveStory,
            isFollowedByViewer = incoming.isFollowedByViewer || existing.isFollowedByViewer,
            countsKnown = incoming.countsKnown || existing.countsKnown
        )
    }

    suspend fun fetchHomeFeedAndStories(
        context: Context,
        session: InstagramSession,
        targetPosts: Int = 8,
        variant: InstagramFeedVariant = InstagramFeedVariant.HOME
    ): HomeCaptureResult = bridgeMutex.withLock {
        val wv = ensureWebView(context, session) ?: return@withLock HomeCaptureResult(
            error = "Could not initialize Instagram Web engine."
        )
        clearCapturedPayloads()
        lastFeedScrollCount = 0
        currentFeedVariant = variant
        val targetUrl = feedUrlForVariant(variant)
        val targetPageKind = feedPageKindForVariant(variant)

        val startTime = System.currentTimeMillis()
        val finalUrl = navigateAndWait(
            wv = wv,
            url = targetUrl,
            pageKind = targetPageKind,
            timeoutMs = 9_000L,
            isSatisfied = {
                val snap = snapshotPayloads()
                val (posts, _, extras) = extractFromPayloadsForHome(snap)
                if (variant == InstagramFeedVariant.HOME) {
                    posts.size >= 4 || (posts.isNotEmpty() && extras.first.isNotEmpty())
                } else {
                    posts.size >= 4
                }
            }
        )
        if (finalUrl.contains("/accounts/login", ignoreCase = true)) {
            return@withLock HomeCaptureResult(authRequired = true, error = "Session expired. Please sign in again.")
        }
        if (finalUrl.contains("/challenge", ignoreCase = true) || finalUrl.contains("/checkpoint", ignoreCase = true)) {
            return@withLock HomeCaptureResult(challengeUrl = finalUrl, error = "Instagram requested verification.")
        }

        // Parse SSR HTML from the live loaded document too
        val html = readCurrentHtml(wv)
        val boot = InstagramWebParser.parseHtmlBootstrap(html)
        if (boot.ajaxRolloutHash.isNotBlank() || boot.fbDtsg.isNotBlank() || boot.lsdToken.isNotBlank()) {
            InstagramSessionStore.mergeResponseMetadata(
                setCookieHeaders = emptyList(),
                wwwClaimHeader = boot.wwwClaim.takeIf { it.isNotBlank() },
                ajaxRolloutHash = boot.ajaxRolloutHash,
                fbDtsg = boot.fbDtsg,
                lsdToken = boot.lsdToken,
                expectedSessionId = session.sessionId,
                expectedDsUserId = session.dsUserId
            )
        }

        val combinedPosts = LinkedHashMap<String, InstagramPost>()
        val combinedStories = LinkedHashMap<String, InstagramStoryReel>()
        var nextCursor: String? = null
        var moreAvailable = false
        var currentUser: InstagramUser? = null

        val (capPosts, capPage, capExtras) = extractFromPayloadsForHome(snapshotPayloads())
        val ssrItems = boot.ssrFeedPage?.items.orEmpty()
        // Prefer the live captured payload order whenever it is rich or for chronological variants
        if (capPosts.size >= 4 || (variant != InstagramFeedVariant.HOME && capPosts.isNotEmpty())) {
            capPosts.forEach { combinedPosts[it.id] = it }
            if (!capPage.first.isNullOrBlank()) {
                nextCursor = capPage.first
                moreAvailable = capPage.second
            }
        } else {
            ssrItems.forEach { combinedPosts[it.id] = it }
            if (!boot.ssrFeedPage?.nextMaxId.isNullOrBlank()) {
                nextCursor = boot.ssrFeedPage?.nextMaxId
                moreAvailable = boot.ssrFeedPage?.moreAvailable == true
            }
            capPosts.forEach { combinedPosts[it.id] = it }
            if (!capPage.first.isNullOrBlank()) {
                nextCursor = capPage.first
                moreAvailable = capPage.second
            }
        }
        boot.ssrStoryReels?.forEach { combinedStories[it.user.id] = it }
        capExtras.first.forEach { combinedStories[it.user.id] = it }
        currentUser = capExtras.second

        // Only scroll once if we got fewer than 4 posts; avoid stalling users waiting for extra pages
        var scrollAttempts = 0
        val desiredInitial = targetPosts.coerceAtMost(6)
        while (combinedPosts.size < desiredInitial && scrollAttempts < 2 && (System.currentTimeMillis() - startTime) < 12_000L) {
            val beforeSeq = captureSeq.get()
            scrollWebView(wv, scrollAttempts)
            lastFeedScrollCount = scrollAttempts + 1
            scrollAttempts += 1
            val waitDeadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < waitDeadline) {
                waitForCaptureSignal((waitDeadline - System.currentTimeMillis()).coerceAtMost(350L))
                val slice = snapshotPayloadsSince(beforeSeq)
                if (slice.isNotEmpty()) {
                    delay(180L)
                    val (newPosts, newPage, newExtras) = extractFromPayloadsForHome(snapshotPayloadsSince(beforeSeq))
                    newPosts.forEach { combinedPosts[it.id] = it }
                    if (!newPage.first.isNullOrBlank()) {
                        nextCursor = newPage.first
                        moreAvailable = newPage.second
                    }
                    newExtras.first.forEach { combinedStories[it.user.id] = it }
                    if (currentUser == null) currentUser = newExtras.second
                    break
                }
            }
        }

        // Also detect viewer's username from SSR HTML when current_user didn't fire
        if (currentUser == null && session.dsUserId.isNotBlank()) {
            val viewerMatch = Regex(
                """"id"\s*:\s*"${Regex.escape(session.dsUserId)}"\s*,\s*"username"\s*:\s*"([^"]+)""""
            ).find(html)?.groupValues?.getOrNull(1)
                ?: Regex(
                    """"username"\s*:\s*"([^"]+)"\s*,\s*"id"\s*:\s*"${Regex.escape(session.dsUserId)}""""
                ).find(html)?.groupValues?.getOrNull(1)
            if (!viewerMatch.isNullOrBlank()) {
                currentUser = InstagramUser(id = session.dsUserId, username = viewerMatch, countsKnown = false)
            }
        }

        scheduleIdleDestroy()
        HomeCaptureResult(
            posts = combinedPosts.values.toList(),
            nextMaxId = nextCursor,
            moreAvailable = moreAvailable && !nextCursor.isNullOrBlank(),
            stories = combinedStories.values.toList(),
            currentUser = currentUser,
            error = if (combinedPosts.isEmpty()) "No feed posts loaded from Instagram Web." else null
        )
    }

    suspend fun loadMoreHomeFeed(
        context: Context,
        session: InstagramSession,
        existingIds: Set<String> = emptySet(),
        cursorHint: String? = null,
        variant: InstagramFeedVariant = InstagramFeedVariant.HOME
    ): HomeCaptureResult = bridgeMutex.withLock {
        val wv = ensureWebView(context, session) ?: return@withLock HomeCaptureResult(
            error = "Could not initialize Instagram Web engine."
        )

        val collectedNew = LinkedHashMap<String, InstagramPost>()
        var nextCursor: String? = null
        var moreAvailable = false
        val stories = LinkedHashMap<String, InstagramStoryReel>()
        val targetUrl = feedUrlForVariant(variant)
        val targetPageKind = feedPageKindForVariant(variant)

        // Strategy 1 (FAST ~300–600ms): Replay captured live template via Same-Origin fetch() first!
        val tpl = feedPaginationTemplates[variant] ?: feedTimelineTemplates[variant]
        val curUrlNow = withContext(Dispatchers.Main) { runCatching { wv.url.orEmpty() }.getOrDefault("") }
        if (tpl != null && !cursorHint.isNullOrBlank() && !cursorHint.startsWith("scroll_") && curUrlNow.contains("instagram.com", ignoreCase = true)) {
            val patchedBody = patchFormBodyCursor(tpl.formBody, cursorHint)
            val fetchRes = executeSameOriginFetchInternal(
                wv = wv,
                url = tpl.url,
                method = "POST",
                formBody = patchedBody,
                headers = tpl.headers,
                referer = targetUrl
            )
            if (fetchRes.status in 200..299 && fetchRes.body.isNotBlank()) {
                val json = parseJsonBodySafe(fetchRes.body)
                if (json != null) {
                    val page = InstagramWebParser.extractFeedPageFromJson(json)
                    page.items.forEach { p ->
                        if (p.id !in existingIds) collectedNew[p.id] = p
                    }
                    if (!page.nextMaxId.isNullOrBlank()) {
                        nextCursor = page.nextMaxId
                        moreAvailable = page.moreAvailable
                    }
                }
            }
        }

        // Strategy 2 (Fallback): Native scroll on the warm home WebView
        if (collectedNew.isEmpty()) {
            if (currentPageKind != targetPageKind) {
                clearCapturedPayloads()
                lastFeedScrollCount = 0
                currentFeedVariant = variant
                val url = navigateAndWait(
                    wv = wv,
                    url = targetUrl,
                    pageKind = targetPageKind,
                    timeoutMs = 7_000L,
                    isSatisfied = {
                        extractFromPayloadsForHome(snapshotPayloads()).first.isNotEmpty()
                    }
                )
                if (url.contains("/accounts/login", ignoreCase = true)) {
                    return@withLock HomeCaptureResult(authRequired = true, error = "Session expired. Please sign in again.")
                }
            }

            for (attempt in 0 until 2) {
                val beforeSeq = captureSeq.get()
                scrollWebView(wv, lastFeedScrollCount + attempt)
                val deadline = System.currentTimeMillis() + 3_200L
                while (System.currentTimeMillis() < deadline) {
                    waitForCaptureSignal((deadline - System.currentTimeMillis()).coerceAtMost(350L))
                    val slice = snapshotPayloadsSince(beforeSeq)
                    if (slice.isNotEmpty()) {
                        delay(180L)
                        val (newPosts, newPage, newExtras) = extractFromPayloadsForHome(snapshotPayloadsSince(beforeSeq))
                        newPosts.forEach { p ->
                            if (p.id !in existingIds) collectedNew[p.id] = p
                        }
                        if (!newPage.first.isNullOrBlank()) {
                            nextCursor = newPage.first
                            moreAvailable = newPage.second
                        }
                        newExtras.first.forEach { stories[it.user.id] = it }
                        if (collectedNew.isNotEmpty()) break
                    }
                }
                lastFeedScrollCount += 1
                if (collectedNew.isNotEmpty()) break
            }
        }

        scheduleIdleDestroy()
        HomeCaptureResult(
            posts = collectedNew.values.toList(),
            nextMaxId = nextCursor,
            moreAvailable = moreAvailable && !nextCursor.isNullOrBlank(),
            stories = stories.values.toList(),
            error = null
        )
    }

    suspend fun fetchProfileWithPosts(
        context: Context,
        session: InstagramSession,
        username: String
    ): ProfileCaptureResult = bridgeMutex.withLock {
        val targetLower = username.trim().removePrefix("@").lowercase(Locale.US)
        if (targetLower.isBlank()) return@withLock ProfileCaptureResult(error = "Invalid username.")

        val wv = ensureWebView(context, session) ?: return@withLock ProfileCaptureResult(
            error = "Could not initialize Instagram Web engine."
        )
        clearCapturedPayloads()
        lastProfileScrollCount = 0
        profilePostsTemplate = null

        val profileUrl = "$BASE_URL/$targetLower/"
        val finalUrl = navigateAndWait(
            wv = wv,
            url = profileUrl,
            pageKind = "profile:$targetLower",
            timeoutMs = 10_000L,
            isSatisfied = {
                val res = extractFromPayloadsForProfile(snapshotPayloads(), targetLower, session.dsUserId)
                res.posts.isNotEmpty() || (res.user?.isPrivate == true && res.user.countsKnown && !res.user.isFollowedByViewer)
            }
        )
        if (finalUrl.contains("/accounts/login", ignoreCase = true)) {
            return@withLock ProfileCaptureResult(authRequired = true, error = "Session expired. Please sign in again.")
        }
        if (finalUrl.contains("/challenge", ignoreCase = true) || finalUrl.contains("/checkpoint", ignoreCase = true)) {
            return@withLock ProfileCaptureResult(challengeUrl = finalUrl, error = "Instagram requested verification.")
        }

        // Scroll slightly once if user loaded but posts grid hasn't triggered yet
        var res = extractFromPayloadsForProfile(snapshotPayloads(), targetLower, session.dsUserId)
        val html = readCurrentHtml(wv)
        val htmlPayload = InstagramWebParser.parseProfileFromHtml(html, targetLower, viewerUserId = session.dsUserId)
        var resolvedUser = when {
            res.user != null && htmlPayload?.user != null -> mergeBetterUser(htmlPayload.user, res.user)
            res.user != null -> res.user
            else -> htmlPayload?.user
        }

        val combinedPosts = LinkedHashMap<String, InstagramPost>()
        htmlPayload?.posts?.forEach { combinedPosts[it.id] = it }
        res.posts.forEach { combinedPosts[it.id] = it }
        var nextCursor = res.nextMaxId ?: htmlPayload?.nextMaxId
        var moreAvailable = res.moreAvailable || (htmlPayload?.moreAvailable == true)

        if (combinedPosts.size < 12 && (resolvedUser == null || !resolvedUser.isPrivate || resolvedUser.isFollowedByViewer)) {
            val beforeSeq = captureSeq.get()
            scrollWebView(wv, 0)
            lastProfileScrollCount = 1
            val deadline = System.currentTimeMillis() + 3_200L
            while (System.currentTimeMillis() < deadline) {
                waitForCaptureSignal((deadline - System.currentTimeMillis()).coerceAtMost(350L))
                val slice = snapshotPayloadsSince(beforeSeq)
                if (slice.isNotEmpty()) {
                    delay(180L)
                    res = extractFromPayloadsForProfile(snapshotPayloadsSince(beforeSeq), targetLower, session.dsUserId)
                    res.user?.let { resolvedUser = mergeBetterUser(resolvedUser, it) }
                    res.posts.forEach { combinedPosts[it.id] = it }
                    if (!res.nextMaxId.isNullOrBlank()) {
                        nextCursor = res.nextMaxId
                        moreAvailable = res.moreAvailable
                    }
                    if (combinedPosts.isNotEmpty()) break
                }
            }
        }

        // Last-resort: fetch visible DOM post shortcodes concurrently (max 3 in parallel)
        if (combinedPosts.isEmpty() && (resolvedUser == null || !resolvedUser.isPrivate || resolvedUser.isFollowedByViewer)) {
            val linksAndImgs = extractDomPostShortcodes(wv, targetLower).take(9)
            val fetchedPosts = fetchShortcodeInfosConcurrent(wv, linksAndImgs.map { it.first }, resolvedUser, targetLower)
            fetchedPosts.forEach { combinedPosts[it.id] = it }
        }

        // Only call web_profile_info if user is missing or counts are truly unknown (empty bio is valid!)
        if (resolvedUser == null || !resolvedUser.countsKnown) {
            val wpiRes = executeSameOriginFetchInternal(
                wv = wv,
                url = "$BASE_URL/api/v1/users/web_profile_info/?username=$targetLower",
                method = "GET",
                formBody = null,
                headers = mapOf("x-ig-app-id" to "936619743392459"),
                referer = "$BASE_URL/$targetLower/"
            )
            if (wpiRes.status in 200..299 && wpiRes.body.isNotBlank()) {
                val json = parseJsonBodySafe(wpiRes.body)
                val userObj = json?.optJSONObject("data")?.optJSONObject("user")
                if (userObj != null) {
                    val u = InstagramWebParser.parseGraphUser(userObj)
                    resolvedUser = mergeBetterUser(resolvedUser, u)
                    if (combinedPosts.isEmpty()) {
                        val edges = userObj.optJSONObject("edge_owner_to_timeline_media")?.optJSONArray("edges")
                        if (edges != null) {
                            for (i in 0 until edges.length()) {
                                val node = edges.optJSONObject(i)?.optJSONObject("node") ?: continue
                                InstagramWebParser.parseGraphNodePost(node, resolvedUser!!)?.let { combinedPosts[it.id] = it }
                            }
                            val pi = userObj.optJSONObject("edge_owner_to_timeline_media")?.optJSONObject("page_info")
                            val c = pi?.takeIf { !it.isNull("end_cursor") }?.optString("end_cursor")?.takeIf { it.isNotBlank() && it != "null" }
                            if (c != null) {
                                nextCursor = c
                                moreAvailable = pi.optBoolean("has_next_page", true)
                            }
                        }
                    }
                }
            }
        }

        val hasMorePosts = moreAvailable ||
            (combinedPosts.isNotEmpty() && resolvedUser != null && resolvedUser.countsKnown && resolvedUser.postCount > combinedPosts.size)
        scheduleIdleDestroy()
        ProfileCaptureResult(
            user = resolvedUser,
            posts = combinedPosts.values.toList(),
            nextMaxId = nextCursor,
            moreAvailable = hasMorePosts,
            error = if (resolvedUser == null) "Profile @$targetLower could not be loaded." else null
        )
    }

    private suspend fun fetchShortcodeInfosConcurrent(
        wv: WebView,
        codes: List<String>,
        fallbackOwner: InstagramUser?,
        refererUsername: String = ""
    ): List<InstagramPost> = coroutineScope {
        val sem = Semaphore(3)
        val referer = if (refererUsername.isNotBlank()) "$BASE_URL/$refererUsername/" else "$BASE_URL/"
        codes.mapNotNull { code -> shortcodeToMediaId(code) }
            .distinct()
            .map { mediaId ->
                async {
                    sem.withPermit {
                        val infoRes = executeSameOriginFetchInternal(
                            wv = wv,
                            url = "$BASE_URL/api/v1/media/$mediaId/info/",
                            method = "GET",
                            formBody = null,
                            headers = mapOf("x-ig-app-id" to "936619743392459"),
                            referer = referer
                        )
                        if (infoRes.status in 200..299 && infoRes.body.isNotBlank()) {
                            val json = parseJsonBodySafe(infoRes.body)
                            val first = json?.optJSONArray("items")?.optJSONObject(0)
                            first?.let { InstagramWebParser.parsePost(it, fallbackOwner) }
                        } else null
                    }
                }
            }
            .awaitAll()
            .filterNotNull()
    }

    suspend fun loadMoreProfilePosts(
        context: Context,
        session: InstagramSession,
        username: String,
        fallbackOwner: InstagramUser?,
        cursor: String?,
        existingIds: Set<String>
    ): ProfileCaptureResult = bridgeMutex.withLock {
        val targetLower = username.trim().removePrefix("@").lowercase(Locale.US)
        val wv = ensureWebView(context, session) ?: return@withLock ProfileCaptureResult(
            error = "Could not initialize Instagram Web engine."
        )

        val collectedNew = LinkedHashMap<String, InstagramPost>()
        var nextCursor: String? = null
        var moreAvailable = false

        // Strategy 1 (FAST ~300–600ms): Replay captured PolarisProfilePostsQuery template via Same-Origin fetch first!
        val tpl = profilePostsTemplate
        val curUrlNow = withContext(Dispatchers.Main) { runCatching { wv.url.orEmpty() }.getOrDefault("") }
        if (tpl != null && !cursor.isNullOrBlank() && !cursor.startsWith("scroll_") && curUrlNow.contains("instagram.com", ignoreCase = true)) {
            val patchedBody = patchFormBodyCursor(tpl.formBody, cursor)
            val fetchRes = executeSameOriginFetchInternal(
                wv = wv,
                url = tpl.url,
                method = "POST",
                formBody = patchedBody,
                headers = tpl.headers,
                referer = "$BASE_URL/$targetLower/"
            )
            if (fetchRes.status in 200..299 && fetchRes.body.isNotBlank()) {
                val json = parseJsonBodySafe(fetchRes.body)
                if (json != null) {
                    val page = InstagramWebParser.extractFeedPageFromJson(json, fallbackOwner)
                    page.items.forEach { p ->
                        if (p.id !in existingIds) collectedNew[p.id] = p
                    }
                    if (!page.nextMaxId.isNullOrBlank()) {
                        nextCursor = page.nextMaxId
                        moreAvailable = page.moreAvailable
                    }
                }
            }
        }

        // Strategy 2 (Fallback): Native scroll on the warm profile WebView
        if (collectedNew.isEmpty()) {
            if (currentPageKind != "profile:$targetLower") {
                clearCapturedPayloads()
                lastProfileScrollCount = 0
                navigateAndWait(
                    wv = wv,
                    url = "$BASE_URL/$targetLower/",
                    pageKind = "profile:$targetLower",
                    timeoutMs = 7_500L,
                    isSatisfied = {
                        extractFromPayloadsForProfile(snapshotPayloads(), targetLower, session.dsUserId).posts.isNotEmpty()
                    }
                )
            }

            for (attempt in 0 until 2) {
                val beforeSeq = captureSeq.get()
                scrollWebView(wv, lastProfileScrollCount + attempt)
                val deadline = System.currentTimeMillis() + 3_200L
                while (System.currentTimeMillis() < deadline) {
                    waitForCaptureSignal((deadline - System.currentTimeMillis()).coerceAtMost(350L))
                    val slice = snapshotPayloadsSince(beforeSeq)
                    if (slice.isNotEmpty()) {
                        delay(180L)
                        val pRes = extractFromPayloadsForProfile(snapshotPayloadsSince(beforeSeq), targetLower, session.dsUserId)
                        pRes.posts.forEach { p ->
                            if (p.id !in existingIds) collectedNew[p.id] = p
                        }
                        if (!pRes.nextMaxId.isNullOrBlank()) {
                            nextCursor = pRes.nextMaxId
                            moreAvailable = pRes.moreAvailable
                        }
                        if (collectedNew.isNotEmpty()) break
                    }
                }
                lastProfileScrollCount += 1
                if (collectedNew.isNotEmpty()) break
            }
        }

        // Strategy 3: Concurrent DOM shortcode fallback
        if (collectedNew.isEmpty()) {
            val linksAndImgs = extractDomPostShortcodes(wv, targetLower)
            val existingNumericIds = existingIds.map { it.substringBefore('_') }.toSet()
            val candidateCodes = linksAndImgs.map { it.first }.filter { code ->
                val mid = shortcodeToMediaId(code)
                mid != null && mid !in existingNumericIds
            }.take(9)
            fetchShortcodeInfosConcurrent(wv, candidateCodes, fallbackOwner, targetLower).forEach { post ->
                if (post.id !in existingIds) collectedNew[post.id] = post
            }
        }

        val hasMoreAfterPage = moreAvailable && !nextCursor.isNullOrBlank()
        scheduleIdleDestroy()
        ProfileCaptureResult(
            user = fallbackOwner,
            posts = collectedNew.values.toList(),
            nextMaxId = nextCursor,
            moreAvailable = hasMoreAfterPage
        )
    }

    suspend fun fetchProfileReels(
        context: Context,
        session: InstagramSession,
        username: String,
        fallbackOwner: InstagramUser?
    ): InstagramPagedResult<InstagramPost>? = bridgeMutex.withLock {
        val targetLower = username.trim().removePrefix("@").lowercase(Locale.US)
        val wv = ensureWebView(context, session) ?: return@withLock null
        clearCapturedPayloads()
        navigateAndWait(
            wv = wv,
            url = "$BASE_URL/$targetLower/reels/",
            pageKind = "reels:$targetLower",
            timeoutMs = 9_000L,
            isSatisfied = {
                snapshotPayloads().any { p ->
                    val lu = p.url.lowercase(Locale.US)
                    p.status in 200..299 && (lu.contains("/clips/user") || p.body.contains("xdt_api__v1__clips__user__connection_v2"))
                }
            }
        )
        val posts = LinkedHashMap<String, InstagramPost>()
        var nextCursor: String? = null
        var moreAvailable = false
        for (p in snapshotPayloads()) {
            if (p.status !in 200..299) continue
            val json = p.parsedJson ?: parseJsonBodySafe(p.body) ?: continue
            val itemsArr = json.optJSONArray("items")
            if (itemsArr != null) {
                for (i in 0 until itemsArr.length()) {
                    val entry = itemsArr.optJSONObject(i) ?: continue
                    val media = entry.optJSONObject("media") ?: entry
                    InstagramWebParser.parsePost(media, fallbackOwner)?.let { post ->
                        val tagged = if (post.productType.isBlank()) post.copy(productType = "clips") else post
                        posts[tagged.id] = tagged
                    }
                }
                val pi = json.optJSONObject("paging_info")
                val c = pi?.takeIf { !it.isNull("max_id") }?.optString("max_id")?.takeIf { it.isNotBlank() && it != "null" }
                if (c != null) {
                    nextCursor = c
                    moreAvailable = pi.optBoolean("more_available", true)
                }
            } else {
                val page = InstagramWebParser.extractFeedPageFromJson(json, fallbackOwner)
                page.items.forEach { posts[it.id] = it }
                if (!page.nextMaxId.isNullOrBlank()) {
                    nextCursor = page.nextMaxId
                    moreAvailable = page.moreAvailable
                }
            }
        }
        scheduleIdleDestroy()
        if (posts.isEmpty()) null else InstagramPagedResult(
            items = posts.values.toList(),
            nextMaxId = nextCursor,
            moreAvailable = moreAvailable && !nextCursor.isNullOrBlank()
        )
    }

    suspend fun sameOriginFetch(
        context: Context,
        session: InstagramSession,
        url: String,
        method: String = "GET",
        formBody: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        referer: String = "",
        fastOriginOnly: Boolean = false
    ): SameOriginFetchResult = bridgeMutex.withLock {
        val wv = ensureWebView(context, session) ?: return@withLock SameOriginFetchResult(0, url, "", "WebView unavailable")
        val curUrl = withContext(Dispatchers.Main) { runCatching { wv.url.orEmpty() }.getOrDefault("") }
        if (!curUrl.contains("instagram.com", ignoreCase = true)) {
            if (fastOriginOnly) {
                val navStart = System.currentTimeMillis()
                currentPageFinishedAtMs = 0L
                withContext(Dispatchers.Main) {
                    currentPageKind = "home"
                    wv.evaluateJavascript(SPY_INSTALL_JS, null)
                    wv.loadUrl("$BASE_URL/")
                }
                val deadline = navStart + 2_800L
                while (System.currentTimeMillis() < deadline) {
                    delay(80L)
                    val loadedUrl = withContext(Dispatchers.Main) { runCatching { wv.url.orEmpty() }.getOrDefault("") }
                    if (loadedUrl.contains("instagram.com", ignoreCase = true) && currentPageFinishedAtMs > 0L) {
                        break
                    }
                    if (loadedUrl.contains("/accounts/login", ignoreCase = true) ||
                        loadedUrl.contains("/challenge", ignoreCase = true) ||
                        loadedUrl.contains("/checkpoint", ignoreCase = true)
                    ) {
                        break
                    }
                }
            } else {
                navigateAndWait(
                    wv = wv,
                    url = "$BASE_URL/",
                    pageKind = "home",
                    timeoutMs = 6_500L,
                    isSatisfied = { snapshotPayloadCount() > 0 }
                )
            }
        }
        val result = executeSameOriginFetchInternal(wv, url, method, formBody, extraHeaders, referer)
        scheduleIdleDestroy()
        result
    }

    private suspend fun executeSameOriginFetchInternal(
        wv: WebView,
        url: String,
        method: String,
        formBody: String?,
        headers: Map<String, String>,
        referer: String = ""
    ): SameOriginFetchResult = suspendCancellableCoroutine { cont ->
        val reqId = "ig_f_${fetchCounter.getAndIncrement()}"
        val timeoutRunnable = Runnable {
            val cb = pendingFetches.remove(reqId)
            cb?.invoke(SameOriginFetchResult(0, url, "", "Timeout"))
        }
        pendingFetches[reqId] = { res ->
            mainHandler.removeCallbacks(timeoutRunnable)
            if (cont.isActive) cont.resume(res)
        }
        cont.invokeOnCancellation {
            mainHandler.removeCallbacks(timeoutRunnable)
            pendingFetches.remove(reqId)
        }
        mainHandler.postDelayed(timeoutRunnable, 7_000L)

        val headersJsonObj = JSONObject()
        lastCapturedHeaders.forEach { (k, v) ->
            if (k != "x-fb-friendly-name" && k != "x-csrftoken" && v.isNotBlank()) headersJsonObj.put(k, v)
        }
        headers.forEach { (k, v) ->
            if (v.isNotBlank()) headersJsonObj.put(k.lowercase(Locale.US), v)
        }
        if (!headersJsonObj.has("x-ig-app-id")) headersJsonObj.put("x-ig-app-id", "936619743392459")
        if (!headersJsonObj.has("x-asbd-id")) headersJsonObj.put("x-asbd-id", "129477")
        if (!headersJsonObj.has("x-requested-with")) headersJsonObj.put("x-requested-with", "XMLHttpRequest")
        if (method.equals("POST", true) && !headersJsonObj.has("content-type")) {
            headersJsonObj.put("content-type", "application/x-www-form-urlencoded")
        }

        val jsUrl = JSONObject.quote(url)
        val jsMethod = JSONObject.quote(method.uppercase(Locale.US))
        val jsBody = if (formBody != null) JSONObject.quote(formBody) else if (method.equals("POST", true)) "\"\"" else "null"
        val jsHeaders = headersJsonObj.toString()
        val jsReferer = if (referer.startsWith(BASE_URL, ignoreCase = true)) JSONObject.quote(referer) else "null"

        val js = """
            (function() {
              try {
                var h = $jsHeaders;
                if (window.__igCapturedHeaders) {
                  Object.keys(window.__igCapturedHeaders).forEach(function(k) {
                    if (!h[k] && k !== 'x-fb-friendly-name' && k !== 'x-csrftoken') h[k] = window.__igCapturedHeaders[k];
                  });
                }
                // Always prioritize the LIVE csrftoken cookie so POST actions (save/unsave) never hit stale 403 CSRF mismatches
                var m = document.cookie.match(/(?:^|;\s*)csrftoken=([^;]+)/);
                if (m && m[1]) {
                  h['x-csrftoken'] = decodeURIComponent(m[1]);
                } else if (window.__igCapturedHeaders && window.__igCapturedHeaders['x-csrftoken']) {
                  h['x-csrftoken'] = window.__igCapturedHeaders['x-csrftoken'];
                }
                var opts = { method: $jsMethod, credentials: 'include', headers: h };
                var ref = $jsReferer;
                if (ref !== null) opts.referrer = ref;
                var b = $jsBody;
                if (b !== null && $jsMethod === 'POST') opts.body = b;
                fetch($jsUrl, opts).then(function(r) {
                  r.text().then(function(t) {
                    window.$JS_BRIDGE_NAME.onFetchResult('$reqId', r.status, r.url || $jsUrl, t || '', '');
                  }).catch(function(e) {
                    window.$JS_BRIDGE_NAME.onFetchResult('$reqId', r.status, r.url || $jsUrl, '', String(e));
                  });
                }).catch(function(e) {
                  window.$JS_BRIDGE_NAME.onFetchResult('$reqId', 0, $jsUrl, '', String(e));
                });
              } catch (e) {
                window.$JS_BRIDGE_NAME.onFetchResult('$reqId', 0, $jsUrl, '', String(e));
              }
            })();
        """.trimIndent()

        mainHandler.post {
            wv.evaluateJavascript(js, null)
        }
    }

    private suspend fun extractDomPostShortcodes(
        wv: WebView,
        username: String
    ): List<Pair<String, String>> = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val u = JSONObject.quote(username.lowercase(Locale.US))
            val js = """
                (function() {
                  var target = $u;
                  var out = [];
                  var seen = {};
                  var mainRoot = document.querySelector('main') || document;
                  var links = mainRoot.querySelectorAll('a[href*="/p/"], a[href*="/reel/"]');
                  for (var i = 0; i < links.length; i++) {
                    var href = (links[i].getAttribute('href') || '').toLowerCase();
                    if (target && href.indexOf('/') === 0 && href.indexOf('/p/') !== 0 && href.indexOf('/reel/') !== 0 && href.indexOf('/' + target + '/') !== 0) {
                      continue;
                    }
                    var rawHref = links[i].getAttribute('href') || '';
                    var m = rawHref.match(/\/(?:p|reel)\/([A-Za-z0-9_-]{5,20})/);
                    if (!m || !m[1] || seen[m[1]]) continue;
                    seen[m[1]] = true;
                    var img = links[i].querySelector('img');
                    var src = img ? (img.getAttribute('src') || '') : '';
                    out.push(m[1] + '|' + src);
                  }
                  return out.join('\n');
                })();
            """.trimIndent()
            wv.evaluateJavascript(js) { raw ->
                val decoded = decodeJsString(raw)
                val list = decoded.lineSequence()
                    .mapNotNull { line ->
                        val parts = line.split('|', limit = 2)
                        val code = parts.getOrNull(0)?.trim().orEmpty()
                        if (code.length >= 5) code to parts.getOrNull(1).orEmpty() else null
                    }
                    .toList()
                if (cont.isActive) cont.resume(list)
            }
        }
    }

    private fun patchFormBodyCursor(formBody: String, newCursor: String): String {
        val parts = formBody.split('&').map { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) return@map pair
            val k = pair.substring(0, idx)
            val v = pair.substring(idx + 1)
            when (k) {
                "variables" -> {
                    val decoded = runCatching { java.net.URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
                    val obj = runCatching { JSONObject(decoded) }.getOrNull()
                    if (obj != null) {
                        obj.put("after", newCursor)
                        "variables=" + java.net.URLEncoder.encode(obj.toString(), "UTF-8")
                    } else pair
                }
                "max_id" -> "max_id=" + java.net.URLEncoder.encode(newCursor, "UTF-8")
                else -> pair
            }
        }
        val joined = parts.joinToString("&")
        return if (!joined.contains("max_id=") && !joined.contains("variables=")) {
            "$joined&max_id=${java.net.URLEncoder.encode(newCursor, "UTF-8")}"
        } else {
            joined
        }
    }

    private fun shortcodeToMediaId(shortcode: String): String? {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        var id = java.math.BigInteger.ZERO
        val base = java.math.BigInteger.valueOf(64)
        for (ch in shortcode) {
            val idx = alphabet.indexOf(ch)
            if (idx < 0) return null
            id = id.multiply(base).add(java.math.BigInteger.valueOf(idx.toLong()))
        }
        return if (id > java.math.BigInteger.ZERO) id.toString() else null
    }

    private fun hydrateSaveTemplatesFromDiskIfNeeded(context: Context, dsUserId: String) {
        if (dsUserId.isBlank()) return
        if (saveTplLoadedFromDisk && saveTplUserId == dsUserId) return
        saveTplUserId = dsUserId
        saveTplLoadedFromDisk = true
        saveActionTemplate = null
        unsaveActionTemplate = null
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(SAVE_TPL_PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getString("user_id", "") != dsUserId) return
            val now = System.currentTimeMillis()
            readTemplateFromPrefs(prefs, "save_tpl", true, now)?.let { saveActionTemplate = it }
            readTemplateFromPrefs(prefs, "unsave_tpl", false, now)?.let { unsaveActionTemplate = it }
        }
    }

    private fun readTemplateFromPrefs(
        prefs: android.content.SharedPreferences,
        key: String,
        isSaveAction: Boolean,
        nowMs: Long
    ): CapturedSaveTemplate? {
        val raw = prefs.getString(key, null)?.takeIf { it.isNotBlank() } ?: return null
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val capturedAt = obj.optLong("capturedAtMs", 0L)
        if (capturedAt <= 0L || nowMs - capturedAt > SAVE_TPL_TTL_MS) return null
        val urlTpl = obj.optString("urlTemplate")
        if (urlTpl.isBlank()) return null
        val headersMap = linkedMapOf<String, String>()
        obj.optJSONObject("headers")?.let { hObj ->
            val keys = hObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = hObj.optString(k)
                if (v.isNotBlank()) headersMap[k] = v
            }
        }
        return CapturedSaveTemplate(
            kind = obj.optString("kind", "REST"),
            isSaveAction = isSaveAction,
            urlTemplate = urlTpl,
            friendlyName = obj.optString("friendlyName"),
            formBodyTemplate = obj.optString("formBodyTemplate"),
            contentType = obj.optString("contentType"),
            headers = headersMap,
            capturedAtMs = capturedAt
        )
    }

    private fun persistSaveTemplate(dsUserId: String, template: CapturedSaveTemplate) {
        val ctx = InstagramSessionStore.getAppContext() ?: return
        if (dsUserId.isBlank()) return
        runCatching {
            val prefs = ctx.getSharedPreferences(SAVE_TPL_PREFS_NAME, Context.MODE_PRIVATE)
            val obj = JSONObject().apply {
                put("kind", template.kind)
                put("urlTemplate", template.urlTemplate)
                put("friendlyName", template.friendlyName)
                put("formBodyTemplate", template.formBodyTemplate)
                put("contentType", template.contentType)
                put("capturedAtMs", template.capturedAtMs)
                put("headers", JSONObject(template.headers))
            }
            val key = if (template.isSaveAction) "save_tpl" else "unsave_tpl"
            prefs.edit()
                .putString("user_id", dsUserId)
                .putString(key, obj.toString())
                .apply()
        }
    }

    fun getCachedSaveTemplate(
        context: Context,
        dsUserId: String,
        shouldSave: Boolean
    ): CapturedSaveTemplate? {
        hydrateSaveTemplatesFromDiskIfNeeded(context, dsUserId)
        return if (shouldSave) saveActionTemplate else unsaveActionTemplate
    }

    fun invalidateSaveTemplate(context: Context, dsUserId: String, shouldSave: Boolean) {
        if (shouldSave) saveActionTemplate = null else unsaveActionTemplate = null
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(SAVE_TPL_PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getString("user_id", "") == dsUserId) {
                val key = if (shouldSave) "save_tpl" else "unsave_tpl"
                prefs.edit().remove(key).apply()
            }
        }
    }

    @Volatile
    private var preferredSaveMode: String = ""

    fun getPreferredSaveMode(context: Context, dsUserId: String): String {
        if (dsUserId.isBlank()) return ""
        hydrateSaveTemplatesFromDiskIfNeeded(context, dsUserId)
        if (preferredSaveMode.isNotBlank() && saveTplUserId == dsUserId) return preferredSaveMode
        return runCatching {
            val prefs = context.applicationContext.getSharedPreferences(SAVE_TPL_PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getString("user_id", "") == dsUserId) {
                prefs.getString("save_mode", "").orEmpty().also { preferredSaveMode = it }
            } else ""
        }.getOrDefault("")
    }

    fun rememberPreferredSaveMode(context: Context, dsUserId: String, mode: String) {
        if (dsUserId.isBlank() || mode.isBlank()) return
        preferredSaveMode = mode
        saveTplUserId = dsUserId
        runCatching {
            context.applicationContext.getSharedPreferences(SAVE_TPL_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString("user_id", dsUserId)
                .putString("save_mode", mode)
                .apply()
        }
    }

    fun clearAllSaveTemplates(context: Context? = InstagramSessionStore.getAppContext()) {
        saveActionTemplate = null
        unsaveActionTemplate = null
        preferredSaveMode = ""
        saveTplUserId = ""
        saveTplLoadedFromDisk = false
        if (context != null) {
            runCatching {
                context.applicationContext.getSharedPreferences(SAVE_TPL_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .apply()
            }
        }
    }

    fun buildSaveReplayRequest(
        template: CapturedSaveTemplate,
        numericId: String,
        ownerId: String,
        session: InstagramSession
    ): SaveReplayRequest {
        val compositeId = if (ownerId.isNotBlank() && ownerId.all { it.isDigit() }) "${numericId}_${ownerId}" else numericId
        val url = template.urlTemplate
            .replace("{ID_WITH_OWNER}", compositeId)
            .replace("{ID}", numericId)
        val extraHeaders = linkedMapOf<String, String>()
        template.headers.forEach { (k, v) ->
            val lk = k.lowercase(Locale.US)
            if (lk != "x-csrftoken" && lk != "x-fb-friendly-name" && v.isNotBlank()) {
                extraHeaders[lk] = v
            }
        }
        if (template.kind == "GRAPHQL" && template.friendlyName.isNotBlank()) {
            extraHeaders["x-fb-friendly-name"] = template.friendlyName
        }
        if (template.contentType.isNotBlank()) {
            extraHeaders["content-type"] = template.contentType
        }
        val liveLsd = lastCapturedHeaders["x-fb-lsd"].orEmpty().ifBlank { session.lsdToken }
        val liveDtsg = session.fbDtsg
        val formBody = if (template.formBodyTemplate.isBlank()) {
            ""
        } else {
            val parts = template.formBodyTemplate.split('&').map { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) return@map pair
                val k = pair.substring(0, idx)
                val v = pair.substring(idx + 1)
                when (k) {
                    "variables" -> {
                        val decoded = runCatching { java.net.URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
                        val patched = decoded
                            .replace("\"{ID_NUM}\"", numericId)
                            .replace("{ID_WITH_OWNER}", compositeId)
                            .replace("{ID}", numericId)
                        "variables=" + java.net.URLEncoder.encode(patched, "UTF-8")
                    }
                    "fb_dtsg" -> {
                        if (liveDtsg.isNotBlank()) "fb_dtsg=" + java.net.URLEncoder.encode(liveDtsg, "UTF-8") else pair
                    }
                    "lsd" -> {
                        if (liveLsd.isNotBlank()) "lsd=" + java.net.URLEncoder.encode(liveLsd, "UTF-8") else pair
                    }
                    else -> {
                        val decoded = runCatching { java.net.URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
                        val patched = decoded
                            .replace("{ID_WITH_OWNER}", compositeId)
                            .replace("{ID}", numericId)
                        if (patched != decoded) "$k=" + java.net.URLEncoder.encode(patched, "UTF-8") else pair
                    }
                }
            }
            parts.joinToString("&")
        }
        return SaveReplayRequest(
            url = url,
            formBody = formBody,
            extraHeaders = extraHeaders,
            kind = template.kind
        )
    }

    private fun extractFormParam(formBody: String, targetKey: String): String {
        if (formBody.isBlank()) return ""
        for (pair in formBody.split('&')) {
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            if (pair.substring(0, idx) == targetKey) {
                val raw = pair.substring(idx + 1)
                return runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
            }
        }
        return ""
    }

    private fun replaceTargetIdInJson(node: Any?, targetPk: String, targetComposite: String): Any? {
        return when (node) {
            is JSONObject -> {
                val keys = node.keys()
                val updated = JSONObject()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = node.opt(k)
                    updated.put(k, replaceTargetIdInJson(v, targetPk, targetComposite))
                }
                updated
            }
            is org.json.JSONArray -> {
                val arr = org.json.JSONArray()
                for (i in 0 until node.length()) {
                    arr.put(replaceTargetIdInJson(node.opt(i), targetPk, targetComposite))
                }
                arr
            }
            is String -> {
                when {
                    targetComposite.isNotBlank() && node == targetComposite -> "{ID_WITH_OWNER}"
                    targetPk.length >= 10 && node == targetPk -> "{ID}"
                    targetPk.length >= 10 && node.startsWith("${targetPk}_") -> "{ID_WITH_OWNER}"
                    else -> node
                }
            }
            is Number -> {
                if (targetPk.length >= 10 && node.toString() == targetPk) "{ID_NUM}" else node
            }
            else -> node
        }
    }

    private fun isSaveResponseJsonAcceptable(status: Int, body: String): Boolean {
        if (status !in 200..299) return false
        var norm = body.trim()
        if (norm.startsWith("for (;;);")) norm = norm.removePrefix("for (;;);").trim()
        if (!norm.startsWith("{")) return false
        val json = runCatching { JSONObject(norm) }.getOrNull() ?: return false
        val st = json.optString("status").trim().lowercase(Locale.US)
        if (st == "fail" || json.optBoolean("require_login", false) || json.optBoolean("spam", false)) return false
        val errs = json.optJSONArray("errors")
        if (errs != null && errs.length() > 0 && json.optJSONObject("data") == null) return false
        val msg = json.optString("message").lowercase(Locale.US)
        if (msg.contains("error") || msg.contains("fail") || msg.contains("not found") || msg.contains("login_required")) return false
        return true
    }

    private fun classifySavePayload(url: String, reqBody: String, friendlyName: String): Boolean? {
        val lowerUrl = url.lowercase(Locale.US)
        val restMatch = REST_SAVE_PATH_REGEX.find(url)
        if (restMatch != null) {
            return restMatch.groupValues.getOrNull(3)?.contains("unsave", ignoreCase = true) != true
        }
        if (lowerUrl.contains("/api/graphql") || lowerUrl.contains("/graphql/query")) {
            val effectiveFn = friendlyName.ifBlank { extractFormParam(reqBody, "fb_api_req_friendly_name") }
                .lowercase(Locale.US)
            val isUnrelated = (effectiveFn.contains("savedposts") ||
                effectiveFn.contains("saved_posts") ||
                effectiveFn.contains("collection") ||
                effectiveFn.contains("feed") ||
                effectiveFn.contains("profile") ||
                effectiveFn.contains("timeline")) &&
                !effectiveFn.contains("mutation")
            if (isUnrelated) return null
            return when {
                effectiveFn.contains("unsave") -> false
                effectiveFn.contains("savemedia") || effectiveFn.contains("save_media") ||
                    (effectiveFn.contains("save") && effectiveFn.contains("mutation")) -> true
                else -> null
            }
        }
        return null
    }

    private fun captureSaveTemplateIfMatch(
        url: String,
        status: Int,
        body: String,
        reqBody: String,
        friendlyName: String,
        headers: Map<String, String>
    ) {
        val actionIsSave = classifySavePayload(url, reqBody, friendlyName) ?: return
        if (!isSaveResponseJsonAcceptable(status, body)) return
        val dsUserId = InstagramSessionStore.session.value.dsUserId
        if (dsUserId.isBlank()) return

        val filteredHeaders = linkedMapOf<String, String>()
        headers.forEach { (k, v) ->
            val lk = k.lowercase(Locale.US)
            if (lk != "x-csrftoken" && lk != "x-fb-friendly-name" && v.isNotBlank()) {
                filteredHeaders[lk] = v
            }
        }

        val restMatch = REST_SAVE_PATH_REGEX.find(url)
        if (restMatch != null) {
            val prefix = restMatch.groupValues[1]
            val matchedId = restMatch.groupValues[2]
            val suffix = restMatch.groupValues[3]
            val placeholder = if (matchedId.contains('_')) "{ID_WITH_OWNER}" else "{ID}"
            val fullUrlTpl = url.replaceRange(restMatch.range, "$prefix$placeholder$suffix")
            val contentType = if (reqBody.isBlank()) "application/x-www-form-urlencoded" else "application/x-www-form-urlencoded"
            val tpl = CapturedSaveTemplate(
                kind = "REST",
                isSaveAction = actionIsSave,
                urlTemplate = fullUrlTpl,
                friendlyName = "",
                formBodyTemplate = reqBody,
                contentType = contentType,
                headers = filteredHeaders
            )
            val oppositeAction = !actionIsSave
            val oppSuffix = if (oppositeAction) suffix.replace("unsave", "save", ignoreCase = true) else suffix.replace("/save", "/unsave", ignoreCase = true)
            val oppTpl = tpl.copy(
                isSaveAction = oppositeAction,
                urlTemplate = url.replaceRange(restMatch.range, "$prefix$placeholder$oppSuffix")
            )
            saveTplUserId = dsUserId
            saveTplLoadedFromDisk = true
            if (actionIsSave) {
                saveActionTemplate = tpl
                unsaveActionTemplate = oppTpl
            } else {
                unsaveActionTemplate = tpl
                saveActionTemplate = oppTpl
            }
            persistSaveTemplate(dsUserId, tpl)
            persistSaveTemplate(dsUserId, oppTpl)
            return
        }

        // GraphQL mutation capture
        val targetPk = activeLearnMediaId.substringBefore('_').trim()
        val targetComposite = when {
            activeLearnMediaId.contains('_') -> activeLearnMediaId.trim()
            targetPk.isNotBlank() && activeLearnOwnerId.isNotBlank() -> "${targetPk}_${activeLearnOwnerId}"
            else -> ""
        }
        val effectiveFn = friendlyName.ifBlank { extractFormParam(reqBody, "fb_api_req_friendly_name") }
        val patchedBody = if (reqBody.isNotBlank() && targetPk.length >= 10) {
            reqBody.split('&').joinToString("&") { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) return@joinToString pair
                val k = pair.substring(0, idx)
                val v = pair.substring(idx + 1)
                if (k == "variables") {
                    val decoded = runCatching { java.net.URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
                    val parsed = runCatching { JSONObject(decoded) }.getOrNull()
                    if (parsed != null) {
                        val replaced = replaceTargetIdInJson(parsed, targetPk, targetComposite)
                        "variables=" + java.net.URLEncoder.encode(replaced.toString(), "UTF-8")
                    } else pair
                } else {
                    pair
                }
            }
        } else {
            ""
        }
        // Only persist GraphQL template when we actually parameterized the media ID safely
        if (patchedBody.contains("{ID")) {
            val tpl = CapturedSaveTemplate(
                kind = "GRAPHQL",
                isSaveAction = actionIsSave,
                urlTemplate = url.ifBlank { "$BASE_URL/api/graphql" },
                friendlyName = effectiveFn,
                formBodyTemplate = patchedBody,
                contentType = "application/x-www-form-urlencoded",
                headers = filteredHeaders
            )
            saveTplUserId = dsUserId
            saveTplLoadedFromDisk = true
            if (actionIsSave) saveActionTemplate = tpl else unsaveActionTemplate = tpl
            persistSaveTemplate(dsUserId, tpl)
        }
    }

    private suspend fun evalJsJson(wv: WebView, script: String): JSONObject? = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            wv.evaluateJavascript(script) { raw ->
                if (!cont.isActive) return@evaluateJavascript
                val decoded = decodeJsString(raw)
                cont.resume(runCatching { JSONObject(decoded) }.getOrNull())
            }
        }
    }

    private fun bookmarkProbeScript(doClick: Boolean): String {
        val clickFlag = if (doClick) "true" else "false"
        return """
            (function() {
              try {
                var root = document.querySelector('article') || document.querySelector('main') || document;
                var svgs = Array.prototype.slice.call(root.querySelectorAll('svg'));
                var saveWords = ['save', 'bookmark', 'حفظ', 'enregistrer', 'guardar', 'speichern', 'kaydet', 'salvar', 'salva', 'сохранить'];
                var removeWords = ['remove', 'unsave', 'saved', 'إزالة', 'ازالة', 'محفوظ', 'إلغاء الحفظ', 'supprimer', 'enregistré', 'quitar', 'guardado', 'entfernen', 'kaldır', 'remover', 'salvo', 'rimuovi', 'удалить'];
                var candidates = [];
                for (var i = 0; i < svgs.length; i++) {
                  var svg = svgs[i];
                  var rect = svg.getBoundingClientRect();
                  if (!rect || rect.width < 12 || rect.height < 12 || rect.width > 48 || rect.height > 48) continue;
                  var aria = String(svg.getAttribute('aria-label') || '').trim();
                  var parentBtn = svg.closest('button, [role="button"], div[tabindex="0"]') || svg.parentElement;
                  var btnAria = parentBtn ? String(parentBtn.getAttribute('aria-label') || '').trim() : '';
                  var label = (aria + ' ' + btnAria).toLowerCase();

                  var poly = svg.querySelector('polygon');
                  var path = svg.querySelector('path');
                  var polyPoints = poly ? String(poly.getAttribute('points') || '').replace(/\s+/g, ' ').trim() : '';
                  var pathD = path ? String(path.getAttribute('d') || '').trim() : '';
                  var isHollowGeom = polyPoints.indexOf('20 21 12 13.44 4 21') === 0 || (poly && polyPoints.indexOf('13.44') >= 0 && String(poly.getAttribute('fill') || 'none').toLowerCase() === 'none');
                  var isFilledGeom = (pathD.indexOf('M20 22a') === 0) || (poly && polyPoints.indexOf('13.44') >= 0 && String(poly.getAttribute('fill') || '').toLowerCase() !== 'none');

                  var hasRemoveWord = removeWords.some(function(w) { return label.indexOf(w) >= 0; });
                  var hasSaveWord = saveWords.some(function(w) { return label.indexOf(w) >= 0; });
                  if (!isHollowGeom && !isFilledGeom && !hasRemoveWord && !hasSaveWord) continue;
                  if (label.indexOf('collection') >= 0 && !isHollowGeom && !isFilledGeom) continue;

                  var state = 'unknown';
                  if (hasRemoveWord) state = 'saved';
                  else if (hasSaveWord) state = 'unsaved';
                  else if (isFilledGeom) state = 'saved';
                  else if (isHollowGeom) state = 'unsaved';

                  candidates.push({
                    btn: parentBtn,
                    state: state,
                    top: rect.top,
                    right: rect.right,
                    score: (isHollowGeom || isFilledGeom ? 10 : 0) + (hasRemoveWord || hasSaveWord ? 5 : 0)
                  });
                }
                if (candidates.length === 0) {
                  return JSON.stringify({ found: false, url: location.href });
                }
                candidates.sort(function(a, b) {
                  if (b.score !== a.score) return b.score - a.score;
                  return a.top - b.top;
                });
                var best = candidates[0];
                var clicked = false;
                if ($clickFlag && best.btn) {
                  best.btn.scrollIntoView({ block: 'center' });
                  best.btn.click();
                  clicked = true;
                }
                return JSON.stringify({
                  found: true,
                  state: best.state,
                  clicked: clicked,
                  url: location.href
                });
              } catch (e) {
                return JSON.stringify({ found: false, error: String(e) });
              }
            })();
        """.trimIndent()
    }

    suspend fun learnAndToggleSaveViaDom(
        context: Context,
        session: InstagramSession,
        numericId: String,
        ownerId: String,
        shortcode: String,
        shouldSave: Boolean
    ): SaveLearnResult = bridgeMutex.withLock {
        val cleanCode = shortcode.trim()
        if (cleanCode.isBlank()) {
            return@withLock SaveLearnResult(diagnostic = "DOM:no_shortcode")
        }
        val wv = ensureWebView(context, session)
            ?: return@withLock SaveLearnResult(diagnostic = "DOM:webview_unavailable")

        activeLearnMediaId = if (ownerId.isNotBlank()) "${numericId}_${ownerId}" else numericId
        activeLearnOwnerId = ownerId
        activeLearnTargetSave = shouldSave
        try {
            val postUrl = "$BASE_URL/p/$cleanCode/"
            val navStartedAt = System.currentTimeMillis()
            currentPageFinishedAtMs = 0L
            withContext(Dispatchers.Main) {
                currentPageKind = "save_post:$cleanCode"
                wv.evaluateJavascript(SPY_INSTALL_JS, null)
                wv.loadUrl(postUrl)
            }

            val loadDeadline = navStartedAt + 8_500L
            var probeObj: JSONObject? = null
            var injectedAgain = false
            while (System.currentTimeMillis() < loadDeadline) {
                delay(120L)
                val curUrl = withContext(Dispatchers.Main) { runCatching { wv.url.orEmpty() }.getOrDefault("") }
                if (curUrl.contains("/accounts/login", ignoreCase = true)) {
                    return@withLock SaveLearnResult(authRequired = true, diagnostic = "DOM:login_redirect")
                }
                if (curUrl.contains("/challenge", ignoreCase = true) || curUrl.contains("/checkpoint", ignoreCase = true)) {
                    return@withLock SaveLearnResult(challengeUrl = curUrl, diagnostic = "DOM:challenge_redirect")
                }
                if (!injectedAgain && System.currentTimeMillis() - navStartedAt > 300L) {
                    injectedAgain = true
                    withContext(Dispatchers.Main) { wv.evaluateJavascript(SPY_INSTALL_JS, null) }
                }
                val candidate = evalJsJson(wv, bookmarkProbeScript(doClick = false))
                if (candidate?.optBoolean("found", false) == true) {
                    probeObj = candidate
                    break
                }
            }

            if (probeObj == null) {
                return@withLock SaveLearnResult(diagnostic = "DOM:button_not_found")
            }

            val initialState = probeObj.optString("state", "unknown")
            val desiredState = if (shouldSave) "saved" else "unsaved"
            if (initialState == desiredState) {
                return@withLock SaveLearnResult(
                    succeeded = true,
                    alreadyInDesiredState = true,
                    diagnostic = "DOM:already_$desiredState"
                )
            }

            // Re-ensure spy is installed right before clicking so we capture the real outgoing request
            withContext(Dispatchers.Main) { wv.evaluateJavascript(SPY_INSTALL_JS, null) }
            val beforeClickSeq = captureSeq.get()
            val clickObj = evalJsJson(wv, bookmarkProbeScript(doClick = true))
            if (clickObj?.optBoolean("clicked", false) != true) {
                return@withLock SaveLearnResult(diagnostic = "DOM:click_failed")
            }

            val waitDeadline = System.currentTimeMillis() + 4_500L
            var capturedSave: CapturedPayload? = null
            while (System.currentTimeMillis() < waitDeadline) {
                val remaining = (waitDeadline - System.currentTimeMillis()).coerceAtMost(100L)
                if (remaining > 0L) waitForCaptureSignal(remaining)
                val newer = snapshotPayloadsSince(beforeClickSeq)
                capturedSave = newer.lastOrNull { payload ->
                    classifySavePayload(payload.url, payload.requestBody, payload.friendlyName) == shouldSave
                } ?: newer.lastOrNull { payload ->
                    classifySavePayload(payload.url, payload.requestBody, payload.friendlyName) != null
                }
                if (capturedSave != null) break
            }

            if (capturedSave != null) {
                val st = capturedSave.status
                val snippet = capturedSave.body.replace(Regex("\\s+"), " ").take(80)
                if (st == 429) {
                    return@withLock SaveLearnResult(
                        rateLimited = true,
                        capturedStatus = st,
                        capturedUrl = capturedSave.url,
                        capturedBodySnippet = snippet,
                        diagnostic = "DOM:429"
                    )
                }
                if (st == 401 || st == 403 || capturedSave.body.contains("login_required", ignoreCase = true)) {
                    return@withLock SaveLearnResult(
                        authRequired = true,
                        capturedStatus = st,
                        capturedUrl = capturedSave.url,
                        capturedBodySnippet = snippet,
                        diagnostic = "DOM:$st"
                    )
                }
                if (capturedSave.body.contains("challenge_required", ignoreCase = true) ||
                    capturedSave.body.contains("checkpoint_required", ignoreCase = true)
                ) {
                    return@withLock SaveLearnResult(
                        challengeUrl = "$BASE_URL/challenge/",
                        capturedStatus = st,
                        capturedUrl = capturedSave.url,
                        capturedBodySnippet = snippet,
                        diagnostic = "DOM:challenge"
                    )
                }
                val jsonAccepted = isSaveResponseJsonAcceptable(st, capturedSave.body)
                if (jsonAccepted) {
                    return@withLock SaveLearnResult(
                        succeeded = true,
                        capturedStatus = st,
                        capturedUrl = capturedSave.url,
                        capturedBodySnippet = snippet,
                        diagnostic = "DOM:$st(ok)"
                    )
                }
                val afterProbe = evalJsJson(wv, bookmarkProbeScript(doClick = false))
                val afterState = afterProbe?.optString("state", "unknown").orEmpty()
                val accepted = st in 200..299 && afterState == desiredState
                return@withLock SaveLearnResult(
                    succeeded = accepted,
                    capturedStatus = st,
                    capturedUrl = capturedSave.url,
                    capturedBodySnippet = snippet,
                    diagnostic = "DOM:$st${if (afterState == desiredState) "(ok)" else ""}"
                )
            }

            val afterProbe = evalJsJson(wv, bookmarkProbeScript(doClick = false))
            val afterState = afterProbe?.optString("state", "unknown").orEmpty()

            if (afterState == desiredState) {
                return@withLock SaveLearnResult(
                    succeeded = true,
                    diagnostic = "DOM:flipped_no_capture"
                )
            }
            SaveLearnResult(diagnostic = "DOM:no_capture_state_$afterState")
        } finally {
            activeLearnMediaId = ""
            activeLearnOwnerId = ""
            activeLearnTargetSave = null
            scheduleIdleDestroy()
        }
    }
}
