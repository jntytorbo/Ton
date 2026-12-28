package com.example.network

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.webkit.CookieManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.net.URLDecoder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore (AES-256-GCM) encrypted storage for Instagram web session cookies.
 * Optionally supports zero-knowledge client-side encrypted export/restore for Supabase sync.
 */
object InstagramSessionStore {
    private const val PREFS_NAME = "ig_encrypted_session_prefs"
    private const val KEY_PAYLOAD = "encrypted_session_v1"
    private const val KEY_ACCOUNTS_PAYLOAD = "encrypted_accounts_v2"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "goony_ig_session_aes_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    private val INSTAGRAM_COOKIE_URLS = listOf(
        "https://www.instagram.com/",
        "https://instagram.com/",
        "https://m.instagram.com/",
        "https://i.instagram.com/",
        "https://www.instagram.com/accounts/login/"
    )

    private val _session = MutableStateFlow(InstagramSession())
    val session: StateFlow<InstagramSession> = _session.asStateFlow()

    private val _accounts = MutableStateFlow<List<InstagramSession>>(emptyList())
    val accounts: StateFlow<List<InstagramSession>> = _accounts.asStateFlow()

    @Volatile
    private var loadedFromDisk = false

    @Volatile
    private var appContextRef: WeakReference<Context>? = null

    @Volatile
    private var cachedSecretKey: SecretKey? = null

    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val persistLock = Any()
    private var pendingPersistJob: Job? = null

    @Volatile
    var lastStorageError: String? = null
        private set

    internal fun getAppContext(): Context? = appContextRef?.get()

    fun load(context: Context): InstagramSession {
        val appCtx = context.applicationContext
        appContextRef = WeakReference(appCtx)
        if (loadedFromDisk) return _session.value
        synchronized(this) {
            if (loadedFromDisk) return _session.value
            loadedFromDisk = true
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val bundleEncoded = prefs.getString(KEY_ACCOUNTS_PAYLOAD, null)?.takeIf { it.isNotBlank() }
            if (bundleEncoded != null) {
                val bundleDecrypted = runCatching { decryptString(bundleEncoded) }
                    .onFailure {
                        lastStorageError = "Saved Instagram session could not be unlocked. Please sign in again."
                    }
                    .getOrNull()
                if (bundleDecrypted != null) {
                    val (list, activeId) = decodeAccountsBundle(bundleDecrypted)
                    if (list.isNotEmpty()) {
                        val active = list.firstOrNull { it.dsUserId == activeId } ?: list.first()
                        _accounts.value = list
                        _session.value = active
                        lastStorageError = null
                        return active
                    }
                }
            }
            val encoded = prefs.getString(KEY_PAYLOAD, null)?.takeIf { it.isNotBlank() }
            val decrypted = if (encoded != null) {
                runCatching { decryptString(encoded) }
                    .onFailure {
                        lastStorageError = "Saved Instagram session could not be unlocked. Please sign in again."
                    }
                    .getOrNull()
            } else {
                null
            }
            val parsed = decrypted?.let { decodeSession(it) } ?: InstagramSession()
            if (parsed.isLoggedIn) {
                _accounts.value = listOf(parsed)
                lastStorageError = null
            } else {
                _accounts.value = emptyList()
            }
            _session.value = parsed
            return parsed
        }
    }

    fun loadAccounts(context: Context): List<InstagramSession> {
        load(context)
        return _accounts.value
    }

    /**
     * Reads and merges Instagram cookies across all subdomains (www, root, m, i)
     * plus an optional JavaScript `document.cookie` string.
     */
    fun readMergedWebViewCookies(
        cookieManager: CookieManager,
        extraJsCookies: String? = null
    ): Map<String, String> {
        val merged = linkedMapOf<String, String>()
        // Lowest priority first so www.instagram.com overrides stale sibling entries
        listOf(
            "https://i.instagram.com/",
            "https://m.instagram.com/",
            "https://instagram.com/",
            "https://www.instagram.com/accounts/login/",
            "https://www.instagram.com/"
        ).forEach { url ->
            val raw = runCatching { cookieManager.getCookie(url) }.getOrNull().orEmpty()
            if (raw.isNotBlank()) {
                merged.putAll(parseCookieMap(raw))
            }
        }
        if (!extraJsCookies.isNullOrBlank()) {
            parseCookieMap(extraJsCookies).forEach { (k, v) ->
                if (!merged.containsKey(k) || merged[k].isNullOrBlank()) {
                    merged[k] = v
                }
            }
        }
        return merged
    }

    /**
     * Builds a candidate [InstagramSession] from merged WebView cookies without persisting it yet,
     * allowing callers to verify the session live before closing login or overwriting saved cookies.
     */
    fun buildSessionCandidateFromCookies(
        context: Context,
        cookieMap: Map<String, String>,
        userAgent: String?,
        extraWwwClaim: String = "",
        ajaxRolloutHash: String = "",
        fbDtsg: String = "",
        lsdToken: String = ""
    ): InstagramSession? {
        if (cookieMap.isEmpty()) return null
        val sessionId = cookieMap["sessionid"].orEmpty().trim()
        if (sessionId.isBlank()) return null

        val dsUserId = cookieMap["ds_user_id"].orEmpty().trim().ifBlank {
            extractUserIdFromSessionId(sessionId)
        }
        if (dsUserId.isBlank()) return null

        val normalizedMap = LinkedHashMap<String, String>(cookieMap)
        normalizedMap["sessionid"] = sessionId
        normalizedMap["ds_user_id"] = dsUserId
        val normalizedHeader = normalizedMap.entries.joinToString("; ") { (k, v) -> "$k=$v" }

        val previous = load(context)
        val matchingAccount = _accounts.value.firstOrNull { it.dsUserId == dsUserId }
            ?: if (previous.dsUserId == dsUserId) previous else InstagramSession()
        val sameUser = matchingAccount.dsUserId == dsUserId
        val sanitizedUa = sanitizeWebViewUserAgent(userAgent)
            ?: matchingAccount.userAgent.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT }

        val resolvedClaim = extraWwwClaim.trim()
            .takeIf { it.isNotBlank() && it != "0" }
            ?: if (sameUser) matchingAccount.wwwClaim else ""

        return InstagramSession(
            sessionId = sessionId,
            csrfToken = normalizedMap["csrftoken"].orEmpty().ifBlank { if (sameUser) matchingAccount.csrfToken else "" },
            dsUserId = dsUserId,
            mid = normalizedMap["mid"].orEmpty().ifBlank { if (sameUser) matchingAccount.mid else "" },
            igDid = normalizedMap["ig_did"].orEmpty().ifBlank { if (sameUser) matchingAccount.igDid else "" },
            rur = normalizedMap["rur"].orEmpty().ifBlank { if (sameUser) matchingAccount.rur else "" },
            wwwClaim = resolvedClaim,
            ajaxRolloutHash = ajaxRolloutHash.trim().ifBlank { if (sameUser) matchingAccount.ajaxRolloutHash else "" },
            fbDtsg = fbDtsg.trim().ifBlank { if (sameUser) matchingAccount.fbDtsg else "" },
            lsdToken = lsdToken.trim().ifBlank { if (sameUser) matchingAccount.lsdToken else "" },
            rawCookieHeader = normalizedHeader,
            userAgent = sanitizedUa,
            username = if (sameUser) matchingAccount.username else "",
            fullName = if (sameUser) matchingAccount.fullName else "",
            profilePicUrl = if (sameUser) matchingAccount.profilePicUrl else "",
            savedAtMs = System.currentTimeMillis()
        )
    }

    /**
     * Parses manual cookie input supporting:
     * 1. Full HTTP `Cookie:` header (`sessionid=...; csrftoken=...`)
     * 2. Bare `sessionid` token
     * 3. JSON array exported by browser extensions (Cookie-Editor / EditThisCookie)
     * 4. Netscape `cookies.txt` tab-separated lines
     */
    fun parseManualCookieInput(rawInput: String?): Map<String, String> {
        val cleaned = rawInput
            ?.trim()
            ?.removePrefix("Cookie:")
            ?.removePrefix("cookie:")
            ?.trim()
            .orEmpty()
        if (cleaned.isBlank()) return emptyMap()

        // 1) JSON array from browser cookie extensions
        if (cleaned.startsWith("[")) {
            val fromJson = runCatching {
                val arr = JSONArray(cleaned)
                val map = linkedMapOf<String, String>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val domain = obj.optString("domain").lowercase()
                    if (domain.isNotBlank() && !domain.contains("instagram")) continue
                    val name = obj.optString("name").trim()
                    val value = obj.optString("value").trim()
                    if (name.isNotEmpty() && value.isNotEmpty()) {
                        map[name] = value
                    }
                }
                map
            }.getOrDefault(emptyMap())
            if (fromJson.isNotEmpty()) return fromJson
        }

        // 2) Netscape cookies.txt format (tab-separated, >= 7 columns)
        if (cleaned.contains('\t')) {
            val map = linkedMapOf<String, String>()
            cleaned.lineSequence().forEach { line ->
                val t = line.trim()
                if (t.isEmpty() || t.startsWith("#")) return@forEach
                val cols = t.split('\t')
                if (cols.size >= 7) {
                    val domain = cols[0].lowercase()
                    if (domain.contains("instagram")) {
                        val name = cols[5].trim()
                        val value = cols[6].trim()
                        if (name.isNotEmpty() && value.isNotEmpty()) {
                            map[name] = value
                        }
                    }
                }
            }
            if (map.isNotEmpty()) return map
        }

        // 3) Standard semicolon-separated Cookie header (possibly multi-line)
        val flattened = cleaned.replace("\r", " ").replace("\n", "; ")
        if (flattened.contains("sessionid=")) {
            return parseCookieMap(flattened)
        }

        // 4) Bare sessionid token (e.g. `12345678%3Aabcd%3A12`)
        if (!cleaned.contains(';') && !cleaned.contains('=') && !cleaned.contains(' ') && cleaned.length >= 16) {
            return linkedMapOf("sessionid" to cleaned)
        }

        return emptyMap()
    }

    fun buildManualSessionCandidate(
        context: Context,
        rawInput: String?,
        userAgent: String? = null
    ): InstagramSession? {
        val map = parseManualCookieInput(rawInput)
        if (map.isEmpty()) return null
        return buildSessionCandidateFromCookies(context, map, userAgent)
    }

    fun commitSession(context: Context, session: InstagramSession): InstagramSession {
        persist(context, session)
        return session
    }

    fun switchAccount(context: Context, dsUserId: String): InstagramSession? {
        load(context)
        val target = _accounts.value.firstOrNull { it.dsUserId == dsUserId && it.isLoggedIn } ?: return null
        if (_session.value.dsUserId == target.dsUserId && _session.value.sessionId == target.sessionId) {
            return target
        }
        runCatching {
            clearAllInstagramWebCookies(CookieManager.getInstance())
        }
        persist(context, target)
        return target
    }

    fun removeAccount(context: Context, dsUserId: String): InstagramSession {
        val appCtx = context.applicationContext
        load(appCtx)
        val remaining = _accounts.value.filterNot { it.dsUserId == dsUserId }
        val wasActive = _session.value.dsUserId == dsUserId
        if (remaining.isEmpty()) {
            clearSession(appCtx)
            return InstagramSession()
        }
        val nextActive = if (wasActive) remaining.first() else {
            remaining.firstOrNull { it.dsUserId == _session.value.dsUserId } ?: remaining.first()
        }
        if (wasActive) {
            runCatching { clearAllInstagramWebCookies(CookieManager.getInstance()) }
        }
        synchronized(persistLock) {
            pendingPersistJob?.cancel()
            pendingPersistJob = null
        }
        _accounts.value = remaining
        _session.value = nextActive
        loadedFromDisk = true
        writeBundleEncryptedToDisk(appCtx, remaining, nextActive, commitSync = true)
        return nextActive
    }

    fun saveWebViewCookies(
        context: Context,
        rawCookieHeader: String?,
        userAgent: String?
    ): InstagramSession? {
        val map = parseCookieMap(rawCookieHeader.orEmpty())
        val candidate = buildSessionCandidateFromCookies(context, map, userAgent) ?: return null
        persist(context, candidate)
        return candidate
    }

    /**
     * Convenience wrapper that parses and immediately persists a manual session.
     */
    fun saveManualSession(
        context: Context,
        rawInput: String?,
        userAgent: String? = null
    ): InstagramSession? {
        val candidate = buildManualSessionCandidate(context, rawInput, userAgent) ?: return null
        persist(context, candidate)
        return candidate
    }

    fun applyMetadataToSession(
        base: InstagramSession,
        setCookieHeaders: List<String> = emptyList(),
        wwwClaimHeader: String? = null,
        ajaxRolloutHash: String? = null,
        fbDtsg: String? = null,
        lsdToken: String? = null
    ): InstagramSession {
        if (!base.isLoggedIn) return base

        val updates = linkedMapOf<String, String>()
        setCookieHeaders.forEach { header ->
            val firstPair = header.substringBefore(';').trim()
            val idx = firstPair.indexOf('=')
            if (idx > 0) {
                val name = firstPair.substring(0, idx).trim()
                val value = firstPair.substring(idx + 1).trim()
                if (name.isNotEmpty() && value.isNotEmpty() && !value.equals("deleted", ignoreCase = true)) {
                    updates[name] = value
                }
            }
        }
        val cleanClaim = wwwClaimHeader?.trim().orEmpty().takeIf { it.isNotBlank() && it != "0" }
        val cleanAjax = ajaxRolloutHash?.trim().orEmpty().takeIf { it.isNotBlank() }
        val cleanDtsg = fbDtsg?.trim().orEmpty().takeIf { it.isNotBlank() }
        val cleanLsd = lsdToken?.trim().orEmpty().takeIf { it.isNotBlank() }

        val claimChanged = cleanClaim != null && cleanClaim != base.wwwClaim
        val ajaxChanged = cleanAjax != null && cleanAjax != base.ajaxRolloutHash
        val dtsgChanged = cleanDtsg != null && cleanDtsg != base.fbDtsg
        val lsdChanged = cleanLsd != null && cleanLsd != base.lsdToken

        if (updates.isEmpty() && !claimChanged && !ajaxChanged && !dtsgChanged && !lsdChanged) {
            return base
        }

        var cookiesChanged = false
        var newRawCookieHeader = base.rawCookieHeader
        var newSessionId = base.sessionId
        var newCsrfToken = base.csrfToken
        var newDsUserId = base.dsUserId
        var newMid = base.mid
        var newIgDid = base.igDid
        var newRur = base.rur

        if (updates.isNotEmpty()) {
            val mergedMap = parseCookieMap(base.rawCookieHeader).toMutableMap()
            updates.forEach { (k, v) ->
                val existingInMap = mergedMap[k]
                val existingField = when (k) {
                    "sessionid" -> base.sessionId
                    "csrftoken" -> base.csrfToken
                    "ds_user_id" -> base.dsUserId
                    "mid" -> base.mid
                    "ig_did" -> base.igDid
                    "rur" -> base.rur
                    else -> null
                }
                if (existingInMap != v || (existingField != null && existingField != v)) {
                    mergedMap[k] = v
                    cookiesChanged = true
                }
            }
            if (cookiesChanged) {
                newSessionId = updates["sessionid"] ?: base.sessionId
                newCsrfToken = updates["csrftoken"] ?: base.csrfToken
                newDsUserId = updates["ds_user_id"] ?: base.dsUserId
                newMid = updates["mid"] ?: base.mid
                newIgDid = updates["ig_did"] ?: base.igDid
                newRur = updates["rur"] ?: base.rur
                newRawCookieHeader = mergedMap.entries.joinToString("; ") { (k, v) -> "$k=$v" }
            }
        }

        if (!cookiesChanged && !claimChanged && !ajaxChanged && !dtsgChanged && !lsdChanged) {
            return base
        }

        return base.copy(
            sessionId = newSessionId,
            csrfToken = newCsrfToken,
            dsUserId = newDsUserId,
            mid = newMid,
            igDid = newIgDid,
            rur = newRur,
            wwwClaim = if (claimChanged) cleanClaim!! else base.wwwClaim,
            ajaxRolloutHash = if (ajaxChanged) cleanAjax!! else base.ajaxRolloutHash,
            fbDtsg = if (dtsgChanged) cleanDtsg!! else base.fbDtsg,
            lsdToken = if (lsdChanged) cleanLsd!! else base.lsdToken,
            rawCookieHeader = newRawCookieHeader
        )
    }

    /**
     * Merges rotated `Set-Cookie` values, `x-ig-set-www-claim`, and web page tokens returned by
     * Instagram calls so `csrftoken`, `mid`, `rur`, and claim headers stay valid without forcing re-login.
     */
    fun mergeResponseMetadata(
        setCookieHeaders: List<String>,
        wwwClaimHeader: String?,
        ajaxRolloutHash: String? = null,
        fbDtsg: String? = null,
        lsdToken: String? = null,
        expectedSessionId: String? = null,
        expectedDsUserId: String? = null
    ) {
        val ctx = appContextRef?.get() ?: return
        val current = _session.value
        if (!current.isLoggedIn) return
        if (!expectedSessionId.isNullOrBlank() && current.sessionId != expectedSessionId) return
        if (!expectedDsUserId.isNullOrBlank() && current.dsUserId != expectedDsUserId) return
        val updated = applyMetadataToSession(
            base = current,
            setCookieHeaders = setCookieHeaders,
            wwwClaimHeader = wwwClaimHeader,
            ajaxRolloutHash = ajaxRolloutHash,
            fbDtsg = fbDtsg,
            lsdToken = lsdToken
        )
        if (updated !== current && updated != current) {
            persistAsync(ctx, updated)
        }
    }

    fun extractUserIdFromSessionId(sessionId: String): String {
        val decoded = runCatching {
            URLDecoder.decode(sessionId, "UTF-8")
        }.getOrDefault(sessionId)
        val prefix = decoded.substringBefore(':').trim()
        return if (prefix.isNotEmpty() && prefix.all { it.isDigit() }) prefix else ""
    }

    fun updateAccountIdentity(
        context: Context,
        username: String,
        fullName: String,
        profilePicUrl: String
    ) {
        val current = load(context)
        if (!current.isLoggedIn) return
        val newUsername = username.ifBlank { current.username }
        val newFullName = fullName.ifBlank { current.fullName }
        val newPic = profilePicUrl.ifBlank { current.profilePicUrl }
        if (newUsername == current.username && newFullName == current.fullName && newPic == current.profilePicUrl) {
            return
        }
        val updated = current.copy(
            username = newUsername,
            fullName = newFullName,
            profilePicUrl = newPic
        )
        persistAsync(context, updated)
    }

    fun clearAllInstagramWebCookies(cookieManager: CookieManager) {
        runCatching {
            val allNames = linkedSetOf<String>()
            INSTAGRAM_COOKIE_URLS.forEach { url ->
                val raw = runCatching { cookieManager.getCookie(url) }.getOrNull().orEmpty()
                allNames.addAll(parseCookieMap(raw).keys)
            }
            // Also proactively expire common Instagram tracking/auth cookies in case they are scoped differently
            allNames.addAll(
                listOf(
                    "sessionid", "ds_user_id", "csrftoken", "mid", "ig_did",
                    "ig_nrcb", "rur", "datr", "shbid", "shbts", "ps_l", "ps_n"
                )
            )
            val targets = listOf(
                "https://www.instagram.com",
                "https://instagram.com",
                "https://m.instagram.com",
                "https://i.instagram.com"
            )
            targets.forEach { url ->
                allNames.forEach { cookieName ->
                    cookieManager.setCookie(
                        url,
                        "$cookieName=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/; Domain=.instagram.com"
                    )
                    cookieManager.setCookie(
                        url,
                        "$cookieName=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/"
                    )
                }
            }
            cookieManager.flush()
        }
    }

    fun clearSession(context: Context) {
        val appCtx = context.applicationContext
        runCatching {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_PAYLOAD)
                .remove(KEY_ACCOUNTS_PAYLOAD)
                .apply()
        }
        synchronized(persistLock) {
            pendingPersistJob?.cancel()
            pendingPersistJob = null
        }
        runCatching {
            clearAllInstagramWebCookies(CookieManager.getInstance())
        }
        loadedFromDisk = true
        lastStorageError = null
        _accounts.value = emptyList()
        _session.value = InstagramSession()
    }

    /**
     * Exports only the essential session cookies/identity fields as compact JSON suitable
     * for client-side encryption via [InstagramCloudCrypto] before uploading to Supabase.
     * Never upload the return value unencrypted.
     */
    fun exportCompactSessionJson(session: InstagramSession = _session.value): String {
        if (!session.isLoggedIn) return ""
        return encodeCompactSessionObject(session).toString()
    }

    /**
     * Exports all saved Instagram accounts plus the active account ID as compact v2 JSON
     * for automatic zero-friction encrypted cloud sync to Supabase.
     */
    fun exportCompactAccountsBundleJson(context: Context? = appContextRef?.get()): String {
        val list = if (context != null) loadAccounts(context) else _accounts.value
        val activeId = (if (context != null) _session.value.dsUserId else _session.value.dsUserId)
        val valid = list.filter { it.isLoggedIn }
        if (valid.isEmpty()) return ""
        return JSONObject().apply {
            put("version", 2)
            put("activeDsUserId", activeId.ifBlank { valid.first().dsUserId })
            put("accounts", JSONArray().apply {
                valid.forEach { put(encodeCompactSessionObject(it)) }
            })
        }.toString()
    }

    /**
     * Validates and persists a decrypted Instagram session JSON (either v2 multi-account bundle
     * or legacy v1 single-account object) restored from encrypted Supabase sync.
     */
    fun restoreSessionFromJson(context: Context, json: String): InstagramSession? {
        val appCtx = context.applicationContext
        appContextRef = WeakReference(appCtx)
        load(appCtx)
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val accountsArr = root.optJSONArray("accounts")
        if (accountsArr != null) {
            val restoredList = mutableListOf<InstagramSession>()
            for (i in 0 until accountsArr.length()) {
                val obj = accountsArr.optJSONObject(i) ?: continue
                sanitizeRestoredSession(decodeSessionObject(obj))?.let(restoredList::add)
            }
            if (restoredList.isEmpty()) return null
            var merged = _accounts.value.toMutableList()
            restoredList.forEach { incoming ->
                val idx = merged.indexOfFirst { it.dsUserId == incoming.dsUserId }
                if (idx >= 0) {
                    if (incoming.savedAtMs >= merged[idx].savedAtMs) {
                        merged[idx] = incoming
                    }
                } else {
                    merged.add(incoming)
                }
            }
            val preferredActiveId = root.optString("activeDsUserId").trim()
            val targetActive = if (_session.value.isLoggedIn) {
                merged.firstOrNull { it.dsUserId == _session.value.dsUserId }
                    ?: merged.firstOrNull { it.dsUserId == preferredActiveId }
                    ?: merged.first()
            } else {
                merged.firstOrNull { it.dsUserId == preferredActiveId } ?: merged.first()
            }
            synchronized(persistLock) {
                pendingPersistJob?.cancel()
                pendingPersistJob = null
            }
            _accounts.value = merged
            _session.value = targetActive
            loadedFromDisk = true
            return if (writeBundleEncryptedToDisk(appCtx, merged, targetActive, commitSync = true)) {
                targetActive
            } else {
                null
            }
        }
        val sanitized = sanitizeRestoredSession(decodeSessionObject(root)) ?: return null
        return if (persist(appCtx, sanitized)) sanitized else null
    }

    private fun sanitizeRestoredSession(parsed: InstagramSession?): InstagramSession? {
        parsed ?: return null
        if (!parsed.isLoggedIn) return null
        return parsed.copy(
            rawCookieHeader = "",
            userAgent = parsed.userAgent.ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT }.take(260),
            username = parsed.username.trim().take(64),
            fullName = parsed.fullName.trim().take(120),
            profilePicUrl = parsed.profilePicUrl.trim().takeIf {
                it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
            }.orEmpty().take(512),
            savedAtMs = if (parsed.savedAtMs > 0L) parsed.savedAtMs else System.currentTimeMillis()
        )
    }

    fun sanitizeWebViewUserAgent(rawUa: String?): String? {
        val ua = rawUa?.trim().orEmpty()
        if (ua.isBlank()) return null
        return ua
            .replace("; wv", "")
            .replace(Regex("\\s+Version/\\d+(?:\\.\\d+)*"), "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
            .takeIf { it.isNotBlank() }
    }

    internal fun parseCookieMap(rawHeader: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        rawHeader.split(';').forEach { part ->
            val idx = part.indexOf('=')
            if (idx > 0) {
                val k = part.substring(0, idx).trim()
                val v = part.substring(idx + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty() && !v.equals("null", ignoreCase = true)) {
                    result[k] = v
                }
            }
        }
        return result
    }

    private fun upsertAccount(existing: List<InstagramSession>, session: InstagramSession): List<InstagramSession> {
        if (!session.isLoggedIn) return existing
        val idx = existing.indexOfFirst { it.dsUserId == session.dsUserId }
        return if (idx >= 0) {
            existing.toMutableList().apply { this[idx] = session }
        } else {
            existing + session
        }
    }

    private fun persistAsync(context: Context, session: InstagramSession) {
        val appCtx = context.applicationContext
        appContextRef = WeakReference(appCtx)
        loadedFromDisk = true
        val updatedList = upsertAccount(_accounts.value, session)
        _accounts.value = updatedList
        _session.value = session
        synchronized(persistLock) {
            pendingPersistJob?.cancel()
            pendingPersistJob = persistScope.launch {
                delay(400L)
                val latest = _session.value
                val latestList = _accounts.value
                if (!latest.isLoggedIn || latest.sessionId != session.sessionId) return@launch
                writeBundleEncryptedToDisk(appCtx, latestList, latest, commitSync = false)
            }
        }
    }

    private fun writeBundleEncryptedToDisk(
        appCtx: Context,
        accountsList: List<InstagramSession>,
        activeSession: InstagramSession,
        commitSync: Boolean
    ): Boolean {
        val saved = runCatching {
            val activeJson = encodeSession(activeSession)
            val bundleJson = encodeAccountsBundle(accountsList, activeSession.dsUserId)
            val encryptedActive = encryptString(activeJson)
            val encryptedBundle = encryptString(bundleJson)
            val editor = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PAYLOAD, encryptedActive)
                .putString(KEY_ACCOUNTS_PAYLOAD, encryptedBundle)
            if (commitSync) editor.commit() else { editor.apply(); true }
        }.getOrElse {
            lastStorageError = "Failed to encrypt Instagram session on this device."
            false
        }
        if (saved) {
            lastStorageError = null
        }
        return saved
    }

    private fun persist(context: Context, session: InstagramSession): Boolean {
        val appCtx = context.applicationContext
        appContextRef = WeakReference(appCtx)
        synchronized(persistLock) {
            pendingPersistJob?.cancel()
            pendingPersistJob = null
        }
        val updatedList = upsertAccount(_accounts.value, session)
        val saved = writeBundleEncryptedToDisk(appCtx, updatedList, session, commitSync = true)
        loadedFromDisk = true
        _accounts.value = updatedList
        _session.value = session
        return saved
    }

    private fun encodeCompactSessionObject(session: InstagramSession): JSONObject {
        return JSONObject().apply {
            put("sessionId", session.sessionId)
            put("csrfToken", session.csrfToken)
            put("dsUserId", session.dsUserId)
            put("mid", session.mid)
            put("igDid", session.igDid)
            put("rur", session.rur)
            put("userAgent", session.userAgent.take(260))
            put("username", session.username.take(64))
            put("fullName", session.fullName.take(120))
            put("profilePicUrl", session.profilePicUrl.take(512))
            put("savedAtMs", if (session.savedAtMs > 0L) session.savedAtMs else System.currentTimeMillis())
        }
    }

    private fun encodeSessionObject(session: InstagramSession): JSONObject {
        return JSONObject().apply {
            put("sessionId", session.sessionId)
            put("csrfToken", session.csrfToken)
            put("dsUserId", session.dsUserId)
            put("mid", session.mid)
            put("igDid", session.igDid)
            put("rur", session.rur)
            put("wwwClaim", session.wwwClaim)
            put("ajaxRolloutHash", session.ajaxRolloutHash)
            put("fbDtsg", session.fbDtsg)
            put("lsdToken", session.lsdToken)
            put("rawCookieHeader", session.rawCookieHeader)
            put("userAgent", session.userAgent)
            put("username", session.username)
            put("fullName", session.fullName)
            put("profilePicUrl", session.profilePicUrl)
            put("savedAtMs", session.savedAtMs)
        }
    }

    private fun encodeSession(session: InstagramSession): String = encodeSessionObject(session).toString()

    private fun encodeAccountsBundle(list: List<InstagramSession>, activeDsUserId: String): String {
        return JSONObject().apply {
            put("version", 2)
            put("activeDsUserId", activeDsUserId)
            put("accounts", JSONArray().apply {
                list.filter { it.isLoggedIn }.forEach { put(encodeSessionObject(it)) }
            })
        }.toString()
    }

    private fun decodeAccountsBundle(json: String): Pair<List<InstagramSession>, String> {
        return runCatching {
            val root = JSONObject(json)
            val activeId = root.optString("activeDsUserId")
            val arr = root.optJSONArray("accounts") ?: return@runCatching emptyList<InstagramSession>() to ""
            val list = mutableListOf<InstagramSession>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val s = decodeSessionObject(obj)
                if (s.isLoggedIn) list.add(s)
            }
            list.distinctBy { it.dsUserId } to activeId
        }.getOrDefault(emptyList<InstagramSession>() to "")
    }

    private fun decodeSessionObject(obj: JSONObject): InstagramSession {
        return InstagramSession(
            sessionId = obj.optString("sessionId"),
            csrfToken = obj.optString("csrfToken"),
            dsUserId = obj.optString("dsUserId"),
            mid = obj.optString("mid"),
            igDid = obj.optString("igDid"),
            rur = obj.optString("rur"),
            wwwClaim = obj.optString("wwwClaim"),
            ajaxRolloutHash = obj.optString("ajaxRolloutHash"),
            fbDtsg = obj.optString("fbDtsg"),
            lsdToken = obj.optString("lsdToken"),
            rawCookieHeader = obj.optString("rawCookieHeader"),
            userAgent = obj.optString("userAgent").ifBlank { InstagramSession.DEFAULT_WEB_USER_AGENT },
            username = obj.optString("username"),
            fullName = obj.optString("fullName"),
            profilePicUrl = obj.optString("profilePicUrl"),
            savedAtMs = obj.optLong("savedAtMs", 0L)
        )
    }

    private fun decodeSession(json: String): InstagramSession? {
        return runCatching { decodeSessionObject(JSONObject(json)) }.getOrNull()
    }

    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        cachedSecretKey?.let { return it }
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) {
            cachedSecretKey = existing
            return existing
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey().also { cachedSecretKey = it }
    }

    private fun encryptString(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + cipherBytes.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(cipherBytes, 0, combined, 1 + iv.size, cipherBytes.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decryptString(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLength = combined[0].toInt() and 0xFF
        val iv = combined.copyOfRange(1, 1 + ivLength)
        val cipherBytes = combined.copyOfRange(1 + ivLength, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
    }
}
