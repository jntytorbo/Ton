package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.entity.parseCustomCatalogNames
import com.example.data.local.entity.resolveCatalogDisplayName
import com.example.ui.MainViewModel
import com.example.ui.components.AppMotion
import com.example.ui.components.HeaderActionIconButton
import com.example.ui.components.SettingsTokens
import com.example.ui.components.rememberRestorableLazyListState
import com.example.ui.components.rememberSettingsColors
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.LocalVaultPalette
import com.example.ui.theme.appHeaderBackground
import com.example.ui.theme.appScaffoldContainerColor
import com.example.ui.theme.appScreenBackground
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import com.example.ui.util.ProviderCatalogType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val ProviderCompactCardWidth = 224.dp
private val KEY_SANITIZE_REGEX = Regex("[^a-z0-9._-]+")

private fun sanitizeProviderKey(raw: String): String {
    val cleaned = raw.trim().lowercase().replace(KEY_SANITIZE_REGEX, "_").trim('_')
    return cleaned.ifEmpty { raw.hashCode().toString() }
}

/**
 * Home-styled screen displaying ONLY the individual actor catalogues for a grouped provider
 * (Pornhub or XHamster), reusing [HomeCatalogCarouselSection] for identical cards, carousels,
 * skeletons, and interaction behavior.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderCatalogsScreen(
    viewModel: MainViewModel,
    provider: ProviderCatalogType,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalVaultPalette.current
    val accent = LocalAccentColor.current
    val settingsColors = rememberSettingsColors()
    val navBottomInset = LocalNavBarBottomInset.current
    val coroutineScope = rememberCoroutineScope()

    val currentSettings by viewModel.settings.collectAsStateWithLifecycle()
    val deletedCatalogIds by viewModel.deletedCatalogIds.collectAsStateWithLifecycle()
    val pendingRemovingCatalogIds by viewModel.pendingRemovingCatalogIds.collectAsStateWithLifecycle()
    val loadingCatalogIds by viewModel.loadingCatalogIds.collectAsStateWithLifecycle()

    val customPornhubCatalogues by viewModel.customPornhubCatalogues.collectAsStateWithLifecycle()
    val customPornhubCatalogScenes by viewModel.customPornhubCatalogScenes.collectAsStateWithLifecycle()
    val customPornhubCatalogErrors by viewModel.customPornhubCatalogErrors.collectAsStateWithLifecycle()

    val customXhamsterCatalogues by viewModel.customXhamsterCatalogues.collectAsStateWithLifecycle()
    val customXhamsterCatalogScenes by viewModel.customXhamsterCatalogScenes.collectAsStateWithLifecycle()
    val customXhamsterCatalogErrors by viewModel.customXhamsterCatalogErrors.collectAsStateWithLifecycle()

    val customCatalogNames = remember(currentSettings.customCatalogNamesJson) {
        parseCustomCatalogNames(currentSettings.customCatalogNamesJson)
    }
    val hideHomeSortLabels = currentSettings.hideHomeCatalogSortLabels
    val sortLabelLatest = stringResource(R.string.home_sort_latest)

    val orderedIds = remember(
        provider,
        currentSettings.catalogOrder,
        currentSettings.disabledCatalogIds,
        deletedCatalogIds,
        customPornhubCatalogues,
        customXhamsterCatalogues
    ) {
        val disabledSet = currentSettings.disabledCatalogIds.toSet()
        val rawIds = when (provider) {
            ProviderCatalogType.PORNHUB -> customPornhubCatalogues
                .filter { it.id !in deletedCatalogIds && !disabledSet.contains(it.id) }
                .map { it.id }
            ProviderCatalogType.XHAMSTER -> customXhamsterCatalogues
                .filter { it.id !in deletedCatalogIds && !disabledSet.contains(it.id) }
                .map { it.id }
        }
        if (currentSettings.catalogOrder.isEmpty()) {
            rawIds
        } else {
            val baseIndexMap = HashMap<String, Int>(rawIds.size * 2)
            rawIds.forEachIndexed { idx, id -> baseIndexMap[id] = idx }
            val orderMap = currentSettings.catalogOrder.mapIndexed { idx, id -> id to idx }.toMap()
            rawIds.sortedWith(
                compareBy(
                    { orderMap[it] ?: (1000 + (baseIndexMap[it] ?: 0)) },
                    { baseIndexMap[it] ?: 0 }
                )
            )
        }
    }

    val phById = remember(customPornhubCatalogues) { customPornhubCatalogues.associateBy { it.id } }
    val xhById = remember(customXhamsterCatalogues) { customXhamsterCatalogues.associateBy { it.id } }

    fun refreshAllProviderCatalogs() {
        when (provider) {
            ProviderCatalogType.PORNHUB -> {
                orderedIds.mapNotNull { phById[it] }.forEach { cat ->
                    viewModel.loadScenesForCustomPornhubCatalogue(cat, forceRefresh = true)
                }
            }
            ProviderCatalogType.XHAMSTER -> {
                orderedIds.mapNotNull { xhById[it] }.forEach { cat ->
                    viewModel.loadScenesForCustomXhamsterCatalogue(cat, forceRefresh = true)
                }
            }
        }
    }

    // Ensure unloaded member catalogues start fetching immediately when opening the provider view
    LaunchedEffect(provider, orderedIds) {
        when (provider) {
            ProviderCatalogType.PORNHUB -> {
                orderedIds.mapNotNull { phById[it] }.forEach { cat ->
                    if (customPornhubCatalogScenes[cat.id].orEmpty().isEmpty() && !loadingCatalogIds.contains(cat.id)) {
                        viewModel.loadScenesForCustomPornhubCatalogue(cat, forceRefresh = false)
                    }
                }
            }
            ProviderCatalogType.XHAMSTER -> {
                orderedIds.mapNotNull { xhById[it] }.forEach { cat ->
                    if (customXhamsterCatalogScenes[cat.id].orEmpty().isEmpty() && !loadingCatalogIds.contains(cat.id)) {
                        viewModel.loadScenesForCustomXhamsterCatalogue(cat, forceRefresh = false)
                    }
                }
            }
        }
    }

    val scrollKey = "provider_catalogs_${provider.name.lowercase()}"
    val verticalListState = rememberRestorableLazyListState(
        scrollKey = scrollKey,
        viewModel = viewModel,
        itemCount = orderedIds.size
    )

    val pullToRefreshState = rememberPullToRefreshState()
    var isRefreshing by remember { mutableStateOf(false) }

    val anyEmptyLoading = remember(
        provider,
        orderedIds,
        loadingCatalogIds,
        customPornhubCatalogScenes,
        customXhamsterCatalogScenes
    ) {
        orderedIds.any { id ->
            loadingCatalogIds.contains(id) && when (provider) {
                ProviderCatalogType.PORNHUB -> customPornhubCatalogScenes[id].orEmpty().isEmpty()
                ProviderCatalogType.XHAMSTER -> customXhamsterCatalogScenes[id].orEmpty().isEmpty()
            }
        }
    }
    val wavePhaseState = rememberHomeSkeletonWavePhase(active = anyEmptyLoading)
    val phaseProvider: () -> Float = remember(wavePhaseState) { { wavePhaseState.value } }

    val headerTitle = remember(provider, customCatalogNames) {
        resolveCatalogDisplayName(provider.groupCatalogId, provider.displayName, customCatalogNames)
    }
    val actorCountLabel = if (orderedIds.size == 1) {
        stringResource(R.string.catalog_group_actors_count_single)
    } else {
        stringResource(R.string.catalog_group_actors_count, orderedIds.size)
    }

    val requestAnimatedRemoveCatalog: (String) -> Unit = remember(viewModel) {
        { targetCatalogId -> viewModel.scheduleDeleteManagedCatalogue(targetCatalogId) }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .appScreenBackground(palette.bg)
            .testTag("provider_catalogs_screen_${provider.name.lowercase()}"),
        containerColor = appScaffoldContainerColor(palette.bg),
        contentWindowInsets = WindowInsets.statusBars,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .appHeaderBackground(palette.bg)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .height(SettingsTokens.TopBarHeight)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    HeaderActionIconButton(
                        onClick = onBack,
                        colors = settingsColors,
                        modifier = Modifier.testTag("provider_catalogs_back_button")
                    ) { iconSize, _ ->
                        Icon(
                            imageVector = appIcon(AppIconRole.BACK),
                            contentDescription = "Back",
                            tint = settingsColors.textPrimary,
                            modifier = Modifier.size(iconSize)
                        )
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 4.dp, end = 8.dp),
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = headerTitle,
                            color = palette.textPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (orderedIds.isNotEmpty()) {
                            Text(
                                text = actorCountLabel,
                                color = palette.textSecondary,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                HeaderActionIconButton(
                    onClick = { refreshAllProviderCatalogs() },
                    colors = settingsColors,
                    modifier = Modifier.testTag("provider_catalogs_refresh_button")
                ) { iconSize, _ ->
                    Icon(
                        imageVector = appIcon(AppIconRole.REFRESH),
                        contentDescription = "Refresh $headerTitle catalogues",
                        tint = settingsColors.textPrimary,
                        modifier = Modifier.size(iconSize)
                    )
                }
            }
        }
    ) { paddingValues ->
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            state = pullToRefreshState,
            onRefresh = {
                isRefreshing = true
                refreshAllProviderCatalogs()
                coroutineScope.launch {
                    delay(700L)
                    isRefreshing = false
                }
            },
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullToRefreshState,
                    isRefreshing = isRefreshing,
                    containerColor = settingsColors.cardContainer,
                    color = accent,
                    modifier = Modifier.align(Alignment.TopCenter)
                )
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(top = paddingValues.calculateTopPadding())
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val adaptiveCardWidth = if (maxWidth >= 600.dp) {
                    ((maxWidth - 60.dp) / 2.6f).coerceIn(ProviderCompactCardWidth, 280.dp)
                } else {
                    ProviderCompactCardWidth
                }

                if (orderedIds.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 32.dp)
                            .testTag("provider_catalogs_empty_state"),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = appIcon(AppIconRole.VIDEO_LIBRARY),
                                contentDescription = null,
                                tint = palette.textMuted,
                                modifier = Modifier.size(48.dp)
                            )
                            Text(
                                text = stringResource(R.string.provider_catalogs_empty_title, provider.displayName),
                                color = palette.textPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = stringResource(R.string.provider_catalogs_empty_subtitle, provider.displayName),
                                color = palette.textSecondary,
                                fontSize = 13.5.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        state = verticalListState,
                        modifier = Modifier
                            .fillMaxSize()
                            .elasticOverscroll(
                                scrollableState = verticalListState,
                                allowStartStretch = false,
                                allowEndStretch = true
                            )
                            .testTag("provider_catalogs_list"),
                        contentPadding = PaddingValues(top = 12.dp, bottom = navBottomInset),
                        verticalArrangement = Arrangement.spacedBy(0.dp)
                    ) {
                        itemsIndexed(
                            items = orderedIds,
                            key = { _, id -> id },
                            contentType = { _, _ -> "home_catalog_carousel_row" }
                        ) { rowIndex, catalogId ->
                            val rowModel = when (provider) {
                                ProviderCatalogType.PORNHUB -> {
                                    val phCat = phById[catalogId] ?: return@itemsIndexed
                                    val phScenes = customPornhubCatalogScenes[phCat.id].orEmpty()
                                    HomeCatalogRowUiModel(
                                        catalogId = catalogId,
                                        title = resolveCatalogDisplayName(catalogId, phCat.modelName, customCatalogNames),
                                        subtitle = if (hideHomeSortLabels) "" else sortLabelLatest,
                                        separator = " • ",
                                        sectionTag = "provider_ph_${sanitizeProviderKey(phCat.id)}",
                                        rowScrollKey = "provider_row_${sanitizeProviderKey(catalogId)}",
                                        isJavStash = false,
                                        scenes = phScenes,
                                        isLoading = loadingCatalogIds.contains(phCat.id) && phScenes.isEmpty(),
                                        isLoadingMore = false,
                                        canLoadMore = false,
                                        errorMessage = customPornhubCatalogErrors[phCat.id],
                                        onRefresh = { viewModel.loadScenesForCustomPornhubCatalogue(phCat, forceRefresh = true) },
                                        onLoadMore = {},
                                        onHeaderClick = { viewModel.openCustomPornhubCatalogue(phCat) },
                                        onActorClick = { scene, perf -> viewModel.openHomeCatalogActor(scene, perf) }
                                    )
                                }
                                ProviderCatalogType.XHAMSTER -> {
                                    val xhCat = xhById[catalogId] ?: return@itemsIndexed
                                    val xhScenes = customXhamsterCatalogScenes[xhCat.id].orEmpty()
                                    HomeCatalogRowUiModel(
                                        catalogId = catalogId,
                                        title = resolveCatalogDisplayName(catalogId, xhCat.modelName, customCatalogNames),
                                        subtitle = if (hideHomeSortLabels) "" else sortLabelLatest,
                                        separator = " • ",
                                        sectionTag = "provider_xh_${sanitizeProviderKey(xhCat.id)}",
                                        rowScrollKey = "provider_row_${sanitizeProviderKey(catalogId)}",
                                        isJavStash = false,
                                        scenes = xhScenes,
                                        isLoading = loadingCatalogIds.contains(xhCat.id) && xhScenes.isEmpty(),
                                        isLoadingMore = false,
                                        canLoadMore = false,
                                        errorMessage = customXhamsterCatalogErrors[xhCat.id],
                                        onRefresh = { viewModel.loadScenesForCustomXhamsterCatalogue(xhCat, forceRefresh = true) },
                                        onLoadMore = {},
                                        onHeaderClick = { viewModel.openCustomXhamsterCatalogue(xhCat) },
                                        onActorClick = { scene, perf -> viewModel.openHomeCatalogActor(scene, perf) }
                                    )
                                }
                            }

                            val isRemovingCatalog = catalogId in pendingRemovingCatalogIds
                            val hasActiveAfter = (rowIndex + 1 until orderedIds.size).any { idx ->
                                orderedIds[idx] !in pendingRemovingCatalogIds
                            }
                            AnimatedVisibility(
                                visible = !isRemovingCatalog,
                                enter = EnterTransition.None,
                                exit = shrinkVertically(
                                    animationSpec = AppMotion.DefaultIntSizeSpec,
                                    shrinkTowards = Alignment.Top
                                ) + AppMotion.defaultScaleFadeOut(0.97f),
                                label = "provider_catalog_remove_collapse_$catalogId"
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    HomeCatalogCarouselSection(
                                        model = rowModel,
                                        rowIndex = rowIndex,
                                        cardWidth = adaptiveCardWidth,
                                        phaseProvider = phaseProvider,
                                        viewModel = viewModel,
                                        onRequestRemoveCatalogue = requestAnimatedRemoveCatalog
                                    )
                                    if (hasActiveAfter) {
                                        Spacer(modifier = Modifier.height(24.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
