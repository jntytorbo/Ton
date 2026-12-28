package com.example.ui.screens.instagram

import android.app.Application
import android.widget.Toast
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.network.InstagramApiResult
import com.example.network.InstagramClient
import com.example.network.InstagramFeedVariant
import com.example.network.InstagramPost
import com.example.network.InstagramSession
import com.example.network.InstagramSessionStore
import com.example.network.InstagramSnapshotCache
import com.example.network.InstagramStoryItem
import com.example.network.InstagramStoryReel
import com.example.network.InstagramUser
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

// Feed is the primary hub view; Saved opens from the header button.

enum class InstagramIssueKind {
    NONE,
    AUTH_REQUIRED,
    CHALLENGE_REQUIRED,
    RATE_LIMITED,
    ERROR
}

data class InstagramUiIssue(
    val kind: InstagramIssueKind = InstagramIssueKind.NONE,
    val message: String = "",
    val challengeUrl: String = ""
)

data class InstagramHubUiState(
    val session: InstagramSession = InstagramSession(),
    val savedAccounts: List<InstagramSession> = emptyList(),
    val feedVariant: InstagramFeedVariant = InstagramFeedVariant.HOME,
    val feedPosts: List<InstagramPost> = emptyList(),
    val feedNextMaxId: String? = null,
    val feedMoreAvailable: Boolean = false,
    val isFeedLoading: Boolean = false,
    val isFeedLoadingMore: Boolean = false,
    val feedIssue: InstagramUiIssue = InstagramUiIssue(),
    val storyReels: List<InstagramStoryReel> = emptyList(),
    val isStoriesLoading: Boolean = false,
    val storiesError: String? = null,
    val savedPosts: List<InstagramPost> = emptyList(),
    val savedNextMaxId: String? = null,
    val savedMoreAvailable: Boolean = false,
    val isSavedLoading: Boolean = false,
    val isSavedLoadingMore: Boolean = false,
    val savedIssue: InstagramUiIssue = InstagramUiIssue(),
    val hasLoadedFeedOnce: Boolean = false,
    val hasLoadedSavedOnce: Boolean = false,
    val activeStoryReel: InstagramStoryReel? = null,
    val activeStoryItems: List<InstagramStoryItem> = emptyList(),
    val isLoadingStoryItems: Boolean = false,
    val storyError: String? = null,
    val togglingSaveIds: Set<String> = emptySet()
)

data class InstagramProfileUiState(
    val username: String = "",
    val user: InstagramUser? = null,
    val storyReel: InstagramStoryReel? = null,
    val posts: List<InstagramPost> = emptyList(),
    val nextMaxId: String? = null,
    val moreAvailable: Boolean = false,
    val postsError: String? = null,
    val reels: List<InstagramPost> = emptyList(),
    val reelsNextMaxId: String? = null,
    val reelsMoreAvailable: Boolean = false,
    val isReelsLoading: Boolean = false,
    val isReelsLoadingMore: Boolean = false,
    val hasLoadedReelsOnce: Boolean = false,
    val reelsError: String? = null,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val issue: InstagramUiIssue = InstagramUiIssue()
)

class InstagramViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext

    private val _hubState = MutableStateFlow(
        InstagramHubUiState(
            session = InstagramSessionStore.load(appContext),
            savedAccounts = InstagramSessionStore.loadAccounts(appContext)
        )
    )
    val hubState: StateFlow<InstagramHubUiState> = _hubState.asStateFlow()

    private val _profileStates = MutableStateFlow<Map<String, InstagramProfileUiState>>(emptyMap())
    val profileStates: StateFlow<Map<String, InstagramProfileUiState>> = _profileStates.asStateFlow()

    private val upgradedMediaIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val failedMediaUpgradeCooldownMs = ConcurrentHashMap<String, Long>()
    private val upgradedStoryIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val failedStoryUpgradeCooldownMs = ConcurrentHashMap<String, Long>()

    private var feedRefreshJob: Job? = null
    private var storiesRefreshJob: Job? = null
    private var feedLoadMoreJob: Job? = null
    private var identitySyncJob: Job? = null
    private var snapshotSaveJob: Job? = null
    private var feedGeneration: Long = 0L

    private var savedRefreshJob: Job? = null
    private var savedLoadMoreJob: Job? = null
    private var savedGeneration: Long = 0L

    private var storyLoadJob: Job? = null
    private val profileLoadJobs = mutableMapOf<String, Job>()
    private val profileLoadMoreJobs = mutableMapOf<String, Job>()
    private val profileReelsJobs = mutableMapOf<String, Job>()
    private val profileStoryJobs = mutableMapOf<String, Job>()
    private val profileLoadGenerations = mutableMapOf<String, Long>()
    private val profileOrder = ArrayDeque<String>()

    private data class CachedVariantFeed(
        val posts: List<InstagramPost> = emptyList(),
        val nextMaxId: String? = null,
        val moreAvailable: Boolean = false,
        val hasLoadedOnce: Boolean = false
    )

    private val variantFeedCache = mutableMapOf<InstagramFeedVariant, CachedVariantFeed>()

    @Volatile
    private var snapshotHydratedForUserId: String = ""
    @Volatile
    private var feedCachedAtMs: Long = 0L
    @Volatile
    private var savedCachedAtMs: Long = 0L
    private val profileCachedAtMs = mutableMapOf<String, Long>()

    companion object {
        private const val MAX_CACHED_PROFILES = 15
        private const val CACHE_TTL_MS = InstagramClient.CACHE_TTL_MS
        private const val MEDIA_UPGRADE_FAIL_COOLDOWN_MS = 2L * 60L * 1000L
    }

    init {
        viewModelScope.launch {
            InstagramSessionStore.session.collect { latest ->
                _hubState.update { if (it.session == latest) it else it.copy(session = latest) }
            }
        }
        viewModelScope.launch {
            InstagramSessionStore.accounts.collect { list ->
                _hubState.update { if (it.savedAccounts == list) it else it.copy(savedAccounts = list) }
            }
        }
        val initialSession = _hubState.value.session
        if (initialSession.isLoggedIn) {
            hydrateSnapshotIfNeeded(initialSession.dsUserId)
        }
    }

    private fun hydrateSnapshotIfNeeded(dsUserId: String) {
        if (dsUserId.isBlank() || snapshotHydratedForUserId == dsUserId) return
        snapshotHydratedForUserId = dsUserId
        viewModelScope.launch {
            val snap = InstagramSnapshotCache.load(appContext, dsUserId) ?: return@launch
            if (_hubState.value.session.dsUserId != dsUserId) return@launch
            _hubState.update { current ->
                val adoptFeed = current.feedPosts.isEmpty() && snap.feedPosts.isNotEmpty()
                val adoptStories = current.storyReels.isEmpty() && snap.storyReels.isNotEmpty()
                val adoptSaved = current.savedPosts.isEmpty() && snap.savedPosts.isNotEmpty()
                if (!adoptFeed && !adoptStories && !adoptSaved) return@update current
                if (adoptFeed || adoptStories) {
                    feedCachedAtMs = maxOf(feedCachedAtMs, snap.savedAtMs)
                }
                if (adoptSaved) {
                    savedCachedAtMs = maxOf(savedCachedAtMs, snap.savedAtMs)
                }
                current.copy(
                    feedPosts = if (adoptFeed) snap.feedPosts else current.feedPosts,
                    feedNextMaxId = if (adoptFeed) snap.feedNextMaxId else current.feedNextMaxId,
                    feedMoreAvailable = if (adoptFeed) snap.feedMoreAvailable else current.feedMoreAvailable,
                    storyReels = if (adoptStories) snap.storyReels else current.storyReels,
                    savedPosts = if (adoptSaved) snap.savedPosts else current.savedPosts,
                    savedNextMaxId = if (adoptSaved) snap.savedNextMaxId else current.savedNextMaxId,
                    savedMoreAvailable = if (adoptSaved) snap.savedMoreAvailable else current.savedMoreAvailable
                )
            }
        }
    }

    private fun scheduleSnapshotSave() {
        val state = _hubState.value
        val dsUserId = state.session.dsUserId
        if (!state.session.isLoggedIn || dsUserId.isBlank()) return
        snapshotSaveJob?.cancel()
        snapshotSaveJob = viewModelScope.launch {
            delay(500L)
            val latest = _hubState.value
            if (!latest.session.isLoggedIn || latest.session.dsUserId != dsUserId) return@launch
            val homeSnap = if (latest.feedVariant == InstagramFeedVariant.HOME) {
                Triple(latest.feedPosts, latest.feedNextMaxId, latest.feedMoreAvailable)
            } else {
                val cachedHome = variantFeedCache[InstagramFeedVariant.HOME]
                Triple(
                    cachedHome?.posts.orEmpty(),
                    cachedHome?.nextMaxId,
                    cachedHome?.moreAvailable == true
                )
            }
            InstagramSnapshotCache.save(
                appContext,
                InstagramSnapshotCache.SnapshotData(
                    dsUserId = dsUserId,
                    savedAtMs = System.currentTimeMillis(),
                    feedPosts = homeSnap.first,
                    feedNextMaxId = homeSnap.second,
                    feedMoreAvailable = homeSnap.third,
                    storyReels = latest.storyReels,
                    savedPosts = latest.savedPosts,
                    savedNextMaxId = latest.savedNextMaxId,
                    savedMoreAvailable = latest.savedMoreAvailable
                )
            )
        }
    }

    /**
     * Automatically clears Instagram in-memory/client caches older than 1 hour.
     */
    fun purgeExpiredCacheIfNeeded(nowMs: Long = System.currentTimeMillis()): Boolean {
        var purgedAny = false
        if (InstagramClient.purgeCacheIfExpired(nowMs)) {
            purgedAny = true
        }
        val feedExpired = feedCachedAtMs > 0L && (nowMs - feedCachedAtMs) >= CACHE_TTL_MS
        val savedExpired = savedCachedAtMs > 0L && (nowMs - savedCachedAtMs) >= CACHE_TTL_MS
        val expiredProfiles = synchronized(profileCachedAtMs) {
            profileCachedAtMs.entries
                .filter { (_, ts) -> ts > 0L && (nowMs - ts) >= CACHE_TTL_MS }
                .map { it.key }
                .also { keys -> keys.forEach(profileCachedAtMs::remove) }
        }
        if (feedExpired) {
            feedCachedAtMs = 0L
            purgedAny = true
            upgradedMediaIds.clear()
            failedMediaUpgradeCooldownMs.clear()
            upgradedStoryIds.clear()
            failedStoryUpgradeCooldownMs.clear()
            variantFeedCache.clear()
            _hubState.update {
                it.copy(
                    feedPosts = emptyList(),
                    feedNextMaxId = null,
                    feedMoreAvailable = false,
                    storyReels = emptyList(),
                    hasLoadedFeedOnce = false,
                    feedIssue = InstagramUiIssue(),
                    storiesError = null
                )
            }
        }
        if (savedExpired) {
            savedCachedAtMs = 0L
            purgedAny = true
            _hubState.update {
                it.copy(
                    savedPosts = emptyList(),
                    savedNextMaxId = null,
                    savedMoreAvailable = false,
                    hasLoadedSavedOnce = false,
                    savedIssue = InstagramUiIssue()
                )
            }
        }
        if (expiredProfiles.isNotEmpty()) {
            purgedAny = true
            synchronized(profileOrder) {
                expiredProfiles.forEach { profileOrder.remove(it) }
            }
            _profileStates.update { map ->
                val mutable = map.toMutableMap()
                expiredProfiles.forEach { mutable.remove(it) }
                mutable
            }
        }
        if (feedExpired || savedExpired) {
            InstagramSnapshotCache.clear(appContext)
        }
        return purgedAny
    }

    fun ensureInitialLoad() {
        purgeExpiredCacheIfNeeded()
        val state = _hubState.value
        if (!state.session.isLoggedIn) return
        hydrateSnapshotIfNeeded(state.session.dsUserId)
        if (!state.hasLoadedFeedOnce && !state.isFeedLoading) {
            refreshFeedAndStories(force = false)
        }
    }

    fun ensureSavedLoaded() {
        purgeExpiredCacheIfNeeded()
        val state = _hubState.value
        if (!state.session.isLoggedIn) return
        hydrateSnapshotIfNeeded(state.session.dsUserId)
        if (!state.hasLoadedSavedOnce && !state.isSavedLoading) {
            refreshSaved(force = false)
        }
    }

    private fun resetCachesForAccount(nextSession: InstagramSession) {
        cancelAllJobs()
        InstagramClient.clearCache()
        InstagramSnapshotCache.clear(appContext)
        com.example.network.InstagramMediaCache.clearVideoCache(appContext)
        upgradedMediaIds.clear()
        failedMediaUpgradeCooldownMs.clear()
        upgradedStoryIds.clear()
        failedStoryUpgradeCooldownMs.clear()
        _profileStates.value = emptyMap()
        synchronized(profileOrder) { profileOrder.clear() }
        synchronized(profileCachedAtMs) { profileCachedAtMs.clear() }
        snapshotHydratedForUserId = ""
        feedCachedAtMs = 0L
        savedCachedAtMs = 0L
        variantFeedCache.clear()
        _hubState.value = InstagramHubUiState(
            session = nextSession,
            savedAccounts = InstagramSessionStore.accounts.value
        )
    }

    fun onWebSessionCaptured(session: InstagramSession, refreshFeed: Boolean = true) {
        val previousUserId = _hubState.value.session.dsUserId
        val switchedAccount = previousUserId.isNotBlank() && previousUserId != session.dsUserId
        if (switchedAccount) {
            resetCachesForAccount(session)
        } else {
            _hubState.update {
                it.copy(
                    session = session,
                    savedAccounts = InstagramSessionStore.accounts.value,
                    feedIssue = InstagramUiIssue(),
                    savedIssue = InstagramUiIssue(),
                    storiesError = null,
                    hasLoadedFeedOnce = false,
                    hasLoadedSavedOnce = false
                )
            }
        }
        if (refreshFeed) {
            refreshFeedAndStories(force = true)
        }
    }

    fun switchAccount(dsUserId: String): InstagramSession? {
        val currentId = _hubState.value.session.dsUserId
        if (dsUserId.isBlank() || dsUserId == currentId) return _hubState.value.session.takeIf { it.isLoggedIn }
        val switched = InstagramSessionStore.switchAccount(appContext, dsUserId) ?: return null
        resetCachesForAccount(switched)
        refreshFeedAndStories(force = true)
        val label = switched.username.ifBlank { switched.fullName }.ifBlank { "account" }
        Toast.makeText(
            appContext,
            appContext.getString(com.example.R.string.instagram_switched_account_fmt, label),
            Toast.LENGTH_SHORT
        ).show()
        return switched
    }

    fun removeAccount(dsUserId: String) {
        val wasActive = _hubState.value.session.dsUserId == dsUserId
        val nextActive = InstagramSessionStore.removeAccount(appContext, dsUserId)
        if (wasActive) {
            resetCachesForAccount(nextActive)
            if (nextActive.isLoggedIn) {
                refreshFeedAndStories(force = true)
            } else {
                Toast.makeText(appContext, "Instagram session cleared", Toast.LENGTH_SHORT).show()
            }
        } else {
            _hubState.update { it.copy(savedAccounts = InstagramSessionStore.accounts.value) }
        }
    }

    fun signOut() {
        val activeId = _hubState.value.session.dsUserId
        if (activeId.isNotBlank()) {
            removeAccount(activeId)
        } else {
            InstagramSessionStore.clearSession(appContext)
            resetCachesForAccount(InstagramSession())
            Toast.makeText(appContext, "Instagram session cleared", Toast.LENGTH_SHORT).show()
        }
    }

    private fun cancelAllJobs() {
        feedRefreshJob?.cancel()
        storiesRefreshJob?.cancel()
        feedLoadMoreJob?.cancel()
        identitySyncJob?.cancel()
        snapshotSaveJob?.cancel()
        savedRefreshJob?.cancel()
        savedLoadMoreJob?.cancel()
        storyLoadJob?.cancel()
        profileLoadJobs.values.forEach { it.cancel() }
        profileLoadMoreJobs.values.forEach { it.cancel() }
        profileReelsJobs.values.forEach { it.cancel() }
        profileStoryJobs.values.forEach { it.cancel() }
        profileLoadJobs.clear()
        profileLoadMoreJobs.clear()
        profileReelsJobs.clear()
        profileStoryJobs.clear()
    }

    fun markPostSeen(postId: String) {
        val state = _hubState.value
        val dsUserId = state.session.dsUserId
        if (!state.session.isLoggedIn || dsUserId.isBlank() || postId.isBlank()) return
        InstagramClient.recordSeenFeedPosts(dsUserId, listOf(postId), state.feedVariant)
    }

    fun selectFeedVariant(variant: InstagramFeedVariant) {
        val current = _hubState.value
        if (current.feedVariant == variant) return

        // Snapshot the departing variant's list and pagination state
        variantFeedCache[current.feedVariant] = CachedVariantFeed(
            posts = current.feedPosts,
            nextMaxId = current.feedNextMaxId,
            moreAvailable = current.feedMoreAvailable,
            hasLoadedOnce = current.hasLoadedFeedOnce
        )

        feedLoadMoreJob?.cancel()
        feedRefreshJob?.cancel()
        val cachedTarget = variantFeedCache[variant]
        _hubState.update {
            it.copy(
                feedVariant = variant,
                feedPosts = cachedTarget?.posts.orEmpty(),
                feedNextMaxId = cachedTarget?.nextMaxId,
                feedMoreAvailable = cachedTarget?.moreAvailable == true,
                hasLoadedFeedOnce = cachedTarget?.hasLoadedOnce == true,
                isFeedLoading = false,
                isFeedLoadingMore = false,
                feedIssue = InstagramUiIssue()
            )
        }
        if (current.session.isLoggedIn && (cachedTarget == null || !cachedTarget.hasLoadedOnce || cachedTarget.posts.isEmpty())) {
            refreshFeedOnly(force = true, isPullToRefresh = false)
        }
    }

    fun refreshFeedAndStories(force: Boolean = true, isPullToRefresh: Boolean = false) {
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) {
            _hubState.update {
                it.copy(
                    feedIssue = InstagramUiIssue(InstagramIssueKind.AUTH_REQUIRED, "Sign in with Instagram Web to load your feed."),
                    isFeedLoading = false,
                    isStoriesLoading = false
                )
            }
            return
        }
        val activeVariant = _hubState.value.feedVariant
        if (!force && _hubState.value.hasLoadedFeedOnce) return

        if (activeVariant != InstagramFeedVariant.HOME) {
            refreshFeedOnly(force = force, isPullToRefresh = isPullToRefresh)
            return
        }

        if (isPullToRefresh) {
            val currentlyVisibleIds = _hubState.value.feedPosts.map { it.id }
            if (currentlyVisibleIds.isNotEmpty()) {
                InstagramClient.recordSeenFeedPosts(session.dsUserId, currentlyVisibleIds, activeVariant)
            }
        }

        feedLoadMoreJob?.cancel()
        feedRefreshJob?.cancel()
        storiesRefreshJob?.cancel()
        val gen = ++feedGeneration

        if (force) {
            upgradedMediaIds.clear()
            failedMediaUpgradeCooldownMs.clear()
            upgradedStoryIds.clear()
            failedStoryUpgradeCooldownMs.clear()
        }

        _hubState.update {
            it.copy(
                isFeedLoading = true,
                isFeedLoadingMore = false,
                isStoriesLoading = true,
                storiesError = null,
                feedIssue = InstagramUiIssue()
            )
        }

        // Sync account identity silently in parallel — never block Feed or Stories!
        if (session.username.isBlank()) {
            identitySyncJob?.cancel()
            identitySyncJob = viewModelScope.launch {
                val me = InstagramClient.fetchCurrentUser(session)
                if (me is InstagramApiResult.Success &&
                    InstagramSessionStore.session.value.sessionId == session.sessionId
                ) {
                    InstagramSessionStore.updateAccountIdentity(
                        context = appContext,
                        username = me.data.username,
                        fullName = me.data.fullName,
                        profilePicUrl = me.data.profilePicUrl
                    )
                }
            }
        }

        // Truly independent Stories fetch: updates UI immediately when ready without stalling Feed
        storiesRefreshJob = viewModelScope.launch {
            val storiesRes = InstagramClient.fetchStoriesTray(session)
            if (gen != feedGeneration) return@launch
            when (storiesRes) {
                is InstagramApiResult.Success -> {
                    feedCachedAtMs = System.currentTimeMillis()
                    InstagramClient.markCacheUpdated()
                    _hubState.update {
                        it.copy(
                            storyReels = storiesRes.data,
                            isStoriesLoading = false,
                            storiesError = null
                        )
                    }
                    scheduleSnapshotSave()
                }
                else -> {
                    val issue = mapIssue(storiesRes)
                    _hubState.update { current ->
                        // If Feed already adopted fresh bridged stories, keep them instead of showing an error
                        if (current.storyReels.isNotEmpty() && !current.isStoriesLoading) {
                            current
                        } else {
                            current.copy(
                                isStoriesLoading = false,
                                storiesError = issue.message
                            )
                        }
                    }
                }
            }
        }

        // Truly independent Feed fetch: renders posts immediately even if Stories is still loading
        feedRefreshJob = viewModelScope.launch {
            val feedRes = InstagramClient.fetchTimelineFeed(
                session = session,
                maxId = null,
                variant = activeVariant,
                isPullToRefresh = isPullToRefresh
            )
            if (gen != feedGeneration) return@launch
            val bridgedStories = InstagramClient.getCachedBridgeStories(session.dsUserId)
            when (feedRes) {
                is InstagramApiResult.Success -> {
                    feedCachedAtMs = System.currentTimeMillis()
                    InstagramClient.markCacheUpdated()
                    val incoming = feedRes.data.items
                    var keptExisting = false
                    _hubState.update { current ->
                        val adoptStories = bridgedStories != null && current.storyReels.isEmpty()
                        val base = if (incoming.isEmpty() && current.feedPosts.isNotEmpty()) {
                            keptExisting = true
                            current.copy(
                                isFeedLoading = false,
                                hasLoadedFeedOnce = true,
                                feedIssue = InstagramUiIssue()
                            )
                        } else {
                            variantFeedCache[activeVariant] = CachedVariantFeed(
                                posts = incoming,
                                nextMaxId = feedRes.data.nextMaxId,
                                moreAvailable = feedRes.data.moreAvailable,
                                hasLoadedOnce = true
                            )
                            current.copy(
                                feedPosts = incoming,
                                feedNextMaxId = feedRes.data.nextMaxId,
                                feedMoreAvailable = feedRes.data.moreAvailable,
                                isFeedLoading = false,
                                hasLoadedFeedOnce = true,
                                feedIssue = InstagramUiIssue()
                            )
                        }
                        if (adoptStories && bridgedStories != null) {
                            base.copy(
                                storyReels = bridgedStories,
                                isStoriesLoading = false,
                                storiesError = null
                            )
                        } else base
                    }
                    scheduleSnapshotSave()
                    if (keptExisting) {
                        Toast.makeText(
                            appContext,
                            "Instagram returned no new posts right now.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                else -> {
                    val issue = mapIssue(feedRes)
                    _hubState.update {
                        it.copy(
                            isFeedLoading = false,
                            hasLoadedFeedOnce = true,
                            feedIssue = issue
                        )
                    }
                }
            }
        }
    }

    private fun refreshFeedOnly(force: Boolean = true, isPullToRefresh: Boolean = false) {
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) {
            _hubState.update {
                it.copy(
                    feedIssue = InstagramUiIssue(InstagramIssueKind.AUTH_REQUIRED, "Sign in with Instagram Web to load your feed."),
                    isFeedLoading = false
                )
            }
            return
        }
        val activeVariant = _hubState.value.feedVariant
        if (!force && _hubState.value.hasLoadedFeedOnce) return

        if (isPullToRefresh) {
            val currentlyVisibleIds = _hubState.value.feedPosts.map { it.id }
            if (currentlyVisibleIds.isNotEmpty()) {
                InstagramClient.recordSeenFeedPosts(session.dsUserId, currentlyVisibleIds, activeVariant)
            }
        }

        feedLoadMoreJob?.cancel()
        feedRefreshJob?.cancel()
        val gen = ++feedGeneration

        _hubState.update {
            it.copy(
                isFeedLoading = true,
                isFeedLoadingMore = false,
                feedIssue = InstagramUiIssue()
            )
        }

        feedRefreshJob = viewModelScope.launch {
            val feedRes = InstagramClient.fetchTimelineFeed(
                session = session,
                maxId = null,
                variant = activeVariant,
                isPullToRefresh = isPullToRefresh
            )
            if (gen != feedGeneration) return@launch
            when (feedRes) {
                is InstagramApiResult.Success -> {
                    feedCachedAtMs = System.currentTimeMillis()
                    InstagramClient.markCacheUpdated()
                    val incoming = feedRes.data.items
                    var keptExisting = false
                    _hubState.update { current ->
                        if (incoming.isEmpty() && current.feedPosts.isNotEmpty()) {
                            keptExisting = true
                            current.copy(
                                isFeedLoading = false,
                                hasLoadedFeedOnce = true,
                                feedIssue = InstagramUiIssue()
                            )
                        } else {
                            variantFeedCache[activeVariant] = CachedVariantFeed(
                                posts = incoming,
                                nextMaxId = feedRes.data.nextMaxId,
                                moreAvailable = feedRes.data.moreAvailable,
                                hasLoadedOnce = true
                            )
                            current.copy(
                                feedPosts = incoming,
                                feedNextMaxId = feedRes.data.nextMaxId,
                                feedMoreAvailable = feedRes.data.moreAvailable,
                                isFeedLoading = false,
                                hasLoadedFeedOnce = true,
                                feedIssue = InstagramUiIssue()
                            )
                        }
                    }
                    if (activeVariant == InstagramFeedVariant.HOME) {
                        scheduleSnapshotSave()
                    }
                    if (keptExisting) {
                        Toast.makeText(
                            appContext,
                            "Instagram returned no new posts right now.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                else -> {
                    val issue = mapIssue(feedRes)
                    _hubState.update {
                        it.copy(
                            isFeedLoading = false,
                            hasLoadedFeedOnce = true,
                            feedIssue = issue
                        )
                    }
                }
            }
        }
    }

    fun refreshStoriesOnly() {
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn || _hubState.value.isStoriesLoading) return
        val gen = feedGeneration
        storiesRefreshJob?.cancel()
        storiesRefreshJob = viewModelScope.launch {
            _hubState.update { it.copy(isStoriesLoading = true, storiesError = null) }
            when (val storiesRes = InstagramClient.fetchStoriesTray(session)) {
                is InstagramApiResult.Success -> {
                    if (gen != feedGeneration) return@launch
                    feedCachedAtMs = System.currentTimeMillis()
                    InstagramClient.markCacheUpdated()
                    _hubState.update {
                        it.copy(
                            storyReels = storiesRes.data,
                            isStoriesLoading = false,
                            storiesError = null
                        )
                    }
                    scheduleSnapshotSave()
                }
                else -> {
                    if (gen != feedGeneration) return@launch
                    val issue = mapIssue(storiesRes)
                    _hubState.update {
                        it.copy(
                            isStoriesLoading = false,
                            storiesError = issue.message
                        )
                    }
                }
            }
        }
    }

    fun loadMoreFeed() {
        val state = _hubState.value
        val activeSession = InstagramSessionStore.load(appContext)
        if (!activeSession.isLoggedIn || state.isFeedLoading || state.isFeedLoadingMore || !state.feedMoreAvailable) return
        val maxId = state.feedNextMaxId?.takeIf { it.isNotBlank() } ?: return
        val activeVariant = state.feedVariant
        val gen = feedGeneration
        feedLoadMoreJob?.cancel()
        val existingIds = state.feedPosts.mapTo(HashSet()) { it.id }
        feedLoadMoreJob = viewModelScope.launch {
            _hubState.update { it.copy(isFeedLoadingMore = true, feedIssue = InstagramUiIssue()) }
            when (
                val res = InstagramClient.fetchTimelineFeed(
                    session = activeSession,
                    maxId = maxId,
                    existingIds = existingIds,
                    variant = activeVariant
                )
            ) {
                is InstagramApiResult.Success -> {
                    if (gen != feedGeneration) return@launch
                    val returnedCursor = res.data.nextMaxId?.takeIf { it.isNotBlank() && it != maxId }
                    _hubState.update { current ->
                        val merged = (current.feedPosts + res.data.items).distinctBy { it.id }
                        val more = res.data.moreAvailable && returnedCursor != null
                        variantFeedCache[activeVariant] = CachedVariantFeed(
                            posts = merged,
                            nextMaxId = returnedCursor,
                            moreAvailable = more,
                            hasLoadedOnce = true
                        )
                        current.copy(
                            feedPosts = merged,
                            feedNextMaxId = returnedCursor,
                            feedMoreAvailable = more,
                            isFeedLoadingMore = false,
                            feedIssue = InstagramUiIssue()
                        )
                    }
                }
                else -> {
                    if (gen != feedGeneration) return@launch
                    _hubState.update { it.copy(isFeedLoadingMore = false, feedIssue = mapIssue(res)) }
                }
            }
        }
    }

    fun refreshSaved(force: Boolean = true) {
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) {
            _hubState.update {
                it.copy(
                    savedIssue = InstagramUiIssue(InstagramIssueKind.AUTH_REQUIRED, "Sign in with Instagram Web to view saved posts."),
                    isSavedLoading = false
                )
            }
            return
        }
        if (!force && _hubState.value.hasLoadedSavedOnce) return

        savedLoadMoreJob?.cancel()
        savedRefreshJob?.cancel()
        val gen = ++savedGeneration

        savedRefreshJob = viewModelScope.launch {
            _hubState.update {
                it.copy(
                    isSavedLoading = true,
                    isSavedLoadingMore = false,
                    savedIssue = InstagramUiIssue()
                )
            }
            when (val res = InstagramClient.fetchSavedPosts(session, maxId = null)) {
                is InstagramApiResult.Success -> {
                    if (gen != savedGeneration) return@launch
                    savedCachedAtMs = System.currentTimeMillis()
                    InstagramClient.markCacheUpdated()
                    _hubState.update {
                        it.copy(
                            savedPosts = res.data.items,
                            savedNextMaxId = res.data.nextMaxId,
                            savedMoreAvailable = res.data.moreAvailable,
                            isSavedLoading = false,
                            hasLoadedSavedOnce = true,
                            savedIssue = InstagramUiIssue()
                        )
                    }
                    scheduleSnapshotSave()
                }
                else -> {
                    if (gen != savedGeneration) return@launch
                    _hubState.update {
                        it.copy(
                            isSavedLoading = false,
                            hasLoadedSavedOnce = true,
                            savedIssue = mapIssue(res)
                        )
                    }
                }
            }
        }
    }

    fun loadMoreSaved() {
        val state = _hubState.value
        val activeSession = InstagramSessionStore.load(appContext)
        if (!activeSession.isLoggedIn || state.isSavedLoading || state.isSavedLoadingMore || !state.savedMoreAvailable) return
        val maxId = state.savedNextMaxId?.takeIf { it.isNotBlank() } ?: return
        val gen = savedGeneration
        savedLoadMoreJob?.cancel()
        savedLoadMoreJob = viewModelScope.launch {
            _hubState.update { it.copy(isSavedLoadingMore = true, savedIssue = InstagramUiIssue()) }
            when (val res = InstagramClient.fetchSavedPosts(activeSession, maxId = maxId)) {
                is InstagramApiResult.Success -> {
                    if (gen != savedGeneration) return@launch
                    val returnedCursor = res.data.nextMaxId?.takeIf { it.isNotBlank() && it != maxId }
                    _hubState.update { current ->
                        current.copy(
                            savedPosts = (current.savedPosts + res.data.items).distinctBy { it.id },
                            savedNextMaxId = returnedCursor,
                            savedMoreAvailable = res.data.moreAvailable && returnedCursor != null,
                            isSavedLoadingMore = false,
                            savedIssue = InstagramUiIssue()
                        )
                    }
                }
                else -> {
                    if (gen != savedGeneration) return@launch
                    _hubState.update { it.copy(isSavedLoadingMore = false, savedIssue = mapIssue(res)) }
                }
            }
        }
    }

    fun openStoryForUser(user: InstagramUser, existingReel: InstagramStoryReel? = null, forceRefresh: Boolean = false) {
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) return
        val reel = existingReel ?: _hubState.value.storyReels.firstOrNull { it.user.id == user.id }
            ?: InstagramStoryReel(user = user)
        if (!forceRefresh && reel.items.isNotEmpty()) {
            _hubState.update {
                it.copy(
                    activeStoryReel = reel,
                    activeStoryItems = reel.items,
                    isLoadingStoryItems = false,
                    storyError = null
                )
            }
            markStoryReelSeen(reel.user.id)
            return
        }
        storyLoadJob?.cancel()
        _hubState.update {
            it.copy(
                activeStoryReel = reel,
                activeStoryItems = emptyList(),
                isLoadingStoryItems = true,
                storyError = null
            )
        }
        storyLoadJob = viewModelScope.launch {
            when (val res = InstagramClient.fetchStoryReelMedia(session, reel.user.id, reel.user.username)) {
                is InstagramApiResult.Success -> {
                    if (_hubState.value.activeStoryReel?.user?.id == reel.user.id) {
                        _hubState.update { state ->
                            val updatedTray = state.storyReels.map { r ->
                                if (r.user.id == reel.user.id) r.copy(items = res.data) else r
                            }
                            state.copy(
                                storyReels = updatedTray,
                                activeStoryItems = res.data,
                                isLoadingStoryItems = false,
                                storyError = if (res.data.isEmpty()) "No active stories available." else null
                            )
                        }
                        if (res.data.isNotEmpty()) {
                            markStoryReelSeen(reel.user.id)
                        }
                    }
                }
                else -> {
                    if (_hubState.value.activeStoryReel?.user?.id == reel.user.id) {
                        val issue = mapIssue(res)
                        _hubState.update {
                            it.copy(
                                isLoadingStoryItems = false,
                                storyError = issue.message
                            )
                        }
                    }
                }
            }
        }
    }

    fun retryActiveStory() {
        val reel = _hubState.value.activeStoryReel ?: return
        openStoryForUser(reel.user, reel.copy(items = emptyList()), forceRefresh = true)
    }

    fun openNextStoryReel(): Boolean {
        val state = _hubState.value
        val activeId = state.activeStoryReel?.user?.id ?: return false
        val idx = state.storyReels.indexOfFirst { it.user.id == activeId }
        if (idx < 0 || idx + 1 >= state.storyReels.size) {
            dismissStoryViewer()
            return false
        }
        val next = state.storyReels[idx + 1]
        openStoryForUser(next.user, next)
        return true
    }

    fun markStoryReelSeen(userId: String) {
        _hubState.update { state ->
            val updated = state.storyReels.map { reel ->
                if (reel.user.id == userId && reel.latestReelMedia > reel.seen) {
                    reel.copy(seen = reel.latestReelMedia)
                } else {
                    reel
                }
            }
            val updatedActive = state.activeStoryReel?.let { active ->
                if (active.user.id == userId && active.latestReelMedia > active.seen) {
                    active.copy(seen = active.latestReelMedia)
                } else active
            }
            state.copy(storyReels = updated, activeStoryReel = updatedActive)
        }
    }

    fun upgradeStoryMediaIfNeeded(reelUserId: String, item: InstagramStoryItem) {
        if (!item.isVideo || item.dashManifest.isNotBlank() || item.id.isBlank()) return
        val cooldownUntil = failedStoryUpgradeCooldownMs[item.id] ?: 0L
        if (System.currentTimeMillis() < cooldownUntil) return
        if (!upgradedStoryIds.add(item.id)) return
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) {
            upgradedStoryIds.remove(item.id)
            return
        }

        viewModelScope.launch {
            val res = InstagramClient.fetchMediaInfo(session, item.id)
            if (res is InstagramApiResult.Success) {
                failedStoryUpgradeCooldownMs.remove(item.id)
                val upgradedMedia = res.data.mediaItems.firstOrNull { it.isVideo }
                val newDash = upgradedMedia?.dashManifest.orEmpty()
                val newVideo = upgradedMedia?.videoUrl.orEmpty()
                if (newDash.isNotBlank() || newVideo.isNotBlank()) {
                    _hubState.update { state ->
                        val updatedItems = if (state.activeStoryReel?.user?.id == reelUserId) {
                            state.activeStoryItems.map { s ->
                                if (s.id == item.id) {
                                    s.copy(
                                        dashManifest = newDash.ifBlank { s.dashManifest },
                                        videoUrl = newVideo.ifBlank { s.videoUrl }
                                    )
                                } else s
                            }
                        } else state.activeStoryItems
                        val updatedTray = state.storyReels.map { r ->
                            if (r.user.id == reelUserId) {
                                r.copy(
                                    items = r.items.map { s ->
                                        if (s.id == item.id) {
                                            s.copy(
                                                dashManifest = newDash.ifBlank { s.dashManifest },
                                                videoUrl = newVideo.ifBlank { s.videoUrl }
                                            )
                                        } else s
                                    }
                                )
                            } else r
                        }
                        state.copy(activeStoryItems = updatedItems, storyReels = updatedTray)
                    }
                }
            } else {
                failedStoryUpgradeCooldownMs[item.id] = System.currentTimeMillis() + MEDIA_UPGRADE_FAIL_COOLDOWN_MS
                upgradedStoryIds.remove(item.id)
            }
        }
    }

    fun dismissStoryViewer() {
        storyLoadJob?.cancel()
        _hubState.update {
            it.copy(
                activeStoryReel = null,
                activeStoryItems = emptyList(),
                isLoadingStoryItems = false,
                storyError = null
            )
        }
    }

    private fun canonicalProfileKey(rawUsername: String, session: InstagramSession): String {
        val cleaned = rawUsername.trim().removePrefix("@").lowercase()
        if (cleaned.isBlank()) return ""
        return if (cleaned == "me" || (session.dsUserId.isNotBlank() && cleaned == session.dsUserId)) {
            session.username.lowercase().ifBlank { cleaned }
        } else {
            cleaned
        }
    }

    private fun putProfileState(key: String, value: InstagramProfileUiState) {
        val keysToEvict = synchronized(profileOrder) {
            profileOrder.remove(key)
            profileOrder.addLast(key)
            val evictedList = mutableListOf<String>()
            while (profileOrder.size > MAX_CACHED_PROFILES) {
                val evicted = profileOrder.removeFirst()
                if (evicted != key) {
                    evictedList.add(evicted)
                }
            }
            evictedList
        }
        _profileStates.update { map ->
            val mutable = map.toMutableMap()
            keysToEvict.forEach { mutable.remove(it) }
            mutable[key] = value
            mutable
        }
    }

    fun resolveProfileStateKey(rawUsername: String): String {
        val session = InstagramSessionStore.load(appContext)
        return canonicalProfileKey(rawUsername, session)
    }

    fun loadProfile(rawUsername: String, force: Boolean = false) {
        val session = InstagramSessionStore.load(appContext)
        val rawKey = rawUsername.trim().removePrefix("@").lowercase()
        val key = canonicalProfileKey(rawUsername, session)
        if (rawKey.isBlank()) {
            putProfileState(
                "",
                InstagramProfileUiState(
                    username = "",
                    isLoading = false,
                    issue = InstagramUiIssue(InstagramIssueKind.ERROR, "Invalid Instagram username.")
                )
            )
            return
        }
        if (!session.isLoggedIn) {
            putProfileState(
                key,
                InstagramProfileUiState(
                    username = key,
                    issue = InstagramUiIssue(InstagramIssueKind.AUTH_REQUIRED, "Sign in with Instagram Web to view @$key.")
                )
            )
            return
        }
        purgeExpiredCacheIfNeeded()
        val existing = _profileStates.value[key]
        if (!force && existing != null && (existing.isLoading || existing.user != null)) return

        if (force) {
            existing?.posts?.forEach { upgradedMediaIds.remove(it.id); failedMediaUpgradeCooldownMs.remove(it.id) }
            existing?.reels?.forEach { upgradedMediaIds.remove(it.id); failedMediaUpgradeCooldownMs.remove(it.id) }
        }
        profileLoadMoreJobs[key]?.cancel()
        profileLoadJobs[key]?.cancel()
        val gen = (profileLoadGenerations[key] ?: 0L) + 1L
        profileLoadGenerations[key] = gen
        profileLoadJobs[key] = viewModelScope.launch {
            val cur = _profileStates.value[key] ?: InstagramProfileUiState(username = key)
            putProfileState(key, cur.copy(isLoading = true, isLoadingMore = false, issue = InstagramUiIssue()))
            when (val res = InstagramClient.fetchUserProfile(session, key)) {
                is InstagramApiResult.Success -> {
                    if (profileLoadGenerations[key] != gen) return@launch
                    val resolvedUser = res.data.user
                    val resolvedKey = if (resolvedUser.id == session.dsUserId &&
                        key == "me" &&
                        resolvedUser.username.isNotBlank()
                    ) {
                        resolvedUser.username.trim().lowercase()
                    } else {
                        key
                    }
                    val prev = _profileStates.value[key]
                    synchronized(profileCachedAtMs) {
                        profileCachedAtMs[resolvedKey] = System.currentTimeMillis()
                    }
                    InstagramClient.markCacheUpdated()
                    val existingTrayReel = _hubState.value.storyReels.firstOrNull { it.user.id == resolvedUser.id }
                    val effectiveStoryReel = existingTrayReel ?: prev?.storyReel?.takeIf { it.user.id == resolvedUser.id }
                    val enrichedUser = if (effectiveStoryReel != null &&
                        (effectiveStoryReel.items.isNotEmpty() || effectiveStoryReel.latestReelMedia > 0L)
                    ) {
                        resolvedUser.copy(hasActiveStory = true)
                    } else {
                        resolvedUser
                    }
                    val newState = InstagramProfileUiState(
                        username = enrichedUser.username.ifBlank { resolvedKey },
                        user = enrichedUser,
                        storyReel = effectiveStoryReel,
                        posts = res.data.posts,
                        nextMaxId = res.data.nextMaxId,
                        moreAvailable = res.data.moreAvailable,
                        postsError = res.data.postsError,
                        reels = prev?.reels.orEmpty(),
                        reelsNextMaxId = prev?.reelsNextMaxId,
                        reelsMoreAvailable = prev?.reelsMoreAvailable == true,
                        hasLoadedReelsOnce = if (force) false else (prev?.hasLoadedReelsOnce == true),
                        isLoading = false,
                        issue = InstagramUiIssue()
                    )
                    // Populate the resolved username key before updating account identity so UI stays bound without re-fetching
                    putProfileState(resolvedKey, newState)
                    if (resolvedKey != key) {
                        putProfileState(key, newState)
                    }
                    if (enrichedUser.id == session.dsUserId && session.username.isBlank() && enrichedUser.username.isNotBlank()) {
                        InstagramSessionStore.updateAccountIdentity(
                            context = appContext,
                            username = enrichedUser.username,
                            fullName = enrichedUser.fullName,
                            profilePicUrl = enrichedUser.profilePicUrl
                        )
                    }
                    val canCheckStories = enrichedUser.id.isNotBlank() &&
                        (!enrichedUser.isPrivate || enrichedUser.id == session.dsUserId || enrichedUser.isFollowedByViewer)
                    if (canCheckStories && (force || effectiveStoryReel?.items.isNullOrEmpty())) {
                        refreshProfileStory(resolvedKey, key, session, enrichedUser, gen)
                    }
                }
                else -> {
                    if (profileLoadGenerations[key] != gen) return@launch
                    val issue = mapIssue(res)
                    val curState = _profileStates.value[key] ?: InstagramProfileUiState(username = key)
                    putProfileState(key, curState.copy(isLoading = false, issue = issue))
                }
            }
        }
    }

    private fun refreshProfileStory(
        resolvedKey: String,
        aliasKey: String,
        session: InstagramSession,
        user: InstagramUser,
        expectedGen: Long
    ) {
        profileStoryJobs[resolvedKey]?.cancel()
        profileStoryJobs[resolvedKey] = viewModelScope.launch {
            val res = InstagramClient.fetchStoryReelMedia(session, user.id, user.username)
            if (profileLoadGenerations[aliasKey] != expectedGen && profileLoadGenerations[resolvedKey] != expectedGen) {
                return@launch
            }
            if (res is InstagramApiResult.Success) {
                val items = res.data
                if (items.isNotEmpty()) {
                    val latestTaken = items.maxOfOrNull { it.takenAtSeconds } ?: 0L
                    val existingTray = _hubState.value.storyReels.firstOrNull { it.user.id == user.id }
                    val updatedUser = user.copy(hasActiveStory = true)
                    val builtReel = (existingTray ?: InstagramStoryReel(user = updatedUser)).copy(
                        user = updatedUser,
                        items = items,
                        latestReelMedia = maxOf(existingTray?.latestReelMedia ?: 0L, latestTaken)
                    )
                    _profileStates.update { map ->
                        val mutable = map.toMutableMap()
                        listOf(resolvedKey, aliasKey).distinct().forEach { k ->
                            val cur = mutable[k] ?: return@forEach
                            if (cur.user?.id == user.id) {
                                mutable[k] = cur.copy(user = updatedUser, storyReel = builtReel)
                            }
                        }
                        mutable
                    }
                    _hubState.update { state ->
                        if (state.storyReels.any { it.user.id == user.id }) {
                            state.copy(storyReels = state.storyReels.map { if (it.user.id == user.id) builtReel else it })
                        } else {
                            state
                        }
                    }
                } else {
                    _profileStates.update { map ->
                        val mutable = map.toMutableMap()
                        listOf(resolvedKey, aliasKey).distinct().forEach { k ->
                            val cur = mutable[k] ?: return@forEach
                            if (cur.user?.id == user.id) {
                                mutable[k] = cur.copy(
                                    user = cur.user.copy(hasActiveStory = false),
                                    storyReel = null
                                )
                            }
                        }
                        mutable
                    }
                }
            }
        }
    }

    fun loadMoreProfilePosts(rawUsername: String) {
        val session = InstagramSessionStore.load(appContext)
        val key = canonicalProfileKey(rawUsername, session)
        val state = _profileStates.value[key] ?: return
        val userId = state.user?.id?.takeIf { it.isNotBlank() } ?: return
        val maxId = state.nextMaxId?.takeIf { it.isNotBlank() } ?: return
        if (state.isLoading || state.isLoadingMore || !state.moreAvailable || !session.isLoggedIn) return

        profileLoadMoreJobs[key]?.cancel()
        val existingIds = state.posts.mapTo(HashSet()) { it.id }
        profileLoadMoreJobs[key] = viewModelScope.launch {
            _profileStates.update { map ->
                val cur = map[key] ?: return@update map
                map + (key to cur.copy(isLoadingMore = true, issue = InstagramUiIssue(), postsError = null))
            }
            when (val res = InstagramClient.fetchUserPosts(session, userId, maxId, state.user.username, fallbackOwner = state.user, existingIds = existingIds)) {
                is InstagramApiResult.Success -> {
                    val returnedCursor = res.data.nextMaxId?.takeIf { it.isNotBlank() && it != maxId }
                    _profileStates.update { map ->
                        val cur = map[key] ?: return@update map
                        map + (key to cur.copy(
                            posts = (cur.posts + res.data.items).distinctBy { it.id },
                            nextMaxId = returnedCursor,
                            moreAvailable = res.data.moreAvailable && returnedCursor != null,
                            isLoadingMore = false,
                            issue = InstagramUiIssue(),
                            postsError = null
                        ))
                    }
                }
                else -> {
                    val issue = mapIssue(res)
                    _profileStates.update { map ->
                        val cur = map[key] ?: return@update map
                        map + (key to cur.copy(isLoadingMore = false, issue = issue))
                    }
                }
            }
        }
    }

    fun loadProfileReels(rawUsername: String, force: Boolean = false) {
        val session = InstagramSessionStore.load(appContext)
        val key = canonicalProfileKey(rawUsername, session)
        val state = _profileStates.value[key] ?: return
        val user = state.user ?: return
        if (user.id.isBlank() || (user.isPrivate && user.id != session.dsUserId && !user.isFollowedByViewer)) return
        if (!force && (state.isReelsLoading || state.hasLoadedReelsOnce)) return
        if (!session.isLoggedIn) return

        profileReelsJobs[key]?.cancel()
        profileReelsJobs[key] = viewModelScope.launch {
            _profileStates.update { map ->
                val cur = map[key] ?: return@update map
                map + (key to cur.copy(isReelsLoading = true, reelsError = null))
            }
            when (val res = InstagramClient.fetchUserReels(session, user.id, null, user.username, fallbackOwner = user)) {
                is InstagramApiResult.Success -> {
                    _profileStates.update { map ->
                        val cur = map[key] ?: return@update map
                        map + (key to cur.copy(
                            reels = res.data.items,
                            reelsNextMaxId = res.data.nextMaxId,
                            reelsMoreAvailable = res.data.moreAvailable,
                            isReelsLoading = false,
                            hasLoadedReelsOnce = true,
                            reelsError = null
                        ))
                    }
                }
                else -> {
                    val issue = mapIssue(res)
                    val isFatalIssue = issue.kind == InstagramIssueKind.AUTH_REQUIRED ||
                        issue.kind == InstagramIssueKind.CHALLENGE_REQUIRED ||
                        issue.kind == InstagramIssueKind.RATE_LIMITED
                    _profileStates.update { map ->
                        val cur = map[key] ?: return@update map
                        val fallback = if (isFatalIssue) emptyList() else cur.posts.filter { it.isReel || it.isVideo }
                        map + (key to cur.copy(
                            reels = if (fallback.isNotEmpty()) fallback else cur.reels,
                            isReelsLoading = false,
                            hasLoadedReelsOnce = !isFatalIssue,
                            reelsError = if (isFatalIssue || fallback.isEmpty()) issue.message else null
                        ))
                    }
                }
            }
        }
    }

    fun loadMoreProfileReels(rawUsername: String) {
        val session = InstagramSessionStore.load(appContext)
        val key = canonicalProfileKey(rawUsername, session)
        val state = _profileStates.value[key] ?: return
        val user = state.user ?: return
        val maxId = state.reelsNextMaxId?.takeIf { it.isNotBlank() } ?: return
        if (state.isReelsLoading || state.isReelsLoadingMore || !state.reelsMoreAvailable || !session.isLoggedIn) return

        profileReelsJobs[key]?.cancel()
        profileReelsJobs[key] = viewModelScope.launch {
            _profileStates.update { map ->
                val cur = map[key] ?: return@update map
                map + (key to cur.copy(isReelsLoadingMore = true, reelsError = null))
            }
            when (val res = InstagramClient.fetchUserReels(session, user.id, maxId, user.username, fallbackOwner = user)) {
                is InstagramApiResult.Success -> {
                    val returnedCursor = res.data.nextMaxId?.takeIf { it.isNotBlank() && it != maxId }
                    _profileStates.update { map ->
                        val cur = map[key] ?: return@update map
                        map + (key to cur.copy(
                            reels = (cur.reels + res.data.items).distinctBy { it.id },
                            reelsNextMaxId = returnedCursor,
                            reelsMoreAvailable = res.data.moreAvailable && returnedCursor != null,
                            isReelsLoadingMore = false,
                            reelsError = null
                        ))
                    }
                }
                else -> {
                    val issue = mapIssue(res)
                    _profileStates.update { map ->
                        val cur = map[key] ?: return@update map
                        map + (key to cur.copy(isReelsLoadingMore = false, reelsError = issue.message))
                    }
                }
            }
        }
    }

    private fun applySavedState(post: InstagramPost, isSaved: Boolean, insertIndex: Int = 0) {
        _hubState.update { state ->
            val updatedFeed = state.feedPosts.map { p ->
                if (p.id == post.id) p.copy(hasSaved = isSaved) else p
            }
            val updatedSaved = if (isSaved) {
                if (state.hasLoadedSavedOnce || state.savedPosts.isNotEmpty()) {
                    val without = state.savedPosts.filterNot { it.id == post.id }
                    val safeIdx = insertIndex.coerceIn(0, without.size)
                    without.toMutableList().apply { add(safeIdx, post.copy(hasSaved = true)) }
                } else {
                    state.savedPosts
                }
            } else {
                state.savedPosts.filterNot { it.id == post.id }
            }
            state.copy(feedPosts = updatedFeed, savedPosts = updatedSaved)
        }
        // Keep inactive feed variants (For you / Following / Favorites) in sync too
        variantFeedCache.keys.toList().forEach { variant ->
            val cached = variantFeedCache[variant] ?: return@forEach
            if (cached.posts.any { it.id == post.id }) {
                variantFeedCache[variant] = cached.copy(
                    posts = cached.posts.map { p -> if (p.id == post.id) p.copy(hasSaved = isSaved) else p }
                )
            }
        }
        _profileStates.update { map ->
            var changed = false
            val updated = map.mapValues { (_, profile) ->
                val hasInPosts = profile.posts.any { it.id == post.id }
                val hasInReels = profile.reels.any { it.id == post.id }
                if (!hasInPosts && !hasInReels) {
                    profile
                } else {
                    changed = true
                    profile.copy(
                        posts = if (hasInPosts) profile.posts.map { p -> if (p.id == post.id) p.copy(hasSaved = isSaved) else p } else profile.posts,
                        reels = if (hasInReels) profile.reels.map { p -> if (p.id == post.id) p.copy(hasSaved = isSaved) else p } else profile.reels
                    )
                }
            }
            if (changed) updated else map
        }
    }

    fun toggleBookmark(post: InstagramPost) {
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) {
            Toast.makeText(appContext, "Sign in with Instagram first", Toast.LENGTH_SHORT).show()
            return
        }
        if (post.id in _hubState.value.togglingSaveIds) return
        val previousSaved = post.hasSaved
        val targetSaved = !previousSaved
        val originalSavedIndex = _hubState.value.savedPosts.indexOfFirst { it.id == post.id }.let { if (it >= 0) it else 0 }

        // Optimistic 0ms UI update across feed, saved, viewer, and profiles
        _hubState.update { it.copy(togglingSaveIds = it.togglingSaveIds + post.id) }
        applySavedState(post, targetSaved)

        viewModelScope.launch {
            when (val res = InstagramClient.toggleSavePost(session, post.id, targetSaved, shortcode = post.code, ownerId = post.owner.id)) {
                is InstagramApiResult.Success -> {
                    val nowSaved = res.data
                    if (nowSaved != targetSaved) {
                        applySavedState(post, nowSaved, originalSavedIndex)
                    }
                    _hubState.update { it.copy(togglingSaveIds = it.togglingSaveIds - post.id) }
                    scheduleSnapshotSave()
                    Toast.makeText(
                        appContext,
                        if (nowSaved) "Saved to Instagram bookmarks" else "Removed from Instagram bookmarks",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                else -> {
                    // Roll back only this post's state so concurrent bookmark updates on other posts are never resurrected
                    applySavedState(post, previousSaved, originalSavedIndex)
                    _hubState.update { state ->
                        state.copy(togglingSaveIds = state.togglingSaveIds - post.id)
                    }
                    val issue = mapIssue(res)
                    Toast.makeText(appContext, issue.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun upgradePostMediaIfNeeded(post: InstagramPost) {
        val needsUpgrade = post.mediaItems.any { it.isVideo && it.dashManifest.isBlank() }
        if (!needsUpgrade) return
        val cooldownUntil = failedMediaUpgradeCooldownMs[post.id] ?: 0L
        if (System.currentTimeMillis() < cooldownUntil) return
        if (!upgradedMediaIds.add(post.id)) return
        val session = InstagramSessionStore.load(appContext)
        if (!session.isLoggedIn) {
            upgradedMediaIds.remove(post.id)
            return
        }

        viewModelScope.launch {
            val res = InstagramClient.fetchMediaInfo(session, post.id)
            if (res is InstagramApiResult.Success) {
                failedMediaUpgradeCooldownMs.remove(post.id)
                val upgraded = res.data
                // Merge richer media info into existing post without dropping local state/hasSaved/owner details
                _hubState.update { state ->
                    val inFeed = state.feedPosts.any { it.id == post.id }
                    val inSaved = state.savedPosts.any { it.id == post.id }
                    if (!inFeed && !inSaved) return@update state
                    state.copy(
                        feedPosts = if (inFeed) state.feedPosts.map { existing ->
                            if (existing.id == post.id) mergeUpgradedPost(existing, upgraded) else existing
                        } else state.feedPosts,
                        savedPosts = if (inSaved) state.savedPosts.map { existing ->
                            if (existing.id == post.id) mergeUpgradedPost(existing, upgraded) else existing
                        } else state.savedPosts
                    )
                }
                variantFeedCache.keys.toList().forEach { variant ->
                    val cached = variantFeedCache[variant] ?: return@forEach
                    if (cached.posts.any { it.id == post.id }) {
                        variantFeedCache[variant] = cached.copy(
                            posts = cached.posts.map { existing ->
                                if (existing.id == post.id) mergeUpgradedPost(existing, upgraded) else existing
                            }
                        )
                    }
                }
                _profileStates.update { map ->
                    var changed = false
                    val updated = map.mapValues { (_, profile) ->
                        val hasInPosts = profile.posts.any { it.id == post.id }
                        val hasInReels = profile.reels.any { it.id == post.id }
                        if (!hasInPosts && !hasInReels) {
                            profile
                        } else {
                            changed = true
                            profile.copy(
                                posts = if (hasInPosts) profile.posts.map { existing ->
                                    if (existing.id == post.id) mergeUpgradedPost(existing, upgraded) else existing
                                } else profile.posts,
                                reels = if (hasInReels) profile.reels.map { existing ->
                                    if (existing.id == post.id) mergeUpgradedPost(existing, upgraded) else existing
                                } else profile.reels
                            )
                        }
                    }
                    if (changed) updated else map
                }
            } else {
                failedMediaUpgradeCooldownMs[post.id] = System.currentTimeMillis() + MEDIA_UPGRADE_FAIL_COOLDOWN_MS
                upgradedMediaIds.remove(post.id)
            }
        }
    }

    private fun mergeUpgradedPost(existing: InstagramPost, upgraded: InstagramPost): InstagramPost {
        val mergedMedia = if (upgraded.mediaItems.size == existing.mediaItems.size) {
            existing.mediaItems.zip(upgraded.mediaItems) { oldItem, newItem ->
                oldItem.copy(
                    imageUrl = newItem.imageUrl.ifBlank { oldItem.imageUrl },
                    thumbUrl = newItem.thumbUrl.ifBlank { oldItem.thumbUrl },
                    videoUrl = newItem.videoUrl.ifBlank { oldItem.videoUrl },
                    dashManifest = newItem.dashManifest.ifBlank { oldItem.dashManifest },
                    width = if (newItem.width > 1) newItem.width else oldItem.width,
                    height = if (newItem.height > 1) newItem.height else oldItem.height
                )
            }
        } else if (upgraded.mediaItems.isNotEmpty()) {
            upgraded.mediaItems
        } else {
            existing.mediaItems
        }
        return existing.copy(
            mediaItems = mergedMedia,
            caption = existing.caption.ifBlank { upgraded.caption },
            productType = existing.productType.ifBlank { upgraded.productType },
            likeCount = maxOf(existing.likeCount, upgraded.likeCount),
            commentCount = maxOf(existing.commentCount, upgraded.commentCount),
            shareCount = maxOf(existing.shareCount, upgraded.shareCount),
            owner = existing.owner.copy(
                fullName = existing.owner.fullName.ifBlank { upgraded.owner.fullName },
                profilePicUrl = existing.owner.profilePicUrl.ifBlank { upgraded.owner.profilePicUrl },
                hasActiveStory = existing.owner.hasActiveStory || upgraded.owner.hasActiveStory
            )
        )
    }

    private fun mapIssue(result: InstagramApiResult<*>): InstagramUiIssue {
        return when (result) {
            is InstagramApiResult.AuthRequired -> InstagramUiIssue(InstagramIssueKind.AUTH_REQUIRED, result.message)
            is InstagramApiResult.ChallengeRequired -> InstagramUiIssue(
                kind = InstagramIssueKind.CHALLENGE_REQUIRED,
                message = result.message,
                challengeUrl = result.challengeUrl
            )
            is InstagramApiResult.RateLimited -> InstagramUiIssue(InstagramIssueKind.RATE_LIMITED, result.message)
            is InstagramApiResult.Error -> InstagramUiIssue(InstagramIssueKind.ERROR, result.message)
            is InstagramApiResult.Success -> InstagramUiIssue()
        }
    }
}
