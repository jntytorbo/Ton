package com.example.data.util

import android.content.Context
import com.example.data.local.entity.ActorEntity
import com.example.data.local.entity.LinkEntity
import com.example.data.local.entity.SettingsEntity
import com.example.data.local.entity.StudioEntity
import com.example.network.CloudVaultProbeResult
import com.example.network.KanimeSavedItem
import com.example.network.OnlyhavenCreator
import com.example.network.OnlyhavenSavedPost
import com.example.network.SexMexScraper
import com.example.network.StashScene
import com.example.network.SupabaseCloudVaultMeta
import com.example.network.SupabaseRemoteSnapshot
import com.example.network.kstreamScraper
import com.example.util.DecodedBackupData
import com.example.util.VaultUiPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.zip.Deflater
import kotlin.math.abs

object VaultSnapshotReason {
    const val BEFORE_UPLOAD = "BEFORE_UPLOAD"
    const val BEFORE_RESTORE = "BEFORE_RESTORE"
    const val BEFORE_SMART_MERGE = "BEFORE_SMART_MERGE"
    const val CLOUD_PREVIOUS = "CLOUD_PREVIOUS"
    const val MANUAL = "MANUAL"

    fun labelFor(reason: String): String = when (reason) {
        BEFORE_UPLOAD -> "Auto before upload"
        BEFORE_RESTORE -> "Auto before restore"
        BEFORE_SMART_MERGE -> "Auto before smart merge"
        CLOUD_PREVIOUS -> "Previous cloud copy"
        MANUAL -> "Manual restore point"
        else -> "Saved snapshot"
    }
}

data class VaultSnapshotEntry(
    val id: String,
    val userId: String,
    val createdAtMs: Long,
    val reason: String,
    val source: String, // "LOCAL" or "CLOUD"
    val payloadHash: String,
    val compressedBytes: Int,
    val itemsCount: Int,
    val linksCount: Int,
    val actorsCount: Int,
    val studiosCount: Int,
    val savedScenesCount: Int,
    val historyCount: Int,
    val payload: String
)

data class SupabaseSyncConflictPrompt(
    val reason: String,
    val localItemsCount: Int,
    val localRealItemsCount: Int,
    val remoteItemsCount: Int,
    val remoteCompressedBytes: Int,
    val remoteUpdatedAtMs: Long,
    val remotePayloadHash: String,
    val isInitialRestorePending: Boolean
)

sealed class CloudUploadSafetyDecision {
    object AllowUpload : CloudUploadSafetyDecision()
    object SkipIdentical : CloudUploadSafetyDecision()
    data class PullMergeBeforeUpload(val reason: String) : CloudUploadSafetyDecision()
    data class BlockSilentWipeRisk(
        val reason: String,
        val localItemsCount: Int,
        val remoteItemsCount: Int
    ) : CloudUploadSafetyDecision()

    data class RequireUserConfirmation(val conflict: SupabaseSyncConflictPrompt) : CloudUploadSafetyDecision()
}

data class MergedVaultResult(
    val mergedData: DecodedBackupData,
    val addedFromRemoteCount: Int,
    val preservedLocalCount: Int
)

object CloudSyncSafetyEngine {

    private val sampleActorById: Map<String, ActorEntity> by lazy {
        SampleTestDataset.sampleActors.associateBy { it.id }
    }

    private val sampleStudioById: Map<String, StudioEntity> by lazy {
        SampleTestDataset.sampleStudios.associateBy { it.id }
    }

    private val sampleSceneById: Map<String, LinkEntity> by lazy {
        SampleTestDataset.sampleScenes.associateBy { it.id }
    }

    val sampleActorIds: Set<String> by lazy { sampleActorById.keys }

    val sampleStudioIds: Set<String> by lazy { sampleStudioById.keys }

    val sampleSceneIds: Set<String> by lazy { sampleSceneById.keys }

    private fun normNullable(value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() }

    private fun hasCustomActorName(actor: ActorEntity): Boolean {
        val orig = actor.originalName?.trim().orEmpty()
        val current = actor.name.trim()
        return (orig.isNotEmpty() && current.isNotEmpty() && !current.equals(orig, ignoreCase = true)) ||
            actor.nameUpdatedAt > 0L
    }

    fun hasCustomActorEdits(actor: ActorEntity): Boolean {
        val base = sampleActorById[actor.id] ?: return true
        return actor.imageUrl.isNotBlank() ||
            !actor.originalImageUrl.isNullOrBlank() ||
            !actor.stashDbId.isNullOrBlank() ||
            actor.isJavStash != base.isJavStash ||
            abs(actor.imagePositionX - 50f) > 0.1f ||
            abs(actor.imagePositionY - 0f) > 0.1f ||
            abs(actor.imageZoom - 1.0f) > 0.01f ||
            !actor.instagramUrl.isNullOrBlank() ||
            !actor.twitterUrl.isNullOrBlank() ||
            !actor.onlyFansUrl.isNullOrBlank() ||
            hasCustomActorName(actor) ||
            !actor.name.trim().equals(base.name.trim(), ignoreCase = true)
    }

    fun hasCustomStudioEdits(studio: StudioEntity): Boolean {
        val base = sampleStudioById[studio.id] ?: return true
        return !studio.imageUrl.isNullOrBlank() ||
            !studio.originalImageUrl.isNullOrBlank() ||
            !studio.logoUrl.isNullOrBlank() ||
            !studio.logoBgColor.isNullOrBlank() ||
            !studio.stashDbId.isNullOrBlank() ||
            studio.isJavStash != base.isJavStash ||
            !studio.name.trim().equals(base.name.trim(), ignoreCase = true)
    }

    fun hasCustomSceneEdits(link: LinkEntity): Boolean {
        val base = sampleSceneById[link.id] ?: return true
        val normPartUrls = link.partUrls.map { it.trim() }.filter { it.isNotEmpty() }
        val basePartUrls = base.partUrls.map { it.trim() }.filter { it.isNotEmpty() }
        return normNullable(link.stashDbId) != normNullable(base.stashDbId) ||
            link.title.trim() != base.title.trim() ||
            normNullable(link.urlHD) != normNullable(base.urlHD) ||
            normNullable(link.url4K) != normNullable(base.url4K) ||
            normNullable(link.urlVR) != normNullable(base.urlVR) ||
            normNullable(link.magnet) != normNullable(base.magnet) ||
            normNullable(link.magnet4K) != normNullable(base.magnet4K) ||
            normNullable(link.magnetVR) != normNullable(base.magnetVR) ||
            normNullable(link.torrentUrlHD) != normNullable(base.torrentUrlHD) ||
            normNullable(link.torrentUrl4K) != normNullable(base.torrentUrl4K) ||
            normNullable(link.torrentUrlVR) != normNullable(base.torrentUrlVR) ||
            normNullable(link.torrentSiteName) != normNullable(base.torrentSiteName) ||
            !link.streamMode.trim().equals(base.streamMode.trim(), ignoreCase = true) ||
            normPartUrls != basePartUrls ||
            link.coverImage.trim() != base.coverImage.trim() ||
            abs(link.coverOffset - base.coverOffset) > 0.1f ||
            link.aspectRatio.trim() != base.aspectRatio.trim() ||
            link.galleryUrls != base.galleryUrls ||
            link.originalGalleryUrls != base.originalGalleryUrls ||
            link.qualityPreference.trim() != base.qualityPreference.trim() ||
            normNullable(link.galleryScraperUrl) != normNullable(base.galleryScraperUrl) ||
            link.actorIds != base.actorIds ||
            link.studioIds != base.studioIds ||
            link.assignedDate != base.assignedDate
    }

    /**
     * Strips untouched SampleTestDataset seed rows while preserving every user-authored or user-modified item,
     * plus any sample actor/studio still referenced by a kept link.
     */
    fun stripUntouchedSampleData(data: DecodedBackupData): DecodedBackupData {
        val keptLinks = data.links.filter { hasCustomSceneEdits(it) }
        val editedSampleSceneIds = keptLinks.mapNotNull { link ->
            link.id.trim().takeIf { it in sampleSceneIds }
        }.toSet()
        val keptActorIdsFromLinks = keptLinks.flatMap { it.actorIds }.toSet()
        val keptStudioIdsFromLinks = keptLinks.flatMap { it.studioIds }.toSet()

        val keptActors = data.actors.filter {
            hasCustomActorEdits(it) || it.id in keptActorIdsFromLinks
        }
        val keptStudios = data.studios.filter {
            hasCustomStudioEdits(it) || it.id in keptStudioIdsFromLinks
        }
        val keptBookmarks = data.bookmarkedIds.filterTo(LinkedHashSet()) { rawId ->
            val clean = rawId.trim()
            clean !in sampleSceneIds || clean in editedSampleSceneIds
        }
        val keptSavedScenes = data.savedCatalogScenes.filter { sc ->
            val clean = sc.id.trim()
            clean !in sampleSceneIds || clean in editedSampleSceneIds
        }
        val keptHistory = data.historyScenes.filter { sc ->
            val clean = sc.id.trim()
            clean !in sampleSceneIds || clean in editedSampleSceneIds
        }
        val editedSampleSceneKeys = editedSampleSceneIds.mapTo(HashSet()) {
            WatchProgressPolicy.normalizeSceneKey(it)
        }
        val sampleSceneKeys = sampleSceneIds.mapTo(HashSet()) {
            WatchProgressPolicy.normalizeSceneKey(it)
        }
        val keptWatchProgress = if (data.watchProgress.isEmpty()) {
            emptyMap()
        } else {
            data.watchProgress.filterKeys { rawKey ->
                val clean = WatchProgressPolicy.normalizeSceneKey(rawKey)
                clean.isNotEmpty() && (clean !in sampleSceneKeys || clean in editedSampleSceneKeys)
            }
        }
        return data.copy(
            links = keptLinks,
            actors = keptActors,
            studios = keptStudios,
            bookmarkedIds = keptBookmarks,
            savedCatalogScenes = keptSavedScenes,
            historyScenes = keptHistory,
            watchProgress = keptWatchProgress
        )
    }

    /**
     * Counts user-authored or user-modified records while ignoring untouched SampleTestDataset seed rows.
     * Ensures a fresh app install reports 0 real user items even after initial sample seeding finishes.
     */
    fun computeRealUserItemsCount(
        links: List<LinkEntity>,
        actors: List<ActorEntity>,
        studios: List<StudioEntity>,
        bookmarkedIds: Set<String>,
        savedCatalogScenes: List<StashScene>,
        historyScenes: List<StashScene>,
        savedOnlyhavenCreators: List<OnlyhavenCreator> = emptyList(),
        savedOnlyhavenPosts: List<OnlyhavenSavedPost> = emptyList(),
        savedPawchiveCreators: List<OnlyhavenCreator> = emptyList(),
        savedPawchivePosts: List<OnlyhavenSavedPost> = emptyList(),
        savedKanimeItems: List<KanimeSavedItem> = emptyList(),
        customPornhubCataloguesCount: Int = 0,
        customXhamsterCataloguesCount: Int = 0
    ): Int {
        val editedSampleSceneIds = links.mapNotNull { link ->
            link.id.trim().takeIf { it in sampleSceneIds && hasCustomSceneEdits(link) }
        }.toSet()
        val realLinks = links.count { hasCustomSceneEdits(it) }
        val realActors = actors.count { hasCustomActorEdits(it) }
        val realStudios = studios.count { hasCustomStudioEdits(it) }
        val realBookmarks = bookmarkedIds.count { rawId ->
            val clean = rawId.trim()
            clean !in sampleSceneIds || clean in editedSampleSceneIds
        }
        val realSavedCatalogScenes = savedCatalogScenes.count { sc ->
            val clean = sc.id.trim()
            clean !in sampleSceneIds || clean in editedSampleSceneIds
        }
        val realHistoryScenes = historyScenes.count { sc ->
            val clean = sc.id.trim()
            clean !in sampleSceneIds || clean in editedSampleSceneIds
        }
        return realLinks +
            realActors +
            realStudios +
            realBookmarks +
            realSavedCatalogScenes +
            realHistoryScenes +
            savedOnlyhavenCreators.size +
            savedOnlyhavenPosts.size +
            savedPawchiveCreators.size +
            savedPawchivePosts.size +
            savedKanimeItems.size +
            customPornhubCataloguesCount +
            customXhamsterCataloguesCount
    }

    /**
     * Central Anti-Wipe & Sync Safety Gate evaluated before every Auto Sync or manual Upload.
     */
    fun evaluateUploadSafety(
        isAutoSync: Boolean,
        allowDestructiveOverwrite: Boolean,
        isHydratedForUser: Boolean,
        localTotalItemsCount: Int,
        localRealUserItemsCount: Int,
        localPayloadHash: String,
        lastSyncedCloudHash: String,
        lastKnownCloudItemsCount: Int,
        remoteMeta: SupabaseCloudVaultMeta?,
        remoteFetchSucceeded: Boolean,
        probeResult: CloudVaultProbeResult? = null
    ): CloudUploadSafetyDecision {
        if (allowDestructiveOverwrite) {
            return CloudUploadSafetyDecision.AllowUpload
        }

        if (!remoteFetchSucceeded ||
            probeResult is CloudVaultProbeResult.TransientError ||
            probeResult is CloudVaultProbeResult.AuthExpired
        ) {
            val knownRemote = maxOf(lastKnownCloudItemsCount, 0)
            val errDetail = when (probeResult) {
                is CloudVaultProbeResult.TransientError -> " (${probeResult.message})"
                is CloudVaultProbeResult.AuthExpired -> " (${probeResult.message})"
                else -> ""
            }
            return CloudUploadSafetyDecision.BlockSilentWipeRisk(
                reason = "Auto Sync paused: could not verify your cloud backup over the network$errDetail. Please check your connection and try Restore or Upload.",
                localItemsCount = localTotalItemsCount,
                remoteItemsCount = knownRemote
            )
        }

        // Genuinely empty cloud slot (no backup uploaded yet)
        if (remoteMeta == null || remoteMeta.compressedBytes <= 0 || (remoteMeta.payloadHash.isBlank() && remoteMeta.itemsCount == 0)) {
            // Never silently auto-upload a 0-custom-item fresh/empty install, or overwrite a previously known populated cloud slot
            if (isAutoSync && (localRealUserItemsCount == 0 || lastKnownCloudItemsCount > 0)) {
                return CloudUploadSafetyDecision.BlockSilentWipeRisk(
                    reason = if (lastKnownCloudItemsCount > 0) {
                        "Auto Sync paused: cloud backup previously had $lastKnownCloudItemsCount items but now appears empty. Please verify before uploading."
                    } else {
                        "Auto Sync waiting: add or customize at least one item before creating your first cloud backup."
                    },
                    localItemsCount = localTotalItemsCount,
                    remoteItemsCount = maxOf(lastKnownCloudItemsCount, 0)
                )
            }
            return CloudUploadSafetyDecision.AllowUpload
        }

        if (remoteMeta.payloadHash.isNotBlank() && remoteMeta.payloadHash == localPayloadHash) {
            return CloudUploadSafetyDecision.SkipIdentical
        }

        fun buildConflict(reason: String, initialPending: Boolean): SupabaseSyncConflictPrompt {
            return SupabaseSyncConflictPrompt(
                reason = reason,
                localItemsCount = localTotalItemsCount,
                localRealItemsCount = localRealUserItemsCount,
                remoteItemsCount = remoteMeta.itemsCount,
                remoteCompressedBytes = remoteMeta.compressedBytes,
                remoteUpdatedAtMs = remoteMeta.updatedAtEpochMs,
                remotePayloadHash = remoteMeta.payloadHash,
                isInitialRestorePending = initialPending
            )
        }

        // Gate 1: Fresh install / newly signed-in session has not yet restored or reconciled existing cloud data
        if (!isHydratedForUser) {
            return if (isAutoSync) {
                CloudUploadSafetyDecision.BlockSilentWipeRisk(
                    reason = "Auto Sync blocked until your existing cloud backup (${remoteMeta.itemsCount} items) is restored or merged.",
                    localItemsCount = localTotalItemsCount,
                    remoteItemsCount = remoteMeta.itemsCount
                )
            } else {
                CloudUploadSafetyDecision.RequireUserConfirmation(
                    buildConflict(
                        reason = "Your cloud account already contains ${remoteMeta.itemsCount} items that have not been restored to this install yet.",
                        initialPending = true
                    )
                )
            }
        }

        // Gate 2: Fresh / empty local user library attempting to overwrite a populated cloud backup
        if (localRealUserItemsCount == 0 && remoteMeta.itemsCount > 0) {
            return if (isAutoSync) {
                CloudUploadSafetyDecision.BlockSilentWipeRisk(
                    reason = "Auto Sync paused to protect ${remoteMeta.itemsCount} cloud items from being overwritten by an empty local library.",
                    localItemsCount = localTotalItemsCount,
                    remoteItemsCount = remoteMeta.itemsCount
                )
            } else {
                CloudUploadSafetyDecision.RequireUserConfirmation(
                    buildConflict(
                        reason = "This device has no custom library data yet, while your cloud backup holds ${remoteMeta.itemsCount} items.",
                        initialPending = false
                    )
                )
            }
        }

        // Gate 3: Cloud backup hash changed externally (e.g., from another device or earlier version)
        if (lastSyncedCloudHash.isNotBlank() && remoteMeta.payloadHash.isNotBlank() && remoteMeta.payloadHash != lastSyncedCloudHash) {
            return if (isAutoSync) {
                CloudUploadSafetyDecision.PullMergeBeforeUpload(
                    reason = "Cloud backup has unmerged changes from another device or session — smart merging first."
                )
            } else {
                CloudUploadSafetyDecision.RequireUserConfirmation(
                    buildConflict(
                        reason = "Your cloud backup (${remoteMeta.itemsCount} items) has newer or unmerged changes compared to this device ($localTotalItemsCount items).",
                        initialPending = false
                    )
                )
            }
        }

        // Gate 4: Sudden sharp drop in item count (> 40% drop when cloud had >= 5 items)
        val sharpDropThreshold = (remoteMeta.itemsCount * 0.60).toInt()
        if (remoteMeta.itemsCount >= 5 && localTotalItemsCount < sharpDropThreshold) {
            return if (isAutoSync) {
                CloudUploadSafetyDecision.BlockSilentWipeRisk(
                    reason = "Auto Sync paused: local items ($localTotalItemsCount) dropped sharply below cloud backup (${remoteMeta.itemsCount} items).",
                    localItemsCount = localTotalItemsCount,
                    remoteItemsCount = remoteMeta.itemsCount
                )
            } else {
                CloudUploadSafetyDecision.RequireUserConfirmation(
                    buildConflict(
                        reason = "This device currently has $localTotalItemsCount items, significantly fewer than your cloud backup (${remoteMeta.itemsCount} items).",
                        initialPending = false
                    )
                )
            }
        }

        // Gate 5: Manual upload safety prompt whenever cloud has strictly more items than local
        if (!isAutoSync && remoteMeta.itemsCount > localTotalItemsCount) {
            return CloudUploadSafetyDecision.RequireUserConfirmation(
                buildConflict(
                    reason = "Cloud backup contains ${remoteMeta.itemsCount} items while this device has $localTotalItemsCount items.",
                    initialPending = false
                )
            )
        }

        return CloudUploadSafetyDecision.AllowUpload
    }

    /**
     * Performs a non-destructive smart union merge between the local vault and a remote/snapshot backup.
     * Preserves all items from both sides and keeps richer metadata (custom Adjust Photo framing, streams, URLs).
     */
    fun smartMergeBackup(
        local: DecodedBackupData,
        remote: DecodedBackupData,
        preferCloudSettingsWhenLocalUnchanged: Boolean,
        maxHistoryCount: Int = 500,
        stripUntouchedSampleDataWhenRemoteHasRealData: Boolean = false,
        stripRemoteUntouchedSamples: Boolean = stripUntouchedSampleDataWhenRemoteHasRealData
    ): MergedVaultResult {
        var addedFromRemote = 0
        var preservedLocal = 0

        val remoteHasRealData = computeRealUserItemsCount(
            links = remote.links,
            actors = remote.actors,
            studios = remote.studios,
            bookmarkedIds = remote.bookmarkedIds,
            savedCatalogScenes = remote.savedCatalogScenes,
            historyScenes = remote.historyScenes,
            savedOnlyhavenCreators = remote.savedOnlyhavenCreators,
            savedOnlyhavenPosts = remote.savedOnlyhavenPosts,
            savedPawchiveCreators = remote.savedPawchiveCreators,
            savedPawchivePosts = remote.savedPawchivePosts,
            savedKanimeItems = remote.savedKanimeItems,
            customPornhubCataloguesCount = remote.uiPrefs?.customPornhubCatalogues?.size ?: 0,
            customXhamsterCataloguesCount = remote.uiPrefs?.customXhamsterCatalogues?.size ?: 0
        ) > 0
        val stripLocalUntouchedSamples = stripUntouchedSampleDataWhenRemoteHasRealData && remoteHasRealData
        val effectiveLocal = if (stripLocalUntouchedSamples) stripUntouchedSampleData(local) else local
        val effectiveRemote = if (stripRemoteUntouchedSamples && remoteHasRealData) stripUntouchedSampleData(remote) else remote

        val effectiveLocalActors = effectiveLocal.actors
        val effectiveLocalStudios = effectiveLocal.studios
        val effectiveLocalLinks = effectiveLocal.links
        val effectiveLocalSavedScenes = effectiveLocal.savedCatalogScenes
        val effectiveLocalBookmarks = effectiveLocal.bookmarkedIds
        val effectiveLocalHistory = effectiveLocal.historyScenes

        // 1. Merge Actors (match by id, fallback stashDbId or normalized name; isolate SexMex & untouched samples from StashDB)
        val mergedActors = LinkedHashMap<String, ActorEntity>()
        val actorKeyByStashId = HashMap<String, String>()
        val actorKeyByScopedName = HashMap<String, String>()

        fun scopedNameFor(actor: ActorEntity, rawName: String): String {
            if (actor.id in sampleActorIds && !hasCustomActorEdits(actor)) {
                return "sample:" + rawName.trim().lowercase()
            }
            val rawStashId = actor.stashDbId?.trim().orEmpty()
            val isSexMex = SexMexScraper.isSexMexActorId(rawStashId) ||
                rawStashId.startsWith("sexmex:", ignoreCase = true) ||
                rawName.trim().endsWith(SexMexScraper.SEXMEX_CATALOG_NAME_SUFFIX, ignoreCase = true)
            val prefix = when {
                isSexMex -> "sexmex:"
                actor.isJavStash -> "jav:"
                else -> "std:"
            }
            return prefix + rawName.trim().lowercase()
        }

        fun actorNameScopeKey(actor: ActorEntity): String = scopedNameFor(actor, actor.name)

        fun registerActorKey(key: String, actor: ActorEntity) {
            actor.stashDbId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let {
                actorKeyByStashId[it] = key
            }
            actor.name.trim().takeIf { it.isNotEmpty() }?.let {
                actorKeyByScopedName.putIfAbsent(actorNameScopeKey(actor), key)
            }
            actor.originalName?.trim()?.takeIf { it.isNotEmpty() }?.let { orig ->
                actorKeyByScopedName.putIfAbsent(scopedNameFor(actor, orig), key)
            }
        }

        for (a in effectiveLocalActors) {
            mergedActors[a.id] = a
            registerActorKey(a.id, a)
        }

        val actorIdRemap = HashMap<String, String>()
        for (r in effectiveRemote.actors) {
            val scopedNameKey = actorNameScopeKey(r)
            val scopedOrigKey = r.originalName?.trim()?.takeIf { it.isNotEmpty() }?.let { scopedNameFor(r, it) }
            val remoteStashIdNorm = r.stashDbId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            val nameCandidateKey = actorKeyByScopedName[scopedNameKey]
                ?: scopedOrigKey?.let { actorKeyByScopedName[it] }
            val allowNameMatch = nameCandidateKey != null && run {
                val existingStashIdNorm = mergedActors[nameCandidateKey]?.stashDbId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                remoteStashIdNorm == null || existingStashIdNorm == null || remoteStashIdNorm == existingStashIdNorm
            }
            val matchedKey = when {
                mergedActors.containsKey(r.id) -> r.id
                remoteStashIdNorm != null && actorKeyByStashId.containsKey(remoteStashIdNorm) ->
                    actorKeyByStashId[remoteStashIdNorm]!!
                allowNameMatch -> nameCandidateKey
                else -> null
            }

            if (matchedKey == null) {
                mergedActors[r.id] = r
                registerActorKey(r.id, r)
                addedFromRemote++
            } else {
                if (matchedKey != r.id) {
                    actorIdRemap[r.id] = matchedKey
                }
                val existing = mergedActors[matchedKey]!!
                val mergedActor = mergeActorEntity(
                    localActor = existing,
                    remoteActor = r,
                    preferRemoteCustomizations = preferCloudSettingsWhenLocalUnchanged || !hasCustomActorEdits(existing)
                )
                mergedActors[matchedKey] = mergedActor
                registerActorKey(matchedKey, mergedActor)
                preservedLocal++
            }
        }

        // 2. Merge Studios (match by id, fallback stashDbId or normalized name; isolate untouched samples from StashDB)
        val mergedStudios = LinkedHashMap<String, StudioEntity>()
        val studioKeyByStashId = HashMap<String, String>()
        val studioKeyByName = HashMap<String, String>()

        fun scopedStudioName(studio: StudioEntity): String {
            val clean = studio.name.trim().lowercase()
            if (clean.isEmpty()) return ""
            return if (studio.id in sampleStudioIds && !hasCustomStudioEdits(studio)) {
                "sample:$clean"
            } else {
                clean
            }
        }

        fun registerStudioKey(key: String, studio: StudioEntity) {
            studio.stashDbId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let {
                studioKeyByStashId[it] = key
            }
            scopedStudioName(studio).takeIf { it.isNotEmpty() }?.let {
                studioKeyByName.putIfAbsent(it, key)
            }
        }

        for (s in effectiveLocalStudios) {
            mergedStudios[s.id] = s
            registerStudioKey(s.id, s)
        }

        val studioIdRemap = HashMap<String, String>()
        for (r in effectiveRemote.studios) {
            val rScopedName = scopedStudioName(r)
            val matchedKey = when {
                mergedStudios.containsKey(r.id) -> r.id
                !r.stashDbId.isNullOrBlank() && studioKeyByStashId.containsKey(r.stashDbId.trim().lowercase()) ->
                    studioKeyByStashId[r.stashDbId.trim().lowercase()]!!
                rScopedName.isNotEmpty() && studioKeyByName.containsKey(rScopedName) ->
                    studioKeyByName[rScopedName]!!
                else -> null
            }

            if (matchedKey == null) {
                mergedStudios[r.id] = r
                registerStudioKey(r.id, r)
                addedFromRemote++
            } else {
                if (matchedKey != r.id) {
                    studioIdRemap[r.id] = matchedKey
                }
                val existing = mergedStudios[matchedKey]!!
                val mergedCreatedAt = when {
                    existing.createdAt > 0L && r.createdAt > 0L -> minOf(existing.createdAt, r.createdAt)
                    r.createdAt > 0L -> r.createdAt
                    else -> existing.createdAt
                }
                val mergedStudio = existing.copy(
                    stashDbId = existing.stashDbId?.takeIf { it.isNotBlank() } ?: r.stashDbId,
                    logoUrl = if (preferCloudSettingsWhenLocalUnchanged && !r.logoUrl.isNullOrBlank()) r.logoUrl else (existing.logoUrl?.takeIf { it.isNotBlank() } ?: r.logoUrl),
                    logoBgColor = existing.logoBgColor?.takeIf { it.isNotBlank() } ?: r.logoBgColor,
                    imageUrl = if (preferCloudSettingsWhenLocalUnchanged && !r.imageUrl.isNullOrBlank()) r.imageUrl else (existing.imageUrl?.takeIf { it.isNotBlank() } ?: r.imageUrl),
                    originalImageUrl = existing.originalImageUrl?.takeIf { it.isNotBlank() } ?: r.originalImageUrl,
                    isJavStash = existing.isJavStash || r.isJavStash,
                    createdAt = mergedCreatedAt
                )
                mergedStudios[matchedKey] = mergedStudio
                registerStudioKey(matchedKey, mergedStudio)
                preservedLocal++
            }
        }

        // 3. Merge Links (match by id, fallback non-blank stashDbId)
        val mergedLinks = LinkedHashMap<String, LinkEntity>()
        val linkKeyByStashId = HashMap<String, String>()

        fun registerLinkKey(key: String, link: LinkEntity) {
            link.stashDbId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let {
                linkKeyByStashId[it] = key
            }
        }

        for (l in effectiveLocalLinks) {
            mergedLinks[l.id] = l
            registerLinkKey(l.id, l)
        }

        val linkIdRemap = HashMap<String, String>()
        for (rawRemote in effectiveRemote.links) {
            val remappedActorIds = rawRemote.actorIds.map { actorIdRemap[it] ?: it }.distinct()
            val remappedStudioIds = rawRemote.studioIds.map { studioIdRemap[it] ?: it }.distinct()
            val r = rawRemote.copy(actorIds = remappedActorIds, studioIds = remappedStudioIds)

            val matchedKey = when {
                mergedLinks.containsKey(r.id) -> r.id
                !r.stashDbId.isNullOrBlank() && linkKeyByStashId.containsKey(r.stashDbId.trim().lowercase()) ->
                    linkKeyByStashId[r.stashDbId.trim().lowercase()]!!
                else -> null
            }

            if (matchedKey == null) {
                mergedLinks[r.id] = r
                registerLinkKey(r.id, r)
                addedFromRemote++
            } else {
                if (matchedKey != r.id) {
                    linkIdRemap[r.id] = matchedKey
                }
                val existing = mergedLinks[matchedKey]!!
                mergedLinks[matchedKey] = mergeLinkEntity(existing, r)
                preservedLocal++
            }
        }

        // 4. Merge Bookmarks (remap if link id coalesced)
        val remappedRemoteBookmarks = effectiveRemote.bookmarkedIds.map { linkIdRemap[it] ?: it }.toSet()
        val mergedBookmarks = effectiveLocalBookmarks + remappedRemoteBookmarks
        addedFromRemote += (remappedRemoteBookmarks - effectiveLocalBookmarks).size

        // 5. Merge Saved Catalog Scenes (union preserving order, enriching sparse fields)
        val savedByLowerId = LinkedHashMap<String, StashScene>()
        for (sc in effectiveLocalSavedScenes) {
            savedByLowerId[sc.id.trim().lowercase()] = sc
        }
        for (sc in effectiveRemote.savedCatalogScenes) {
            val key = sc.id.trim().lowercase()
            val existing = savedByLowerId[key]
            if (existing == null) {
                savedByLowerId[key] = sc
                addedFromRemote++
            } else {
                savedByLowerId[key] = mergeStashScene(existing, sc)
            }
        }

        // 6. Merge Saved Onlyhaven & Pawchive Creators (strictly partitioned)
        val creatorsByKey = LinkedHashMap<String, OnlyhavenCreator>()
        val pawchiveCreatorsByKey = LinkedHashMap<String, OnlyhavenCreator>()
        fun creatorKey(c: OnlyhavenCreator): String =
            "${c.service.trim().lowercase()}_${c.id.trim().lowercase()}"

        fun isDefaultCreatorFraming(c: OnlyhavenCreator): Boolean =
            abs(sanitizeFloat(c.avatarPosX, 50f, 0f, 100f) - 50f) <= 0.1f &&
                abs(sanitizeFloat(c.avatarPosY, 50f, 0f, 100f) - 50f) <= 0.1f &&
                abs(sanitizeFloat(c.avatarZoom, 1.0f, 1.0f, 3.0f) - 1.0f) <= 0.01f

        fun mergeCreatorEntry(existing: OnlyhavenCreator, incoming: OnlyhavenCreator): OnlyhavenCreator {
            val existingDefault = isDefaultCreatorFraming(existing)
            val incomingDefault = isDefaultCreatorFraming(incoming)
            val useIncomingFraming = existingDefault && !incomingDefault
            return existing.copy(
                displayName = existing.displayName.ifBlank { incoming.displayName },
                profileUrl = existing.profileUrl.ifBlank { incoming.profileUrl },
                avatarUrl = existing.avatarUrl.ifBlank { incoming.avatarUrl },
                headerUrl = existing.headerUrl.ifBlank { incoming.headerUrl },
                postCount = maxOf(existing.postCount, incoming.postCount),
                videoCount = maxOf(existing.videoCount, incoming.videoCount),
                imageCount = maxOf(existing.imageCount, incoming.imageCount),
                savedAt = minOf(
                    existing.savedAt.takeIf { it > 0L } ?: incoming.savedAt,
                    incoming.savedAt.takeIf { it > 0L } ?: existing.savedAt
                ),
                avatarPosX = sanitizeFloat(if (useIncomingFraming) incoming.avatarPosX else existing.avatarPosX, 50f, 0f, 100f),
                avatarPosY = sanitizeFloat(if (useIncomingFraming) incoming.avatarPosY else existing.avatarPosY, 50f, 0f, 100f),
                avatarZoom = sanitizeFloat(if (useIncomingFraming) incoming.avatarZoom else existing.avatarZoom, 1.0f, 1.0f, 3.0f)
            )
        }

        for (c in local.savedOnlyhavenCreators) {
            val targetMap = if (com.example.network.PawchiveScraper.isPawchiveCreator(c)) pawchiveCreatorsByKey else creatorsByKey
            targetMap[creatorKey(c)] = c
        }
        for (c in local.savedPawchiveCreators) {
            pawchiveCreatorsByKey[creatorKey(c)] = c
        }
        for (c in remote.savedOnlyhavenCreators) {
            val key = creatorKey(c)
            val targetMap = if (com.example.network.PawchiveScraper.isPawchiveCreator(c)) pawchiveCreatorsByKey else creatorsByKey
            val existing = targetMap[key]
            if (existing == null) {
                targetMap[key] = c
                addedFromRemote++
            } else {
                targetMap[key] = mergeCreatorEntry(existing, c)
            }
        }
        for (c in remote.savedPawchiveCreators) {
            val key = creatorKey(c)
            val existing = pawchiveCreatorsByKey[key]
            if (existing == null) {
                pawchiveCreatorsByKey[key] = c
                addedFromRemote++
            } else {
                pawchiveCreatorsByKey[key] = mergeCreatorEntry(existing, c)
            }
        }

        // 6c. Merge Saved Onlyhaven & Pawchive Posts (strictly partitioned)
        val postsByKey = LinkedHashMap<String, OnlyhavenSavedPost>()
        val pawchivePostsByKey = LinkedHashMap<String, OnlyhavenSavedPost>()
        fun postKey(p: OnlyhavenSavedPost): String {
            val pid = p.mediaItem.postId.ifBlank { p.mediaItem.id.ifBlank { p.id } }
            return "${p.creatorService.trim().lowercase()}_${pid.trim().lowercase()}"
        }

        fun mergePostEntry(existing: OnlyhavenSavedPost, incoming: OnlyhavenSavedPost): OnlyhavenSavedPost =
            existing.copy(
                creatorAvatarUrl = existing.creatorAvatarUrl.ifBlank { incoming.creatorAvatarUrl },
                creatorDisplayName = existing.creatorDisplayName.ifBlank { incoming.creatorDisplayName },
                savedAt = minOf(
                    existing.savedAt.takeIf { it > 0L } ?: incoming.savedAt,
                    incoming.savedAt.takeIf { it > 0L } ?: existing.savedAt
                )
            )

        for (p in local.savedOnlyhavenPosts) {
            val targetMap = if (com.example.network.PawchiveScraper.isPawchiveSavedPost(p)) pawchivePostsByKey else postsByKey
            targetMap[postKey(p)] = p
        }
        for (p in local.savedPawchivePosts) {
            pawchivePostsByKey[postKey(p)] = p
        }
        for (p in remote.savedOnlyhavenPosts) {
            val key = postKey(p)
            val targetMap = if (com.example.network.PawchiveScraper.isPawchiveSavedPost(p)) pawchivePostsByKey else postsByKey
            val existing = targetMap[key]
            if (existing == null) {
                targetMap[key] = p
                addedFromRemote++
            } else {
                targetMap[key] = mergePostEntry(existing, p)
            }
        }
        for (p in remote.savedPawchivePosts) {
            val key = postKey(p)
            val existing = pawchivePostsByKey[key]
            if (existing == null) {
                pawchivePostsByKey[key] = p
                addedFromRemote++
            } else {
                pawchivePostsByKey[key] = mergePostEntry(existing, p)
            }
        }

        // 7. Merge Watch History (most recent first, deduplicated, respecting clear & per-scene deletion tombstones)
        val mergedHistoryClearedAtMs = maxOf(local.historyClearedAtMs, remote.historyClearedAtMs)
        val mergedHistoryDeletedIds = LinkedHashMap<String, Long>().apply {
            for ((k, ts) in local.historyDeletedIds) {
                val clean = k.trim().lowercase(java.util.Locale.US)
                if (clean.isNotEmpty() && ts > mergedHistoryClearedAtMs) {
                    put(clean, maxOf(get(clean) ?: 0L, ts))
                }
            }
            for ((k, ts) in remote.historyDeletedIds) {
                val clean = k.trim().lowercase(java.util.Locale.US)
                if (clean.isNotEmpty() && ts > mergedHistoryClearedAtMs) {
                    put(clean, maxOf(get(clean) ?: 0L, ts))
                }
            }
        }
        val cappedHistoryDeletedIds = if (mergedHistoryDeletedIds.size > maxHistoryCount) {
            mergedHistoryDeletedIds.entries
                .sortedByDescending { it.value }
                .take(maxHistoryCount)
                .associateTo(LinkedHashMap()) { it.key to it.value }
        } else {
            mergedHistoryDeletedIds
        }

        fun isSuppressedByHistoryTombstone(scene: StashScene, lowerKey: String, isFromLocal: Boolean): Boolean {
            val watched = scene.watchedAt
            val deletedAt = cappedHistoryDeletedIds[lowerKey] ?: 0L
            return if (watched > 0L) {
                watched <= mergedHistoryClearedAtMs || watched <= deletedAt
            } else {
                // Legacy entries without watchedAt cannot outrank a newer remote deletion/clear unless clearedAt == 0 and untouched locally
                deletedAt > 0L || (!isFromLocal && local.historyClearedAtMs > 0L) || (isFromLocal && remote.historyClearedAtMs > 0L)
            }
        }

        val historyByLowerId = LinkedHashMap<String, StashScene>()
        for (h in effectiveLocalHistory) {
            val key = h.id.trim().lowercase(java.util.Locale.US)
            if (key.isEmpty() || isSuppressedByHistoryTombstone(h, key, isFromLocal = true)) continue
            historyByLowerId[key] = h
        }
        for (h in effectiveRemote.historyScenes) {
            val key = h.id.trim().lowercase(java.util.Locale.US)
            if (key.isEmpty() || isSuppressedByHistoryTombstone(h, key, isFromLocal = false)) continue
            val existing = historyByLowerId[key]
            if (existing == null) {
                historyByLowerId[key] = h
                addedFromRemote++
            } else {
                historyByLowerId[key] = mergeStashScene(existing, h).copy(
                    watchedAt = maxOf(existing.watchedAt, h.watchedAt)
                )
            }
        }
        val mergedHistory = historyByLowerId.values
            .toList()
            .sortedWith { a, b ->
                when {
                    a.watchedAt > 0L || b.watchedAt > 0L -> b.watchedAt.compareTo(a.watchedAt)
                    else -> 0
                }
            }
            .take(maxHistoryCount)

        // 7a. Merge per-scene watch progress (resume/stop timestamps) using newest updatedAtMs and tombstones
        fun isSuppressedProgress(entry: WatchProgressEntry, lowerKey: String, isFromLocal: Boolean): Boolean {
            if (!WatchProgressPolicy.shouldRecord(entry.positionMs, entry.durationMs)) return true
            val deletedAt = cappedHistoryDeletedIds[lowerKey] ?: 0L
            return if (entry.updatedAtMs > 0L) {
                entry.updatedAtMs <= mergedHistoryClearedAtMs || entry.updatedAtMs <= deletedAt
            } else {
                deletedAt > 0L || (!isFromLocal && local.historyClearedAtMs > 0L) || (isFromLocal && remote.historyClearedAtMs > 0L)
            }
        }

        val mergedWatchProgressMap = LinkedHashMap<String, WatchProgressEntry>()
        for ((rawKey, entry) in effectiveLocal.watchProgress) {
            val key = WatchProgressPolicy.normalizeSceneKey(rawKey)
            if (key.isEmpty() || isSuppressedProgress(entry, key, isFromLocal = true)) continue
            val normalizedEntry = entry.copy(positionMs = entry.positionMs.coerceIn(0L, entry.durationMs))
            val existing = mergedWatchProgressMap[key]
            if (existing == null ||
                normalizedEntry.updatedAtMs > existing.updatedAtMs ||
                (normalizedEntry.updatedAtMs == existing.updatedAtMs && normalizedEntry.positionMs > existing.positionMs)
            ) {
                mergedWatchProgressMap[key] = normalizedEntry
            }
        }
        for ((rawKey, entry) in effectiveRemote.watchProgress) {
            val key = WatchProgressPolicy.normalizeSceneKey(rawKey)
            if (key.isEmpty() || isSuppressedProgress(entry, key, isFromLocal = false)) continue
            val normalizedEntry = entry.copy(positionMs = entry.positionMs.coerceIn(0L, entry.durationMs))
            val existing = mergedWatchProgressMap[key]
            if (existing == null ||
                normalizedEntry.updatedAtMs > existing.updatedAtMs ||
                (normalizedEntry.updatedAtMs == existing.updatedAtMs && normalizedEntry.positionMs > existing.positionMs)
            ) {
                mergedWatchProgressMap[key] = normalizedEntry
            }
        }
        val cappedWatchProgress = if (mergedWatchProgressMap.size > WatchProgressPolicy.MAX_ENTRIES) {
            mergedWatchProgressMap.entries
                .sortedByDescending { it.value.updatedAtMs }
                .take(WatchProgressPolicy.MAX_ENTRIES)
                .associateTo(LinkedHashMap()) { it.key to it.value }
        } else {
            mergedWatchProgressMap
        }

        // 7b. Merge Saved Kanime Titles (union preserving richer fields; Kanime History is strictly device-local)
        val kanimeByKey = LinkedHashMap<String, KanimeSavedItem>()
        fun kanimeKey(k: KanimeSavedItem): String =
            kstreamScraper.normalizeSeriesKey(k.id, k.title, k.episodeUrl)

        for (k in local.savedKanimeItems) {
            kanimeByKey[kanimeKey(k)] = k
        }
        for (k in remote.savedKanimeItems) {
            val key = kanimeKey(k)
            val existing = kanimeByKey[key]
            if (existing == null) {
                kanimeByKey[key] = k
                addedFromRemote++
            } else {
                kanimeByKey[key] = existing.copy(
                    title = existing.title.ifBlank { k.title },
                    posterUrl = existing.posterUrl.ifBlank { k.posterUrl },
                    episodeUrl = existing.episodeUrl.ifBlank { k.episodeUrl },
                    savedAt = minOf(
                        existing.savedAt.takeIf { it > 0L } ?: k.savedAt,
                        k.savedAt.takeIf { it > 0L } ?: existing.savedAt
                    )
                )
            }
        }

        // 8. Merge Settings non-destructively
        val mergedSettings = mergeSettings(
            localSettings = local.settings,
            remoteSettings = remote.settings,
            preferCloudSettings = preferCloudSettingsWhenLocalUnchanged
        )

        // 9. Merge UI & Sort Preferences non-destructively
        val mergedUiPrefs = mergeUiPrefs(
            localUi = local.uiPrefs,
            remoteUi = remote.uiPrefs,
            preferCloudSettings = preferCloudSettingsWhenLocalUnchanged
        )

        return MergedVaultResult(
            mergedData = DecodedBackupData(
                links = mergedLinks.values.toList(),
                actors = mergedActors.values.toList(),
                studios = mergedStudios.values.toList(),
                bookmarkedIds = mergedBookmarks,
                savedCatalogScenes = savedByLowerId.values.toList(),
                historyScenes = mergedHistory,
                savedOnlyhavenCreators = creatorsByKey.values.toList(),
                savedOnlyhavenPosts = postsByKey.values.toList(),
                savedPawchiveCreators = pawchiveCreatorsByKey.values.toList(),
                savedPawchivePosts = pawchivePostsByKey.values.toList(),
                savedKanimeItems = kanimeByKey.values.toList(),
                settings = mergedSettings,
                uiPrefs = mergedUiPrefs,
                historyClearedAtMs = mergedHistoryClearedAtMs,
                historyDeletedIds = cappedHistoryDeletedIds,
                watchProgress = cappedWatchProgress
            ),
            addedFromRemoteCount = addedFromRemote,
            preservedLocalCount = preservedLocal
        )
    }

    private fun sanitizeFloat(value: Float, defaultValue: Float, minVal: Float, maxVal: Float): Float {
        return if (value.isFinite()) value.coerceIn(minVal, maxVal) else defaultValue
    }

    private fun isDefaultActorFraming(actor: ActorEntity): Boolean {
        val x = sanitizeFloat(actor.imagePositionX, 50f, 0f, 100f)
        val y = sanitizeFloat(actor.imagePositionY, 0f, 0f, 100f)
        val z = sanitizeFloat(actor.imageZoom, 1.0f, 1.0f, 3.0f)
        return abs(x - 50f) <= 0.1f &&
            abs(y - 0f) <= 0.1f &&
            abs(z - 1.0f) <= 0.01f
    }

    private fun hasCustomActorPhoto(actor: ActorEntity): Boolean {
        val current = actor.imageUrl.trim()
        val original = actor.originalImageUrl?.trim().orEmpty()
        return current.isNotEmpty() && original.isNotEmpty() && current != original
    }

    private fun mergeActorEntity(
        localActor: ActorEntity,
        remoteActor: ActorEntity,
        preferRemoteCustomizations: Boolean
    ): ActorEntity {
        val localImg = localActor.imageUrl.trim()
        val remoteImg = remoteActor.imageUrl.trim()
        val localHasImg = localImg.isNotEmpty()
        val remoteHasImg = remoteImg.isNotEmpty()
        val localCustomFraming = !isDefaultActorFraming(localActor)
        val remoteCustomFraming = !isDefaultActorFraming(remoteActor)
        val localCustomPhoto = hasCustomActorPhoto(localActor)
        val remoteCustomPhoto = hasCustomActorPhoto(remoteActor)
        val localCustomVisual = localCustomFraming || localCustomPhoto
        val remoteCustomVisual = remoteCustomFraming || remoteCustomPhoto

        val useRemoteVisual = when {
            !localHasImg && remoteHasImg -> true
            localHasImg && !remoteHasImg -> false
            !localCustomVisual && remoteCustomVisual -> true
            localCustomVisual && !remoteCustomVisual -> false
            !localCustomFraming && remoteCustomFraming && localCustomPhoto == remoteCustomPhoto -> true
            localCustomFraming && !remoteCustomFraming && localCustomPhoto == remoteCustomPhoto -> false
            !localCustomPhoto && remoteCustomPhoto -> true
            localCustomPhoto && !remoteCustomPhoto -> false
            else -> preferRemoteCustomizations
        }

        val chosenImageUrl = if (useRemoteVisual) {
            remoteImg.ifBlank { localImg }
        } else {
            localImg.ifBlank { remoteImg }
        }
        val localOrig = localActor.originalImageUrl?.trim()?.takeIf { it.isNotEmpty() }
        val remoteOrig = remoteActor.originalImageUrl?.trim()?.takeIf { it.isNotEmpty() }
        val chosenOriginalUrl = if (useRemoteVisual) {
            remoteOrig ?: localOrig
        } else {
            localOrig ?: remoteOrig
        }
        val framingSource = if (chosenImageUrl == remoteImg && remoteHasImg && (useRemoteVisual || !localHasImg)) {
            remoteActor
        } else if (chosenImageUrl == localImg && localHasImg) {
            localActor
        } else if (useRemoteVisual) {
            remoteActor
        } else {
            localActor
        }
        val mergedCreatedAt = when {
            localActor.createdAt > 0L && remoteActor.createdAt > 0L -> minOf(localActor.createdAt, remoteActor.createdAt)
            remoteActor.createdAt > 0L -> remoteActor.createdAt
            else -> localActor.createdAt
        }

        val localNameEdited = hasCustomActorName(localActor)
        val remoteNameEdited = hasCustomActorName(remoteActor)
        val useRemoteName = when {
            remoteActor.nameUpdatedAt > 0L || localActor.nameUpdatedAt > 0L -> when {
                remoteActor.nameUpdatedAt > localActor.nameUpdatedAt -> true
                localActor.nameUpdatedAt > remoteActor.nameUpdatedAt -> false
                else -> preferRemoteCustomizations
            }
            remoteNameEdited && !localNameEdited -> true
            localNameEdited && !remoteNameEdited -> false
            else -> preferRemoteCustomizations
        }
        val chosenName = if (useRemoteName) {
            remoteActor.name.trim().ifBlank { localActor.name.trim() }
        } else {
            localActor.name.trim().ifBlank { remoteActor.name.trim() }
        }
        val mergedOriginalCandidate = if (useRemoteName) {
            remoteActor.originalName?.trim()?.takeIf { it.isNotEmpty() }
                ?: localActor.originalName?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            localActor.originalName?.trim()?.takeIf { it.isNotEmpty() }
                ?: remoteActor.originalName?.trim()?.takeIf { it.isNotEmpty() }
        }
        val chosenOriginalName = mergedOriginalCandidate?.takeUnless {
            it.equals(chosenName, ignoreCase = true)
        }
        val chosenNameUpdatedAt = maxOf(localActor.nameUpdatedAt, remoteActor.nameUpdatedAt).coerceAtLeast(0L)

        return localActor.copy(
            stashDbId = localActor.stashDbId?.takeIf { it.isNotBlank() } ?: remoteActor.stashDbId,
            name = chosenName,
            imageUrl = chosenImageUrl,
            originalImageUrl = chosenOriginalUrl,
            imagePositionX = sanitizeFloat(framingSource.imagePositionX, 50f, 0f, 100f),
            imagePositionY = sanitizeFloat(framingSource.imagePositionY, 0f, 0f, 100f),
            imageZoom = sanitizeFloat(framingSource.imageZoom, 1.0f, 1.0f, 3.0f),
            instagramUrl = localActor.instagramUrl?.takeIf { it.isNotBlank() } ?: remoteActor.instagramUrl,
            twitterUrl = localActor.twitterUrl?.takeIf { it.isNotBlank() } ?: remoteActor.twitterUrl,
            onlyFansUrl = localActor.onlyFansUrl?.takeIf { it.isNotBlank() } ?: remoteActor.onlyFansUrl,
            isJavStash = localActor.isJavStash || remoteActor.isJavStash,
            originalName = chosenOriginalName,
            nameUpdatedAt = chosenNameUpdatedAt,
            createdAt = mergedCreatedAt
        )
    }

    private fun mergeLinkEntity(local: LinkEntity, remote: LinkEntity): LinkEntity {
        return local.copy(
            stashDbId = local.stashDbId?.takeIf { it.isNotBlank() } ?: remote.stashDbId,
            title = local.title.ifBlank { remote.title },
            urlHD = local.urlHD?.takeIf { it.isNotBlank() } ?: remote.urlHD,
            url4K = local.url4K?.takeIf { it.isNotBlank() } ?: remote.url4K,
            urlVR = local.urlVR?.takeIf { it.isNotBlank() } ?: remote.urlVR,
            magnet = local.magnet?.takeIf { it.isNotBlank() } ?: remote.magnet,
            magnet4K = local.magnet4K?.takeIf { it.isNotBlank() } ?: remote.magnet4K,
            magnetVR = local.magnetVR?.takeIf { it.isNotBlank() } ?: remote.magnetVR,
            torrentUrlHD = local.torrentUrlHD?.takeIf { it.isNotBlank() } ?: remote.torrentUrlHD,
            torrentUrl4K = local.torrentUrl4K?.takeIf { it.isNotBlank() } ?: remote.torrentUrl4K,
            torrentUrlVR = local.torrentUrlVR?.takeIf { it.isNotBlank() } ?: remote.torrentUrlVR,
            torrentSiteName = local.torrentSiteName?.takeIf { it.isNotBlank() } ?: remote.torrentSiteName,
            streamMode = if (local.streamMode.equals("PART", ignoreCase = true) || local.partUrls.any { it.isNotBlank() }) local.streamMode else remote.streamMode,
            partUrls = if (local.partUrls.any { it.isNotBlank() }) local.partUrls else remote.partUrls,
            coverImage = local.coverImage.ifBlank { remote.coverImage },
            galleryUrls = (local.galleryUrls + remote.galleryUrls).distinct(),
            originalGalleryUrls = (local.originalGalleryUrls + remote.originalGalleryUrls).distinct(),
            galleryScraperUrl = local.galleryScraperUrl?.takeIf { it.isNotBlank() } ?: remote.galleryScraperUrl,
            actorIds = (local.actorIds + remote.actorIds).distinct(),
            studioIds = (local.studioIds + remote.studioIds).distinct(),
            assignedDate = local.assignedDate ?: remote.assignedDate,
            createdAt = minOf(local.createdAt, remote.createdAt)
        )
    }

    private fun mergeStashScene(local: StashScene, remote: StashScene): StashScene {
        val mergedFemale = if (local.femalePerformers.size >= remote.femalePerformers.size) {
            local.femalePerformers
        } else {
            remote.femalePerformers
        }
        val mergedAll = if (local.allPerformers.size >= remote.allPerformers.size) {
            local.allPerformers
        } else {
            remote.allPerformers
        }
        return local.copy(
            title = local.title.ifBlank { remote.title },
            rawTitle = local.rawTitle?.takeIf { it.isNotBlank() } ?: remote.rawTitle,
            code = local.code?.takeIf { it.isNotBlank() } ?: remote.code,
            details = local.details?.takeIf { it.isNotBlank() } ?: remote.details,
            date = local.date?.takeIf { it.isNotBlank() } ?: remote.date,
            studioId = local.studioId?.takeIf { it.isNotBlank() } ?: remote.studioId,
            studioName = local.studioName?.takeIf { it.isNotBlank() } ?: remote.studioName,
            studioLogo = local.studioLogo?.takeIf { it.isNotBlank() } ?: remote.studioLogo,
            parentStudioId = local.parentStudioId?.takeIf { it.isNotBlank() } ?: remote.parentStudioId,
            parentStudioName = local.parentStudioName?.takeIf { it.isNotBlank() } ?: remote.parentStudioName,
            coverUrl = local.coverUrl?.takeIf { it.isNotBlank() } ?: remote.coverUrl,
            femalePerformers = mergedFemale,
            allPerformers = mergedAll,
            durationSeconds = local.durationSeconds ?: remote.durationSeconds,
            director = local.director?.takeIf { it.isNotBlank() } ?: remote.director,
            studioUrl = local.studioUrl?.takeIf { it.isNotBlank() } ?: remote.studioUrl,
            sceneUrls = local.sceneUrls.ifEmpty { remote.sceneUrls },
            tagNames = (local.tagNames + remote.tagNames).distinct(),
            isJavStash = local.isJavStash || remote.isJavStash
        )
    }

    private fun mergeJsonObjectStrings(primaryJson: String, secondaryJson: String): String {
        val pClean = primaryJson.trim()
        val sClean = secondaryJson.trim()
        val pEmpty = pClean.isEmpty() || pClean == "{}"
        val sEmpty = sClean.isEmpty() || sClean == "{}"
        if (pEmpty && sEmpty) return "{}"
        if (pEmpty) return sClean
        if (sEmpty) return pClean
        return runCatching {
            val merged = JSONObject(sClean)
            val primaryObj = JSONObject(pClean)
            val keys = primaryObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                merged.put(k, primaryObj.get(k))
            }
            merged.toString()
        }.getOrDefault(pClean)
    }

    private fun mergeSettings(
        localSettings: SettingsEntity?,
        remoteSettings: SettingsEntity?,
        preferCloudSettings: Boolean
    ): SettingsEntity? {
        if (remoteSettings == null) return localSettings
        val local = localSettings ?: SettingsEntity()
        val primary = if (preferCloudSettings) remoteSettings else local
        val secondary = if (preferCloudSettings) local else remoteSettings

        val mergedCatalogOrder = if (primary.catalogOrder.isNotEmpty()) {
            (primary.catalogOrder + secondary.catalogOrder).distinct()
        } else {
            secondary.catalogOrder
        }
        val mergedDisabledCatalogs = if (primary.disabledCatalogIds.isNotEmpty()) {
            primary.disabledCatalogIds
        } else if (preferCloudSettings) {
            primary.disabledCatalogIds
        } else {
            secondary.disabledCatalogIds
        }
        val mergedHeroCatalogs = when {
            primary.heroCatalogIds.isNotEmpty() -> primary.heroCatalogIds
            preferCloudSettings -> primary.heroCatalogIds
            else -> secondary.heroCatalogIds
        }.distinct()
        val mergedHeroEnabled = primary.heroModeEnabled &&
            mergedHeroCatalogs.size >= HeroModePolicy.MIN_CATALOGUES
        val mergedCompilationKeywords = CompilationFilterPolicy.sanitizeKeywords(
            if (!CompilationFilterPolicy.isDefaultKeywords(primary.compilationExcludedKeywords) || preferCloudSettings) {
                primary.compilationExcludedKeywords
            } else {
                secondary.compilationExcludedKeywords
            }
        )

        return primary.copy(
            id = 1,
            // Passcode remains strictly device-local
            isPasscodeEnabled = local.isPasscodeEnabled,
            passcodeHash = local.passcodeHash,
            // Preserve catalog ordering, disabled catalogs, studio logos & card depth configs cleanly
            catalogOrder = mergedCatalogOrder,
            disabledCatalogIds = mergedDisabledCatalogs,
            heroCatalogIds = mergedHeroCatalogs,
            heroModeEnabled = mergedHeroEnabled,
            heroDisplayStyle = com.example.data.local.entity.HeroDisplayStyle.fromId(primary.heroDisplayStyle).id,
            navBarStyle = com.example.data.local.entity.NavBarStyle.fromId(primary.navBarStyle).id,
            studioLogoConfigsJson = mergeJsonObjectStrings(primary.studioLogoConfigsJson, secondary.studioLogoConfigsJson),
            customCatalogNamesJson = mergeJsonObjectStrings(primary.customCatalogNamesJson, secondary.customCatalogNamesJson),
            cardDepthConfigJson = mergeJsonObjectStrings(primary.cardDepthConfigJson, secondary.cardDepthConfigJson),
            // Preserve blocked studios union so filters never silently disappear
            compilationExcludedKeywords = mergedCompilationKeywords,
            blockedStudioNames = (primary.blockedStudioNames + secondary.blockedStudioNames).distinct(),
            blockedStudioIds = (primary.blockedStudioIds + secondary.blockedStudioIds).distinct(),
            // Never overwrite populated API keys with empty strings
            realDebridApiKey = primary.realDebridApiKey.ifBlank { secondary.realDebridApiKey },
            torboxApiKey = primary.torboxApiKey.ifBlank { secondary.torboxApiKey },
            stashDbApiKey = primary.stashDbApiKey.ifBlank { secondary.stashDbApiKey },
            javstashApiKey = primary.javstashApiKey.ifBlank { secondary.javstashApiKey },
            geminiApiKey = primary.geminiApiKey.ifBlank { secondary.geminiApiKey },
            manhwaTranslationTargetLang = primary.manhwaTranslationTargetLang.ifBlank { secondary.manhwaTranslationTargetLang }.ifBlank { "ar" },
            manhwaTranslationProvider = primary.manhwaTranslationProvider.ifBlank { secondary.manhwaTranslationProvider }.ifBlank { "GOOGLE" },
            defaultKeysSeeded = true
        )
    }

    private fun mergeUiPrefs(
        localUi: VaultUiPreferences?,
        remoteUi: VaultUiPreferences?,
        preferCloudSettings: Boolean
    ): VaultUiPreferences? {
        if (remoteUi == null) return localUi
        if (localUi == null) return remoteUi
        val def = VaultUiPreferences()
        val primary = if (preferCloudSettings) remoteUi else localUi
        val secondary = if (preferCloudSettings) localUi else remoteUi

        fun pickStr(p: String, s: String, defaultVal: String): String {
            return if (p != defaultVal && p.isNotBlank()) p else if (s != defaultVal && s.isNotBlank()) s else defaultVal
        }

        val mergedPerEntity = LinkedHashMap<String, String>()
        mergedPerEntity.putAll(secondary.perEntitySceneSortModes)
        mergedPerEntity.putAll(primary.perEntitySceneSortModes)

        val mergedPhCatalogues = LinkedHashMap<String, com.example.network.CustomPornhubCatalogue>()
        for (cat in (primary.customPornhubCatalogues + secondary.customPornhubCatalogues)) {
            val key = cat.id.trim().lowercase()
            if (key.isEmpty()) continue
            val existing = mergedPhCatalogues[key]
            mergedPhCatalogues[key] = if (existing == null) {
                cat
            } else {
                existing.copy(
                    profileUrl = existing.profileUrl.ifBlank { cat.profileUrl },
                    avatarUrl = existing.avatarUrl.ifBlank { cat.avatarUrl },
                    badgeType = existing.badgeType.ifBlank { cat.badgeType },
                    addedAt = minOf(
                        existing.addedAt.takeIf { it > 0L } ?: Long.MAX_VALUE,
                        cat.addedAt.takeIf { it > 0L } ?: Long.MAX_VALUE
                    ).let { if (it == Long.MAX_VALUE) System.currentTimeMillis() else it }
                )
            }
        }

        val mergedXhCatalogues = LinkedHashMap<String, com.example.network.CustomXhamsterCatalogue>()
        for (cat in (primary.customXhamsterCatalogues + secondary.customXhamsterCatalogues)) {
            val key = cat.id.trim().lowercase()
            if (key.isEmpty()) continue
            val existing = mergedXhCatalogues[key]
            mergedXhCatalogues[key] = if (existing == null) {
                cat
            } else {
                existing.copy(
                    profileUrl = existing.profileUrl.ifBlank { cat.profileUrl },
                    avatarUrl = existing.avatarUrl.ifBlank { cat.avatarUrl },
                    badgeType = existing.badgeType.ifBlank { cat.badgeType },
                    addedAt = minOf(
                        existing.addedAt.takeIf { it > 0L } ?: Long.MAX_VALUE,
                        cat.addedAt.takeIf { it > 0L } ?: Long.MAX_VALUE
                    ).let { if (it == Long.MAX_VALUE) System.currentTimeMillis() else it }
                )
            }
        }

        val mergedPhProfileSorts = LinkedHashMap<String, String>()
        mergedPhProfileSorts.putAll(secondary.perPornhubProfileSortModes)
        mergedPhProfileSorts.putAll(primary.perPornhubProfileSortModes)

        val mergedXhProfileSorts = LinkedHashMap<String, String>()
        mergedXhProfileSorts.putAll(secondary.perXhamsterProfileSortModes)
        mergedXhProfileSorts.putAll(primary.perXhamsterProfileSortModes)

        val mergedXhProfileQualities = LinkedHashMap<String, String>()
        mergedXhProfileQualities.putAll(secondary.perXhamsterProfileQualityFilters)
        mergedXhProfileQualities.putAll(primary.perXhamsterProfileQualityFilters)

        val mergedDeletedCatalogs = (primary.deletedCatalogIds + secondary.deletedCatalogIds)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

        val mergedEkentaiProgress = LinkedHashMap<String, Int>()
        for ((k, v) in secondary.ekentaiReadingProgress) {
            if (k.isNotBlank()) mergedEkentaiProgress[k] = v.coerceAtLeast(0)
        }
        for ((k, v) in primary.ekentaiReadingProgress) {
            if (k.isNotBlank()) {
                val safeV = v.coerceAtLeast(0)
                val existing = mergedEkentaiProgress[k]
                mergedEkentaiProgress[k] = if (existing == null) safeV else maxOf(existing, safeV)
            }
        }

        val mergedPhNotifIds = (primary.enabledPornhubNotificationCatalogueIds + secondary.enabledPornhubNotificationCatalogueIds)
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
        val mergedXhNotifIds = (primary.enabledXhamsterNotificationCatalogueIds + secondary.enabledXhamsterNotificationCatalogueIds)
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()

        return VaultUiPreferences(
            javHideCompilations = if (primary.javHideCompilations != def.javHideCompilations) primary.javHideCompilations else secondary.javHideCompilations,
            javHideVr = if (primary.javHideVr != def.javHideVr) primary.javHideVr else secondary.javHideVr,
            actorManagementSort = pickStr(primary.actorManagementSort, secondary.actorManagementSort, def.actorManagementSort),
            actorManagementJavOnly = if (primary.actorManagementJavOnly != def.actorManagementJavOnly) primary.actorManagementJavOnly else secondary.actorManagementJavOnly,
            actorManagementManualOnly = if (primary.actorManagementManualOnly != def.actorManagementManualOnly) primary.actorManagementManualOnly else secondary.actorManagementManualOnly,
            studioManagementSort = pickStr(primary.studioManagementSort, secondary.studioManagementSort, def.studioManagementSort),
            studioManagementManualOnly = if (primary.studioManagementManualOnly != def.studioManagementManualOnly) primary.studioManagementManualOnly else secondary.studioManagementManualOnly,
            actorSceneSortMode = pickStr(primary.actorSceneSortMode, secondary.actorSceneSortMode, def.actorSceneSortMode),
            studioSceneSortMode = pickStr(primary.studioSceneSortMode, secondary.studioSceneSortMode, def.studioSceneSortMode),
            perEntitySceneSortModes = mergedPerEntity,
            vaultSortMode = pickStr(primary.vaultSortMode, secondary.vaultSortMode, def.vaultSortMode),
            bookmarksSortMode = pickStr(primary.bookmarksSortMode, secondary.bookmarksSortMode, def.bookmarksSortMode),
            savedCreatorsSortOption = pickStr(primary.savedCreatorsSortOption, secondary.savedCreatorsSortOption, def.savedCreatorsSortOption),
            pawchiveSavedSortOption = pickStr(primary.pawchiveSavedSortOption, secondary.pawchiveSavedSortOption, def.pawchiveSavedSortOption),
            kanimeSavedSortOption = pickStr(primary.kanimeSavedSortOption, secondary.kanimeSavedSortOption, def.kanimeSavedSortOption),
            ekentaiSavedSortOption = pickStr(primary.ekentaiSavedSortOption, secondary.ekentaiSavedSortOption, def.ekentaiSavedSortOption),
            onlyhavenPostGridColumns = if (primary.onlyhavenPostGridColumns != def.onlyhavenPostGridColumns) primary.onlyhavenPostGridColumns.coerceIn(2, 4) else secondary.onlyhavenPostGridColumns.coerceIn(2, 4),
            pawchivePostGridColumns = if (primary.pawchivePostGridColumns != def.pawchivePostGridColumns) primary.pawchivePostGridColumns.coerceIn(2, 4) else secondary.pawchivePostGridColumns.coerceIn(2, 4),
            customPornhubCatalogues = mergedPhCatalogues.values.toList(),
            customXhamsterCatalogues = mergedXhCatalogues.values.toList(),
            deletedCatalogIds = mergedDeletedCatalogs,
            perPornhubProfileSortModes = mergedPhProfileSorts,
            perXhamsterProfileSortModes = mergedXhProfileSorts,
            perXhamsterProfileQualityFilters = mergedXhProfileQualities,
            ekentaiReadingProgress = mergedEkentaiProgress,
            surfaceTintStrength = pickStr(primary.surfaceTintStrength, secondary.surfaceTintStrength, def.surfaceTintStrength),
            cardStatusBadgesUseAccent = if (primary.cardStatusBadgesUseAccent != def.cardStatusBadgesUseAccent) primary.cardStatusBadgesUseAccent else secondary.cardStatusBadgesUseAccent,
            sceneDetailsStageCards = if (primary.sceneDetailsStageCards != def.sceneDetailsStageCards) primary.sceneDetailsStageCards else secondary.sceneDetailsStageCards,
            sceneDetailsDominantSource = pickStr(primary.sceneDetailsDominantSource, secondary.sceneDetailsDominantSource, def.sceneDetailsDominantSource),
            sceneDetailsDominantPlayButton = if (primary.sceneDetailsDominantPlayButton != def.sceneDetailsDominantPlayButton) primary.sceneDetailsDominantPlayButton else secondary.sceneDetailsDominantPlayButton,
            sceneDetailsKeepCardPlaying = if (primary.sceneDetailsKeepCardPlaying != def.sceneDetailsKeepCardPlaying) primary.sceneDetailsKeepCardPlaying else secondary.sceneDetailsKeepCardPlaying,
            sceneDetailsHidePlayButton = if (primary.sceneDetailsHidePlayButton != def.sceneDetailsHidePlayButton) primary.sceneDetailsHidePlayButton else secondary.sceneDetailsHidePlayButton,
            sceneDetailsTrailerCapture = if (primary.sceneDetailsTrailerCapture != def.sceneDetailsTrailerCapture) primary.sceneDetailsTrailerCapture else secondary.sceneDetailsTrailerCapture,
            sceneDetailsViperGirlsEnabled = if (primary.sceneDetailsViperGirlsEnabled != def.sceneDetailsViperGirlsEnabled) primary.sceneDetailsViperGirlsEnabled else secondary.sceneDetailsViperGirlsEnabled,
            smartPowerGuardEnabled = if (primary.smartPowerGuardEnabled != def.smartPowerGuardEnabled) primary.smartPowerGuardEnabled else secondary.smartPowerGuardEnabled,
            sexMexNotificationsEnabled = if (primary.sexMexNotificationsEnabled != def.sexMexNotificationsEnabled) primary.sexMexNotificationsEnabled else secondary.sexMexNotificationsEnabled,
            pornhubNotificationsEnabled = if (primary.pornhubNotificationsEnabled != def.pornhubNotificationsEnabled) primary.pornhubNotificationsEnabled else secondary.pornhubNotificationsEnabled,
            enabledPornhubNotificationCatalogueIds = mergedPhNotifIds,
            xhamsterNotificationsEnabled = if (primary.xhamsterNotificationsEnabled != def.xhamsterNotificationsEnabled) primary.xhamsterNotificationsEnabled else secondary.xhamsterNotificationsEnabled,
            enabledXhamsterNotificationCatalogueIds = mergedXhNotifIds,
            onlyhavenNotificationsEnabled = if (primary.onlyhavenNotificationsEnabled != def.onlyhavenNotificationsEnabled) primary.onlyhavenNotificationsEnabled else secondary.onlyhavenNotificationsEnabled
        )
    }
}

/**
 * Persistent Rolling Snapshot Ring Buffer stored safely in app filesDir.
 * Retains up to 8 compressed backup restore points so accidental overwrites or restores remain 100% reversible.
 */
object VaultSnapshotStore {
    private const val LEGACY_FILE_NAME = "vault_snapshots_v1.json"
    private const val FILE_NAME_GZ = "vault_snapshots_v1.json.gz"
    private const val MAX_SNAPSHOTS = 8
    private val ioLock = Any()

    private fun dedupeKey(entry: VaultSnapshotEntry): String {
        return if (entry.payloadHash.isNotBlank()) {
            "${entry.payloadHash}_${entry.userId}"
        } else {
            entry.id
        }
    }

    fun saveSnapshot(
        context: Context,
        userId: String,
        reason: String,
        source: String,
        payload: String,
        payloadHash: String,
        compressedBytes: Int,
        itemsCount: Int,
        linksCount: Int,
        actorsCount: Int,
        studiosCount: Int,
        savedScenesCount: Int,
        historyCount: Int,
        createdAtMs: Long = System.currentTimeMillis()
    ): List<VaultSnapshotEntry> = synchronized(ioLock) {
        if (payload.isBlank() || itemsCount <= 0) {
            return loadAllInternal(context)
        }
        val cleanUid = userId.trim()
        val existing = loadAllInternal(context).toMutableList()

        // Skip duplicate snapshots with identical payloadHash for the same user (regardless of LOCAL/CLOUD source)
        val duplicateIndex = if (payloadHash.isNotBlank()) {
            existing.indexOfFirst { it.payloadHash == payloadHash && it.userId == cleanUid }
        } else {
            existing.indexOfFirst {
                it.payloadHash == payloadHash &&
                    it.userId == cleanUid &&
                    it.reason == reason &&
                    it.source == source
            }
        }
        if (duplicateIndex >= 0) {
            existing.removeAt(duplicateIndex)
        }

        val entry = VaultSnapshotEntry(
            id = UUID.randomUUID().toString(),
            userId = cleanUid,
            createdAtMs = createdAtMs,
            reason = reason,
            source = source,
            payloadHash = payloadHash,
            compressedBytes = compressedBytes,
            itemsCount = itemsCount,
            linksCount = linksCount,
            actorsCount = actorsCount,
            studiosCount = studiosCount,
            savedScenesCount = savedScenesCount,
            historyCount = historyCount,
            payload = payload
        )

        existing.add(0, entry)
        val trimmed = existing
            .sortedByDescending { it.createdAtMs }
            .distinctBy(::dedupeKey)
            .take(MAX_SNAPSHOTS)

        writeAllInternal(context, trimmed)
        filterForUser(trimmed, cleanUid)
    }

    fun mergeRemoteSnapshots(
        context: Context,
        userId: String,
        remoteSnapshots: List<SupabaseRemoteSnapshot>
    ): List<VaultSnapshotEntry> = synchronized(ioLock) {
        if (remoteSnapshots.isEmpty()) return loadForUser(context, userId)
        val cleanUid = userId.trim()
        val existing = loadAllInternal(context).toMutableList()
        for (remote in remoteSnapshots) {
            if (remote.payload.isBlank()) continue
            val alreadyExists = existing.any {
                it.payloadHash.isNotBlank() &&
                    it.payloadHash == remote.payloadHash &&
                    it.userId == cleanUid
            }
            if (!alreadyExists) {
                existing.add(
                    VaultSnapshotEntry(
                        id = remote.id.ifBlank { UUID.randomUUID().toString() },
                        userId = cleanUid,
                        createdAtMs = remote.createdAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        reason = VaultSnapshotReason.CLOUD_PREVIOUS,
                        source = "CLOUD",
                        payloadHash = remote.payloadHash,
                        compressedBytes = remote.compressedBytes,
                        itemsCount = remote.itemsCount,
                        linksCount = remote.linksCount,
                        actorsCount = remote.actorsCount,
                        studiosCount = remote.studiosCount,
                        savedScenesCount = remote.savedScenesCount,
                        historyCount = remote.historyCount,
                        payload = remote.payload
                    )
                )
            }
        }
        val trimmed = existing
            .sortedByDescending { it.createdAtMs }
            .distinctBy(::dedupeKey)
            .take(MAX_SNAPSHOTS)
        writeAllInternal(context, trimmed)
        filterForUser(trimmed, cleanUid)
    }

    fun loadForUser(context: Context, userId: String): List<VaultSnapshotEntry> = synchronized(ioLock) {
        filterForUser(loadAllInternal(context), userId.trim())
    }

    fun getById(context: Context, snapshotId: String): VaultSnapshotEntry? = synchronized(ioLock) {
        loadAllInternal(context).firstOrNull { it.id == snapshotId }
    }

    fun deleteById(context: Context, snapshotId: String, userId: String): List<VaultSnapshotEntry> = synchronized(ioLock) {
        val updated = loadAllInternal(context).filterNot { it.id == snapshotId }
        writeAllInternal(context, updated)
        filterForUser(updated, userId.trim())
    }

    fun clearAll(context: Context) = synchronized(ioLock) {
        runCatching {
            File(context.filesDir, FILE_NAME_GZ).delete()
            File(context.filesDir, LEGACY_FILE_NAME).delete()
        }
    }

    private fun filterForUser(entries: List<VaultSnapshotEntry>, cleanUid: String): List<VaultSnapshotEntry> {
        return entries.filter { it.userId.isBlank() || cleanUid.isBlank() || it.userId == cleanUid }
            .sortedByDescending { it.createdAtMs }
    }

    private fun loadAllInternal(context: Context): List<VaultSnapshotEntry> {
        return try {
            val gzFile = File(context.filesDir, FILE_NAME_GZ)
            val legacyFile = File(context.filesDir, LEGACY_FILE_NAME)
            val raw: String = when {
                gzFile.exists() -> {
                    java.util.zip.GZIPInputStream(gzFile.inputStream().buffered()).use { gis ->
                        gis.bufferedReader(Charsets.UTF_8).readText()
                    }
                }
                legacyFile.exists() -> legacyFile.readText(Charsets.UTF_8)
                else -> return emptyList()
            }
            if (raw.isBlank()) return emptyList()
            val arr = JSONArray(raw)
            val list = ArrayList<VaultSnapshotEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val payload = obj.optString("payload").trim()
                if (payload.isEmpty()) continue
                list.add(
                    VaultSnapshotEntry(
                        id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                        userId = obj.optString("userId"),
                        createdAtMs = obj.optLong("createdAtMs", 0L),
                        reason = obj.optString("reason", VaultSnapshotReason.MANUAL),
                        source = obj.optString("source", "LOCAL"),
                        payloadHash = obj.optString("payloadHash"),
                        compressedBytes = obj.optInt("compressedBytes", payload.toByteArray(Charsets.UTF_8).size),
                        itemsCount = obj.optInt("itemsCount", 0),
                        linksCount = obj.optInt("linksCount", 0),
                        actorsCount = obj.optInt("actorsCount", 0),
                        studiosCount = obj.optInt("studiosCount", 0),
                        savedScenesCount = obj.optInt("savedScenesCount", 0),
                        historyCount = obj.optInt("historyCount", 0),
                        payload = payload
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeAllInternal(context: Context, entries: List<VaultSnapshotEntry>) {
        try {
            val arr = JSONArray()
            for (e in entries) {
                arr.put(
                    JSONObject().apply {
                        put("id", e.id)
                        put("userId", e.userId)
                        put("createdAtMs", e.createdAtMs)
                        put("reason", e.reason)
                        put("source", e.source)
                        put("payloadHash", e.payloadHash)
                        put("compressedBytes", e.compressedBytes)
                        put("itemsCount", e.itemsCount)
                        put("linksCount", e.linksCount)
                        put("actorsCount", e.actorsCount)
                        put("studiosCount", e.studiosCount)
                        put("savedScenesCount", e.savedScenesCount)
                        put("historyCount", e.historyCount)
                        put("payload", e.payload)
                    }
                )
            }
            val gzFile = File(context.filesDir, FILE_NAME_GZ)
            object : java.util.zip.GZIPOutputStream(gzFile.outputStream().buffered()) {
                init {
                    def.setLevel(Deflater.BEST_COMPRESSION)
                }
            }.use { gos ->
                gos.write(arr.toString().toByteArray(Charsets.UTF_8))
            }
            val legacyFile = File(context.filesDir, LEGACY_FILE_NAME)
            if (legacyFile.exists()) {
                legacyFile.delete()
            }
        } catch (_: Exception) {
        }
    }
}
