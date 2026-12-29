package com.example.ui.util

import com.example.data.local.entity.SettingsEntity
import com.example.network.PornhubScraper
import com.example.network.StashScene
import com.example.network.XhamsterCatalogScraper
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Provider types supported for grouped Home catalogue rows and dedicated Home-style views.
 */
enum class ProviderCatalogType(
    val groupCatalogId: String,
    val displayName: String,
    val idPrefix: String
) {
    PORNHUB(
        groupCatalogId = ProviderCatalogueGrouping.GROUP_CATALOG_ID_PORNHUB,
        displayName = "Pornhub",
        idPrefix = PornhubScraper.CUSTOM_CATALOGUE_ID_PREFIX
    ),
    XHAMSTER(
        groupCatalogId = ProviderCatalogueGrouping.GROUP_CATALOG_ID_XHAMSTER,
        displayName = "XHamster",
        idPrefix = XhamsterCatalogScraper.CUSTOM_CATALOGUE_ID_PREFIX
    );

    fun matchesCatalogId(catalogId: String): Boolean = catalogId.startsWith(idPrefix)
}

object ProviderCatalogueGrouping {
    const val GROUP_CATALOG_ID_PORNHUB = "GROUP_PORNHUB"
    const val GROUP_CATALOG_ID_XHAMSTER = "GROUP_XHAMSTER"

    private val ISO_DATE_FORMATS = arrayOf(
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd",
        "yyyy/MM/dd"
    )

    fun isGrouped(settings: SettingsEntity, provider: ProviderCatalogType): Boolean = when (provider) {
        ProviderCatalogType.PORNHUB -> settings.groupPornhubCatalogs
        ProviderCatalogType.XHAMSTER -> settings.groupXhamsterCatalogs
    }

    /**
     * Merges latest scenes from all active actor catalogues belonging to a provider
     * in a stable, deduplicated order:
     * 1. Scenes with parseable timestamps are sorted newest-first across all actors.
     * 2. Scenes without timestamps (common on scraped PH/XH feeds that are already newest-first
     *    per actor) are interleaved round-robin across actors so every actor's latest video
     *    surfaces cleanly at the front of the grouped Home carousel.
     */
    fun mergeLatestScenes(
        orderedCatalogIds: List<String>,
        scenesByCatalogId: Map<String, List<StashScene>>,
        maxItems: Int = 60
    ): List<StashScene> {
        if (orderedCatalogIds.isEmpty()) return emptyList()

        val perCatalogLists = orderedCatalogIds.mapNotNull { id ->
            val list = scenesByCatalogId[id].orEmpty()
            if (list.isEmpty()) null else id to list
        }
        if (perCatalogLists.isEmpty()) return emptyList()

        data class IndexedScene(
            val scene: StashScene,
            val catalogRank: Int,
            val itemRank: Int,
            val parsedEpochMs: Long?
        )

        val deduped = LinkedHashMap<String, IndexedScene>()
        var anyTimestamp = false

        perCatalogLists.forEachIndexed { catalogRank, (_, scenes) ->
            scenes.forEachIndexed { itemRank, scene ->
                val key = sceneDedupKey(scene)
                if (key.isEmpty() || deduped.containsKey(key)) return@forEachIndexed
                val ts = parseSceneDateEpochMs(scene.date)
                if (ts != null) anyTimestamp = true
                deduped[key] = IndexedScene(
                    scene = scene,
                    catalogRank = catalogRank,
                    itemRank = itemRank,
                    parsedEpochMs = ts
                )
            }
        }

        val ordered = if (anyTimestamp) {
            deduped.values.sortedWith(
                compareByDescending<IndexedScene> { it.parsedEpochMs != null }
                    .thenByDescending { it.parsedEpochMs ?: Long.MIN_VALUE }
                    .thenBy { it.itemRank }
                    .thenBy { it.catalogRank }
                    .thenBy { it.scene.id }
            )
        } else {
            // Pure round-robin interleave: actor1[0], actor2[0], ..., actor1[1], actor2[1], ...
            deduped.values.sortedWith(
                compareBy<IndexedScene> { it.itemRank }
                    .thenBy { it.catalogRank }
                    .thenBy { it.scene.id }
            )
        }

        return ordered
            .take(maxItems.coerceAtLeast(1))
            .map { it.scene }
    }

    private fun sceneDedupKey(scene: StashScene): String {
        val id = scene.id.trim().lowercase(Locale.US)
        if (id.isNotEmpty()) return "id:$id"
        val url = scene.sceneUrls.firstOrNull()?.url.orEmpty().trim().lowercase(Locale.US)
        if (url.isNotEmpty()) return "url:$url"
        val title = scene.title.trim().lowercase(Locale.US)
        return if (title.isNotEmpty()) "title:$title" else ""
    }

    private fun parseSceneDateEpochMs(raw: String?): Long? {
        val clean = raw?.trim().orEmpty()
        if (clean.length < 8) return null
        val candidate = clean.take(25)
        for (pattern in ISO_DATE_FORMATS) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = false
                    timeZone = TimeZone.getTimeZone("UTC")
                }.parse(candidate)?.time
            }.getOrNull()
            if (parsed != null && parsed > 0L) return parsed
        }
        return null
    }
}
