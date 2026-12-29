package com.example.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.example.network.OnlyhavenCreator
import com.example.network.OnlyhavenCreatorPostSortMode
import com.example.network.OnlyhavenDisplayMode
import com.example.network.OnlyhavenMediaItem
import com.example.network.OnlyhavenScraper
import com.example.ui.MainViewModel
import com.example.ui.components.AppMotion
import com.example.ui.components.ElasticTabHorizontalPager
import com.example.ui.components.GroupedCard
import com.example.ui.components.HeaderActionIconButton
import com.example.ui.components.LocalBottomSheetDismiss
import com.example.ui.components.OnlyhavenMediaGridItem
import com.example.ui.components.OnlyhavenPreviewOverlay
import com.example.ui.components.ScrollToTopButton
import com.example.ui.components.SettingsBottomSheetOptionRow
import com.example.ui.components.SettingsDivider
import com.example.ui.components.SettingsModalBottomSheet
import com.example.ui.components.applyActorZoomAndPan
import com.example.ui.components.rememberRestorableLazyGridState
import com.example.ui.components.rememberSceneCoverRevealAlphaState
import com.example.ui.components.rememberSettingsColors
import com.example.ui.components.rememberSyncedTabPagerState
import com.example.ui.components.scrollToTopAndReset
import com.example.ui.components.sharedShimmerBackground
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.appHeaderBackground
import com.example.ui.theme.appScaffoldContainerColor
import com.example.ui.theme.appScreenBackground
import com.example.ui.theme.LocalVaultPalette
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

enum class CreatorMediaTab {
    ALL,
    IMAGES,
    VIDEOS
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreatorDetailsScreen(
    viewModel: MainViewModel,
    creator: OnlyhavenCreator
) {
    val palette = LocalVaultPalette.current
    val accent = LocalAccentColor.current
    val coroutineScope = rememberCoroutineScope()

    val creatorBaseKey = remember(creator.service, creator.id) { "${creator.service}_${creator.id}" }

    val isPawchiveCreator = remember(creator) {
        com.example.network.PawchiveScraper.isPawchiveCreator(creator)
    }

    var activeTab by rememberSaveable(creatorBaseKey) { mutableStateOf(CreatorMediaTab.ALL) }
    var sortMode by rememberSaveable(creatorBaseKey) { mutableStateOf(OnlyhavenCreatorPostSortMode.MOST_RECENT) }
    var displayMode by rememberSaveable(creatorBaseKey) { mutableStateOf(OnlyhavenDisplayMode.COLLAGES) }
    var showSortSheet by rememberSaveable { mutableStateOf(false) }

    val creatorCacheKey = remember(creatorBaseKey, sortMode, isPawchiveCreator) {
        if (isPawchiveCreator) creatorBaseKey else "${creatorBaseKey}_${sortMode.apiValue}"
    }
    val cachedDetails = remember(creatorCacheKey) { viewModel.getCachedOnlyhavenCreatorDetails(creatorCacheKey) }

    var mediaItems by remember(creatorCacheKey) { mutableStateOf(cachedDetails?.mediaItems ?: emptyList()) }
    var isLoading by remember(creatorCacheKey) { mutableStateOf(cachedDetails == null || cachedDetails.mediaItems.isEmpty()) }
    var isLoadingMore by remember(creatorCacheKey) { mutableStateOf(false) }
    var currentPage by remember(creatorCacheKey) { mutableIntStateOf(cachedDetails?.currentPage ?: 1) }
    var canLoadMore by remember(creatorCacheKey) { mutableStateOf(cachedDetails?.canLoadMore ?: true) }
    val onlyhavenSavedKeys by viewModel.savedCreatorKeys.collectAsStateWithLifecycle()
    val pawchiveSavedKeys by viewModel.savedPawchiveCreatorKeys.collectAsStateWithLifecycle()
    val savedOnlyhavenCreators by viewModel.savedOnlyhavenCreators.collectAsStateWithLifecycle()
    val savedPawchiveCreators by viewModel.savedPawchiveCreators.collectAsStateWithLifecycle()
    val creatorLookupKey = remember(creator.service, creator.id) {
        "${creator.service.trim().lowercase(java.util.Locale.US)}_${creator.id.trim().lowercase(java.util.Locale.US)}"
    }
    var editedCreatorOverride by remember(creatorLookupKey) { mutableStateOf<OnlyhavenCreator?>(null) }
    val liveSavedCreator = remember(savedOnlyhavenCreators, savedPawchiveCreators, isPawchiveCreator, creatorLookupKey) {
        val list = if (isPawchiveCreator) savedPawchiveCreators else savedOnlyhavenCreators
        list.firstOrNull {
            "${it.service.trim().lowercase(java.util.Locale.US)}_${it.id.trim().lowercase(java.util.Locale.US)}" == creatorLookupKey
        }
    }
    val effectiveCreator = liveSavedCreator ?: editedCreatorOverride ?: creator
    val isSaved = remember(onlyhavenSavedKeys, pawchiveSavedKeys, isPawchiveCreator, creatorLookupKey) {
        val source = if (isPawchiveCreator) pawchiveSavedKeys else onlyhavenSavedKeys
        source.any { it.equals(creatorLookupKey, ignoreCase = true) }
    }
    var showEditCreatorSheet by rememberSaveable { mutableStateOf(false) }
    var errorMessage by remember(creatorCacheKey) { mutableStateOf<String?>(null) }
    var loadMoreError by remember(creatorCacheKey) { mutableStateOf<String?>(null) }
    var isRefreshing by remember(creatorCacheKey) { mutableStateOf(false) }

    var selectedPreviewItem by remember { mutableStateOf<OnlyhavenMediaItem?>(null) }
    var initialPreviewIndex by remember { mutableIntStateOf(0) }

    val sortedMediaItems = remember(mediaItems, sortMode, isPawchiveCreator) {
        if (!isPawchiveCreator) {
            mediaItems
        } else {
            when (sortMode) {
                OnlyhavenCreatorPostSortMode.MOST_RECENT,
                OnlyhavenCreatorPostSortMode.IMPORT_DATE,
                OnlyhavenCreatorPostSortMode.BEST_MATCH,
                OnlyhavenCreatorPostSortMode.MOST_POPULAR -> mediaItems
                OnlyhavenCreatorPostSortMode.OLDEST -> mediaItems.sortedBy { it.publishedAt }
                OnlyhavenCreatorPostSortMode.MOST_ATTACHMENTS -> mediaItems.sortedByDescending { it.totalAttachmentsCount }
                OnlyhavenCreatorPostSortMode.VIDEO_LENGTH -> mediaItems.sortedWith(
                    compareByDescending<OnlyhavenMediaItem> { item ->
                        item.postAttachments.ifEmpty { listOf(item) }.count { it.kind == "video" }
                    }.thenByDescending { it.durationMs ?: 0L }
                )
            }
        }
    }

    val allCells = remember(sortedMediaItems, displayMode) {
        buildCreatorGridCells(sortedMediaItems, CreatorMediaTab.ALL, displayMode)
    }
    val imageCells = remember(sortedMediaItems, displayMode) {
        buildCreatorGridCells(sortedMediaItems, CreatorMediaTab.IMAGES, displayMode)
    }
    val videoCells = remember(sortedMediaItems, displayMode) {
        buildCreatorGridCells(sortedMediaItems, CreatorMediaTab.VIDEOS, displayMode)
    }
    fun cellsForTab(tab: CreatorMediaTab): List<CreatorGridCell> = when (tab) {
        CreatorMediaTab.ALL -> allCells
        CreatorMediaTab.IMAGES -> imageCells
        CreatorMediaTab.VIDEOS -> videoCells
    }

    val (pagerState, selectMediaTab) = rememberSyncedTabPagerState(
        selectedTab = activeTab.ordinal,
        pageCount = CreatorMediaTab.entries.size,
        onTabSelected = { index ->
            activeTab = CreatorMediaTab.entries.getOrElse(index) { CreatorMediaTab.ALL }
        }
    )
    val displayTabIndex = if (pagerState.isScrollInProgress) pagerState.targetPage else activeTab.ordinal
    val displayTab = CreatorMediaTab.entries.getOrElse(displayTabIndex) { CreatorMediaTab.ALL }

    fun scrollKeyForTab(tab: CreatorMediaTab): String =
        "onlyhaven_creator_${creator.service}_${creator.id}_${sortMode.apiValue}_${tab.name}_${displayMode.name}"

    val allScrollKey = remember(creator.id, creator.service, sortMode, displayMode) { scrollKeyForTab(CreatorMediaTab.ALL) }
    val imagesScrollKey = remember(creator.id, creator.service, sortMode, displayMode) { scrollKeyForTab(CreatorMediaTab.IMAGES) }
    val videosScrollKey = remember(creator.id, creator.service, sortMode, displayMode) { scrollKeyForTab(CreatorMediaTab.VIDEOS) }

    val footerExtraCount = (if (isLoadingMore) 3 else 0) + (if (loadMoreError != null) 1 else 0)
    val allGridState = rememberRestorableLazyGridState(
        scrollKey = allScrollKey,
        viewModel = viewModel,
        itemCount = allCells.size + footerExtraCount,
        isLoading = isLoading
    )
    val imagesGridState = rememberRestorableLazyGridState(
        scrollKey = imagesScrollKey,
        viewModel = viewModel,
        itemCount = imageCells.size + footerExtraCount,
        isLoading = isLoading
    )
    val videosGridState = rememberRestorableLazyGridState(
        scrollKey = videosScrollKey,
        viewModel = viewModel,
        itemCount = videoCells.size + footerExtraCount,
        isLoading = isLoading
    )

    fun gridStateForTab(tab: CreatorMediaTab) = when (tab) {
        CreatorMediaTab.ALL -> allGridState
        CreatorMediaTab.IMAGES -> imagesGridState
        CreatorMediaTab.VIDEOS -> videosGridState
    }
    val activeGridState = gridStateForTab(displayTab)

    var isModelHeaderVisible by remember { mutableStateOf(true) }

    val isAtTop by remember(activeGridState) {
        derivedStateOf {
            activeGridState.firstVisibleItemIndex == 0 && activeGridState.firstVisibleItemScrollOffset <= 4
        }
    }

    LaunchedEffect(isAtTop) {
        if (isAtTop) {
            isModelHeaderVisible = true
        }
    }

    LaunchedEffect(displayTab, displayMode, sortMode) {
        isModelHeaderVisible = true
    }

    var loadMediaJob by remember { mutableStateOf<Job?>(null) }
    val latestMediaItems by rememberUpdatedState(mediaItems)
    val latestCreatorCacheKey by rememberUpdatedState(creatorCacheKey)

    fun loadMedia(
        page: Int,
        append: Boolean = false,
        targetSort: OnlyhavenCreatorPostSortMode = sortMode,
        manualRefresh: Boolean = false
    ) {
        if (append && (isLoading || isLoadingMore || !canLoadMore || loadMediaJob?.isActive == true)) return
        val targetCacheKey = if (isPawchiveCreator) creatorBaseKey else "${creatorBaseKey}_${targetSort.apiValue}"
        if (!append) {
            loadMediaJob?.cancel()
            isLoadingMore = false
            if (manualRefresh && latestMediaItems.isNotEmpty()) {
                isRefreshing = true
            } else {
                isLoading = true
            }
            errorMessage = null
            loadMoreError = null
        } else {
            isLoadingMore = true
            loadMoreError = null
        }

        var jobRef: Job? = null
        val launched = coroutineScope.launch {
            try {
                val fetched = OnlyhavenScraper.getCreatorMedia(
                    service = creator.service,
                    creatorId = creator.id,
                    creatorName = creator.name,
                    page = page,
                    sort = targetSort.apiValue,
                    profileUrl = creator.profileUrl
                )
                val baseItems = if (targetCacheKey == latestCreatorCacheKey) {
                    latestMediaItems
                } else {
                    viewModel.getCachedOnlyhavenCreatorDetails(targetCacheKey)?.mediaItems.orEmpty()
                }
                val updated = if (append) {
                    val existingIds = baseItems.map { it.postId.ifEmpty { it.id } }.toSet()
                    val newUnique = fetched.filter { it.postId.ifEmpty { it.id } !in existingIds }
                    baseItems + newUnique
                } else {
                    fetched.distinctBy { it.postId.ifEmpty { it.id } }
                }
                val hasMore = if (append) {
                    fetched.isNotEmpty() && updated.size > baseItems.size
                } else {
                    fetched.isNotEmpty()
                }
                if (targetCacheKey == latestCreatorCacheKey) {
                    mediaItems = updated
                    currentPage = page
                    canLoadMore = hasMore
                    errorMessage = null
                    loadMoreError = null
                }
                if (updated.isNotEmpty()) {
                    viewModel.putCachedOnlyhavenCreatorDetails(
                        creatorKey = targetCacheKey,
                        creator = creator,
                        mediaItems = updated,
                        currentPage = page,
                        canLoadMore = hasMore
                    )
                    if (!append) {
                        viewModel.refreshSavedOnlyhavenCreatorIfPresent(creator)
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (targetCacheKey == latestCreatorCacheKey) {
                    if (!append && latestMediaItems.isEmpty()) {
                        errorMessage = e.message ?: "Failed to load creator media"
                    } else if (append) {
                        loadMoreError = e.message ?: "Failed to load more media"
                    }
                }
            } finally {
                if ((loadMediaJob === jobRef || loadMediaJob?.isActive != true) && targetCacheKey == latestCreatorCacheKey) {
                    isLoading = false
                    isLoadingMore = false
                    isRefreshing = false
                }
            }
        }
        jobRef = launched
        loadMediaJob = launched
    }

    val transitionSettledState = com.example.ui.components.LocalScreenTransitionSettledState.current

    LaunchedEffect(creatorCacheKey) {
        val cached = viewModel.getCachedOnlyhavenCreatorDetails(creatorCacheKey)
        if (cached != null && cached.mediaItems.isNotEmpty()) {
            mediaItems = cached.mediaItems
            currentPage = cached.currentPage
            canLoadMore = cached.canLoadMore
            isLoading = false
            isLoadingMore = false
            errorMessage = null
            loadMoreError = null
        } else {
            mediaItems = emptyList()
            currentPage = 1
            canLoadMore = true
            isLoadingMore = false
            loadMoreError = null
            com.example.ui.components.awaitScreenTransitionSettled(transitionSettledState)
            loadMedia(1, append = false, targetSort = sortMode)
        }
    }

    // Infinite scroll detection
    val shouldLoadMore = remember(activeGridState) {
        derivedStateOf {
            val layoutInfo = activeGridState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            val lastVisibleItemIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            totalItems > 0 && lastVisibleItemIndex >= totalItems - 6
        }
    }

    LaunchedEffect(shouldLoadMore.value, isLoading, isLoadingMore, canLoadMore, loadMoreError) {
        if (shouldLoadMore.value && !isLoading && !isLoadingMore && canLoadMore && loadMoreError == null) {
            loadMedia(currentPage + 1, append = true, targetSort = sortMode)
        }
    }



    com.example.ui.components.SafeScreenBackHandler {
        if (selectedPreviewItem != null) {
            selectedPreviewItem = null
        } else {
            viewModel.navigateBack()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        val settingsColors = com.example.ui.components.rememberSettingsColors()
        val statusBarTopPadding = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        Scaffold(
            modifier = Modifier.fillMaxSize().appScreenBackground(palette.bg),
            containerColor = appScaffoldContainerColor(palette.bg),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                val totalTopBarHeight = statusBarTopPadding + com.example.ui.components.SettingsTokens.TopBarHeight
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(totalTopBarHeight)
                        .appHeaderBackground(palette.bg)
                        .testTag("tophead_bar")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = statusBarTopPadding)
                            .height(com.example.ui.components.SettingsTokens.TopBarHeight)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            com.example.ui.components.SettingsCircleIconButton(
                                icon = appIcon(AppIconRole.BACK),
                                contentDescription = "Back",
                                onClick = {
                                    if (selectedPreviewItem != null) {
                                        selectedPreviewItem = null
                                    } else {
                                        viewModel.navigateBack()
                                    }
                                },
                                colors = settingsColors,
                                modifier = Modifier.testTag("back_button")
                            )

                            Text(
                                text = "Creator Details",
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 20.sp,
                                    lineHeight = 24.sp
                                ),
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("tophead_title")
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            HeaderActionIconButton(
                                onClick = { showEditCreatorSheet = true },
                                colors = settingsColors,
                                modifier = Modifier.testTag("creator_details_edit_button")
                            ) { iconSize, _ ->
                                Icon(
                                    imageVector = appIcon(AppIconRole.EDIT),
                                    contentDescription = "Edit Creator",
                                    tint = settingsColors.textPrimary,
                                    modifier = Modifier.size(iconSize)
                                )
                            }

                            val isCustomized = sortMode != OnlyhavenCreatorPostSortMode.MOST_RECENT ||
                                displayMode != OnlyhavenDisplayMode.COLLAGES
                            HeaderActionIconButton(
                                onClick = { showSortSheet = true },
                                colors = settingsColors,
                                modifier = Modifier.testTag("creator_details_sort_button"),
                                overlay = if (isCustomized) {
                                    { showCircles ->
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(
                                                    top = if (showCircles) 7.dp else 9.dp,
                                                    end = if (showCircles) 7.dp else 9.dp
                                                )
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(accent)
                                        )
                                    }
                                } else null
                            ) { iconSize, _ ->
                                Icon(
                                    imageVector = appIcon(AppIconRole.SORT),
                                    contentDescription = "Sort & Display",
                                    tint = settingsColors.textPrimary,
                                    modifier = Modifier.size(iconSize)
                                )
                            }

                            var isPopAnimating by remember { mutableStateOf(false) }
                            val heartScale by animateFloatAsState(
                                targetValue = if (isPopAnimating) 1.14f else 1f,
                                animationSpec = AppMotion.DefaultFloatSpec,
                                label = "heart_soft_pulse",
                                finishedListener = { isPopAnimating = false }
                            )
                            com.example.ui.components.SettingsCircleIconButton(
                                icon = appIcon(AppIconRole.HEART, isActive = isSaved),
                                contentDescription = if (isSaved) "Unsave Creator" else "Save Creator",
                                onClick = {
                                    isPopAnimating = true
                                    if (isPawchiveCreator) {
                                        viewModel.toggleSavePawchiveCreator(effectiveCreator)
                                    } else {
                                        viewModel.toggleSaveOnlyhavenCreator(effectiveCreator)
                                    }
                                },
                                colors = settingsColors,
                                modifier = Modifier
                                    .graphicsLayer {
                                        scaleX = heartScale
                                        scaleY = heartScale
                                    }
                                    .testTag("save_creator_details_button")
                            )
                        }
                    }
                }
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                // 1. Creator Profile Header Info
                Surface(
                    color = palette.bg,
                    shadowElevation = 0.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        AnimatedVisibility(
                            visible = isModelHeaderVisible,
                            enter = AppMotion.DefaultExpandVertically + slideInHorizontally(
                                animationSpec = AppMotion.DefaultIntOffsetSpec
                            ) { width -> -(width * AppMotion.HeaderSearchCounterSlideFraction).toInt() },
                            exit = AppMotion.DefaultShrinkVertically + slideOutHorizontally(
                                animationSpec = AppMotion.DefaultIntOffsetSpec
                            ) { width -> -(width * AppMotion.HeaderSearchCounterSlideFraction).toInt() }
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 16.dp, bottom = 14.dp, start = 16.dp, end = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                            val displayTitle = effectiveCreator.displayName.ifBlank { effectiveCreator.name }.ifBlank { "Creator" }
                            val initials = displayTitle.take(2).uppercase(java.util.Locale.US)

                            // Circular Avatar (with live Adjust Photo framing)
                            if (effectiveCreator.avatarUrl.isNotEmpty()) {
                                val context = LocalContext.current
                                val biasX = ((effectiveCreator.avatarPosX.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: 50f) - 50f) / 50f
                                val biasY = ((effectiveCreator.avatarPosY.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: 50f) - 50f) / 50f
                                val safeZoom = effectiveCreator.avatarZoom.takeIf { it.isFinite() }?.coerceIn(1f, 3f) ?: 1f
                                val avatarRequest = remember(effectiveCreator.avatarUrl, context) {
                                    ImageRequest.Builder(context)
                                        .data(effectiveCreator.avatarUrl)
                                        .size(288, 288)
                                        .precision(Precision.INEXACT)
                                        .allowHardware(true)
                                        .crossfade(false)
                                        .build()
                                }
                                var isAvatarLoaded by remember(effectiveCreator.avatarUrl) { mutableStateOf(false) }
                                var isAvatarError by remember(effectiveCreator.avatarUrl) { mutableStateOf(false) }
                                val avatarAlphaState = rememberSceneCoverRevealAlphaState(
                                    isImageLoaded = isAvatarLoaded,
                                    isImageError = isAvatarError,
                                    label = "creator_details_avatar_alpha"
                                )
                                val avatarScaleState = animateFloatAsState(
                                    targetValue = if (isAvatarLoaded && !isAvatarError) 1f else 0.92f,
                                    animationSpec = AppMotion.DefaultFloatSpec,
                                    label = "creator_details_avatar_scale"
                                )
                                val showAvatarShimmer by remember(effectiveCreator.avatarUrl) {
                                    derivedStateOf { avatarAlphaState.value < 0.99f }
                                }
                                Box(
                                    modifier = Modifier
                                        .size(96.dp)
                                        .clip(CircleShape)
                                        .border(2.5.dp, accent, CircleShape)
                                        .background(palette.border),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isAvatarError) {
                                        Text(
                                            text = initials,
                                            color = accent,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 24.sp
                                        )
                                    } else {
                                        if (showAvatarShimmer) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .graphicsLayer { alpha = 1f - avatarAlphaState.value }
                                                    .sharedShimmerBackground()
                                            )
                                        }
                                        AsyncImage(
                                            model = avatarRequest,
                                            contentDescription = displayTitle,
                                            contentScale = ContentScale.Crop,
                                            alignment = BiasAlignment(biasX, biasY),
                                            onSuccess = {
                                                isAvatarLoaded = true
                                                isAvatarError = false
                                            },
                                            onError = {
                                                isAvatarLoaded = true
                                                isAvatarError = true
                                            },
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .graphicsLayer {
                                                    alpha = avatarAlphaState.value
                                                    scaleX = avatarScaleState.value
                                                    scaleY = avatarScaleState.value
                                                }
                                                .applyActorZoomAndPan(safeZoom, biasX, biasY)
                                        )
                                    }
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(96.dp)
                                        .clip(CircleShape)
                                        .background(accent.copy(alpha = 0.2f))
                                        .border(2.5.dp, accent, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = initials,
                                        color = accent,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 24.sp
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            Text(
                                text = displayTitle,
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )

                            if (creator.displayName.isNotBlank() &&
                                creator.name.isNotBlank() &&
                                !creator.displayName.equals(creator.name, ignoreCase = true)
                            ) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "@${creator.name}",
                                    fontSize = 14.sp,
                                    color = palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        }

                        // 2. Tab Selector Row (ALL, Images, Videos) synced 1:1 with horizontal pager
                        val indicatorBias = (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                            .coerceIn(0f, 2f) - 1f

                        val allTabColor by animateColorAsState(
                            targetValue = if (displayTab == CreatorMediaTab.ALL) accent else palette.textSecondary,
                            animationSpec = AppMotion.DefaultColorSpec,
                            label = "all_tab_color"
                        )
                        val imagesTabColor by animateColorAsState(
                            targetValue = if (displayTab == CreatorMediaTab.IMAGES) accent else palette.textSecondary,
                            animationSpec = AppMotion.DefaultColorSpec,
                            label = "images_tab_color"
                        )
                        val videosTabColor by animateColorAsState(
                            targetValue = if (displayTab == CreatorMediaTab.VIDEOS) accent else palette.textSecondary,
                            animationSpec = AppMotion.DefaultColorSpec,
                            label = "videos_tab_color"
                        )

                        Column(modifier = Modifier.fillMaxWidth()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                            ) {
                                Row(modifier = Modifier.fillMaxSize()) {
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                                onClick = { selectMediaTab(CreatorMediaTab.ALL.ordinal) }
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "ALL",
                                            fontWeight = if (displayTab == CreatorMediaTab.ALL) FontWeight.Bold else FontWeight.SemiBold,
                                            color = allTabColor,
                                            fontSize = 14.sp
                                        )
                                    }

                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                                onClick = { selectMediaTab(CreatorMediaTab.IMAGES.ordinal) }
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "Images",
                                            fontWeight = if (displayTab == CreatorMediaTab.IMAGES) FontWeight.Bold else FontWeight.SemiBold,
                                            color = imagesTabColor,
                                            fontSize = 14.sp
                                        )
                                    }

                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxHeight()
                                            .clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                                onClick = { selectMediaTab(CreatorMediaTab.VIDEOS.ordinal) }
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "Videos",
                                            fontWeight = if (displayTab == CreatorMediaTab.VIDEOS) FontWeight.Bold else FontWeight.SemiBold,
                                            color = videosTabColor,
                                            fontSize = 14.sp
                                        )
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.dp)
                                        .align(Alignment.BottomCenter)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(1f / 3f)
                                            .fillMaxHeight()
                                            .align(BiasAlignment(indicatorBias, 0f))
                                            .background(accent)
                                    )
                                }
                            }
                            HorizontalDivider(color = palette.border)
                        }
                    }
                }

                // 3. Instagram-Style 4:5 Vertical Portrait Grid with unified horizontal pager
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .weight(1f)
                ) {
                    ElasticTabHorizontalPager(
                        state = pagerState,
                        pageCount = CreatorMediaTab.entries.size,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("creator_details_pager")
                    ) { page ->
                        val pageTab = CreatorMediaTab.entries.getOrElse(page) { CreatorMediaTab.ALL }
                        val pageCells = cellsForTab(pageTab)
                        val pageGridState = gridStateForTab(pageTab)
                        val pageNestedScrollConnection = remember(pageGridState) {
                            object : NestedScrollConnection {
                                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                                    val delta = available.y
                                    val canCollapse = pageGridState.layoutInfo.totalItemsCount > 6 && (
                                        pageGridState.canScrollForward ||
                                            pageGridState.firstVisibleItemIndex > 0 ||
                                            pageGridState.firstVisibleItemScrollOffset > 0
                                        )
                                    if (delta < -18f && isModelHeaderVisible && canCollapse) {
                                        isModelHeaderVisible = false
                                    } else if (delta > 18f && !isModelHeaderVisible) {
                                        isModelHeaderVisible = true
                                    }
                                    return Offset.Zero
                                }
                            }
                        }

                        val contentState = when {
                            isLoading && mediaItems.isEmpty() -> 0
                            errorMessage != null && mediaItems.isEmpty() -> 1
                            pageCells.isEmpty() -> 2
                            else -> 3
                        }

                        AnimatedContent(
                            targetState = contentState,
                            transitionSpec = AppMotion.horizontalStateTransitionSpec(),
                            label = "creator_details_state_${pageTab.name}",
                            modifier = Modifier.fillMaxSize()
                        ) { state ->
                            when (state) {
                                0 -> {
                                    LazyVerticalGrid(
                                        columns = GridCells.Fixed(3),
                                        userScrollEnabled = false,
                                        contentPadding = PaddingValues(
                                            start = 2.dp,
                                            end = 2.dp,
                                            bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 8.dp,
                                            top = 0.dp
                                        ),
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .testTag("creator_details_skeleton_grid")
                                    ) {
                                        items(
                                            count = 12,
                                            key = { index -> "creator_media_initial_skeleton_${pageTab.name}_$index" }
                                        ) { index ->
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(4f / 5f)
                                                    .clip(RoundedCornerShape(3.dp))
                                                    .sharedShimmerBackground(staggerIndex = index)
                                            )
                                        }
                                    }
                                }

                                1 -> {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = com.example.ui.components.SettingsTokens.PageGutter, vertical = 20.dp),
                                        contentAlignment = Alignment.TopCenter
                                    ) {
                                        DirectoryEmptyStateCard(
                                            icon = appIcon(AppIconRole.ERROR),
                                            title = "Connection issue",
                                            subtitle = errorMessage ?: "Failed to load media",
                                            actionLabel = "Retry",
                                            onActionClick = { loadMedia(1) },
                                            colors = settingsColors,
                                            modifier = Modifier
                                                .widthIn(max = 600.dp)
                                                .testTag("creator_details_error_card")
                                        )
                                    }
                                }

                                2 -> {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = com.example.ui.components.SettingsTokens.PageGutter, vertical = 20.dp),
                                        contentAlignment = Alignment.TopCenter
                                    ) {
                                        val showLoadMore = pageTab != CreatorMediaTab.ALL &&
                                            mediaItems.isNotEmpty() &&
                                            canLoadMore &&
                                            !isLoadingMore
                                        DirectoryEmptyStateCard(
                                            icon = appIcon(
                                                when (pageTab) {
                                                    CreatorMediaTab.ALL -> AppIconRole.GALLERY
                                                    CreatorMediaTab.IMAGES -> AppIconRole.GALLERY
                                                    CreatorMediaTab.VIDEOS -> AppIconRole.VIDEOCAM
                                                }
                                            ),
                                            title = creatorDetailsEmptyStateTitle(pageTab),
                                            subtitle = if (showLoadMore) {
                                                "Nothing on loaded pages yet. Load more posts to keep searching."
                                            } else {
                                                "This creator has no matching media to display."
                                            },
                                            actionLabel = if (showLoadMore) "Load more posts" else null,
                                            onActionClick = if (showLoadMore) {
                                                { loadMedia(currentPage + 1, append = true, targetSort = sortMode) }
                                            } else null,
                                            colors = settingsColors,
                                            modifier = Modifier
                                                .widthIn(max = 600.dp)
                                                .testTag("creator_details_empty_text")
                                        )
                                    }
                                }

                                else -> {
                                    val pullRefreshState = rememberPullToRefreshState()
                                    PullToRefreshBox(
                                        state = pullRefreshState,
                                        isRefreshing = isRefreshing,
                                        onRefresh = {
                                            loadMedia(1, append = false, targetSort = sortMode, manualRefresh = true)
                                        },
                                        indicator = {
                                            PullToRefreshDefaults.Indicator(
                                                state = pullRefreshState,
                                                isRefreshing = isRefreshing,
                                                containerColor = settingsColors.cardContainer,
                                                color = settingsColors.textPrimary,
                                                modifier = Modifier.align(Alignment.TopCenter)
                                            )
                                        },
                                        modifier = Modifier.fillMaxSize()
                                    ) {
                                        LazyVerticalGrid(
                                            state = pageGridState,
                                            columns = GridCells.Fixed(3),
                                            contentPadding = PaddingValues(
                                                start = 2.dp,
                                                end = 2.dp,
                                                bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 8.dp,
                                                top = 0.dp
                                            ),
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .elasticOverscroll(
                                                    scrollableState = pageGridState,
                                                    allowStartStretch = false,
                                                    allowEndStretch = true
                                                )
                                                .nestedScroll(pageNestedScrollConnection)
                                                .testTag("creator_details_grid")
                                        ) {
                                            itemsIndexed(
                                                items = pageCells,
                                                key = { idx, cell ->
                                                    "${pageTab.name}_${displayMode.apiValue}_${cell.parentPost.postId.ifEmpty { cell.parentPost.id }}_${cell.targetAttachment.id}_${cell.targetAttachment.sha256}_${cell.attachmentIndex}_$idx"
                                                }
                                            ) { _, cell ->
                                                OnlyhavenMediaGridItem(
                                                    mediaItem = cell.parentPost,
                                                    targetAttachment = cell.targetAttachment,
                                                    showMultiBadge = cell.showMultiBadge,
                                                    palette = palette,
                                                    onClick = {
                                                        initialPreviewIndex = cell.attachmentIndex
                                                        selectedPreviewItem = cell.parentPost
                                                    }
                                                )
                                            }

                                            if (isLoadingMore) {
                                                items(
                                                    count = 3,
                                                    key = { idx -> "creator_media_load_more_skeleton_${pageTab.name}_$idx" }
                                                ) { idx ->
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .aspectRatio(4f / 5f)
                                                            .clip(RoundedCornerShape(3.dp))
                                                            .sharedShimmerBackground(staggerIndex = idx)
                                                            .testTag("creator_details_load_more_skeleton")
                                                    )
                                                }
                                            } else if (loadMoreError != null) {
                                                item(
                                                    key = "creator_media_load_more_error_${pageTab.name}",
                                                    span = { GridItemSpan(maxLineSpan) }
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        DirectoryEmptyStateCard(
                                                            icon = appIcon(AppIconRole.ERROR),
                                                            title = "Couldn't load more posts",
                                                            subtitle = loadMoreError ?: "Tap retry to continue.",
                                                            actionLabel = "Retry",
                                                            onActionClick = {
                                                                loadMedia(currentPage + 1, append = true, targetSort = sortMode)
                                                            },
                                                            colors = settingsColors,
                                                            modifier = Modifier
                                                                .widthIn(max = 600.dp)
                                                                .testTag("creator_details_load_more_error")
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val showScrollToTop by remember(activeGridState) {
                        derivedStateOf {
                            activeGridState.firstVisibleItemIndex > 2 ||
                                (activeGridState.firstVisibleItemIndex > 0 && activeGridState.firstVisibleItemScrollOffset > 80)
                        }
                    }

                    ScrollToTopButton(
                        visible = showScrollToTop,
                        onClick = {
                            coroutineScope.launch {
                                isModelHeaderVisible = true
                                val currentTab = CreatorMediaTab.entries.getOrElse(pagerState.currentPage) { CreatorMediaTab.ALL }
                                val currentScrollKey = when (currentTab) {
                                    CreatorMediaTab.ALL -> allScrollKey
                                    CreatorMediaTab.IMAGES -> imagesScrollKey
                                    CreatorMediaTab.VIDEOS -> videosScrollKey
                                }
                                gridStateForTab(currentTab).scrollToTopAndReset(currentScrollKey, viewModel)
                            }
                        },
                        modifier = Modifier.align(Alignment.BottomEnd),
                        size = 42.dp,
                        bottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 20.dp,
                        endPadding = 18.dp
                    )
                }
            }
        }
    }

    // 4. Unified Full-Screen Edge-to-Edge Immersive Preview Overlay
    OnlyhavenPreviewOverlay(
        parentPost = selectedPreviewItem,
        creator = effectiveCreator,
        initialIndex = initialPreviewIndex,
        onDismiss = { selectedPreviewItem = null },
        viewModel = viewModel
    )

    // 4b. Edit Creator Details Bottom Sheet
    if (showEditCreatorSheet) {
        com.example.ui.components.EditOnlyhavenCreatorSheet(
            creator = effectiveCreator,
            onSave = { updated ->
                editedCreatorOverride = updated
                viewModel.updateOnlyhavenCreator(updated, saveIfNotSaved = true)
            },
            onDismiss = { showEditCreatorSheet = false }
        )
    }

    // 5. Sort & Display Mode (Collages / Separate) Bottom Sheet
    if (showSortSheet) {
        val sortSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val settingsColors = rememberSettingsColors()
        val isCustomized = sortMode != OnlyhavenCreatorPostSortMode.MOST_RECENT ||
            displayMode != OnlyhavenDisplayMode.COLLAGES

        SettingsModalBottomSheet(
            title = "Sort & Display",
            onDismissRequest = { showSortSheet = false },
            sheetState = sortSheetState,
            colors = settingsColors,
            trailingAction = if (isCustomized) {
                {
                    val animatedDismiss = LocalBottomSheetDismiss.current ?: { showSortSheet = false }
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(CircleShape)
                            .clickable {
                                sortMode = OnlyhavenCreatorPostSortMode.MOST_RECENT
                                displayMode = OnlyhavenDisplayMode.COLLAGES
                                animatedDismiss()
                            }
                            .testTag("creator_details_sort_reset_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .height(36.dp)
                                .clip(CircleShape)
                                .background(settingsColors.buttonContainer)
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Reset",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accent
                            )
                        }
                    }
                }
            } else {
                null
            }
        ) {
            val animatedDismiss = LocalBottomSheetDismiss.current ?: { showSortSheet = false }
            val availableSortModes = remember(isPawchiveCreator) {
                if (isPawchiveCreator) {
                    listOf(
                        OnlyhavenCreatorPostSortMode.MOST_RECENT,
                        OnlyhavenCreatorPostSortMode.OLDEST,
                        OnlyhavenCreatorPostSortMode.MOST_ATTACHMENTS,
                        OnlyhavenCreatorPostSortMode.VIDEO_LENGTH
                    )
                } else {
                    OnlyhavenCreatorPostSortMode.entries
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "DISPLAY",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.7.sp,
                        color = settingsColors.textSecondary,
                        modifier = Modifier.padding(horizontal = 6.dp)
                    )

                    com.example.ui.components.SlidingCapsuleTabBar(
                        tabs = remember {
                            listOf(
                                OnlyhavenDisplayMode.COLLAGES.displayName to AppIconRole.GALLERY,
                                OnlyhavenDisplayMode.SEPARATE.displayName to AppIconRole.CAROUSEL
                            )
                        },
                        selectedIndex = displayMode.ordinal,
                        onSelectTab = { index ->
                            displayMode = OnlyhavenDisplayMode.entries.getOrElse(index) {
                                OnlyhavenDisplayMode.COLLAGES
                            }
                            animatedDismiss()
                        },
                        colors = settingsColors,
                        testTagPrefix = "creator_display_mode",
                        contentPadding = PaddingValues(0.dp),
                        testTagForIndex = { index, _ ->
                            val mode = OnlyhavenDisplayMode.entries.getOrElse(index) {
                                OnlyhavenDisplayMode.COLLAGES
                            }
                            "creator_display_mode_${mode.apiValue}"
                        }
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "SORT BY",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.7.sp,
                        color = settingsColors.textSecondary,
                        modifier = Modifier.padding(horizontal = 6.dp)
                    )

                    GroupedCard(colors = settingsColors) {
                        availableSortModes.forEachIndexed { index, mode ->
                            if (index > 0) {
                                SettingsDivider(colors = settingsColors)
                            }
                            val isSelected = sortMode == mode
                            SettingsBottomSheetOptionRow(
                                title = mode.displayName,
                                selected = isSelected,
                                colors = settingsColors,
                                modifier = Modifier.testTag("creator_sort_option_${mode.apiValue}"),
                                onClick = {
                                    sortMode = mode
                                    animatedDismiss()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun creatorDetailsEmptyStateTitle(tab: CreatorMediaTab): String = when (tab) {
    CreatorMediaTab.ALL -> "No posts found"
    CreatorMediaTab.IMAGES -> "No images found"
    CreatorMediaTab.VIDEOS -> "No videos found"
}

private fun buildCreatorGridCells(
    items: List<OnlyhavenMediaItem>,
    tab: CreatorMediaTab,
    displayMode: OnlyhavenDisplayMode
): List<CreatorGridCell> = buildList {
    for (post in items) {
        val attachments = post.postAttachments.ifEmpty { listOf(post) }
        if (displayMode == OnlyhavenDisplayMode.COLLAGES) {
            when (tab) {
                CreatorMediaTab.ALL -> {
                    add(
                        CreatorGridCell(
                            parentPost = post,
                            targetAttachment = attachments.first(),
                            attachmentIndex = 0,
                            showMultiBadge = post.isMultiMedia
                        )
                    )
                }
                CreatorMediaTab.IMAGES -> {
                    val idx = attachments.indexOfFirst { it.kind == "image" || it.kind == "gif" }
                    if (idx >= 0) {
                        add(
                            CreatorGridCell(
                                parentPost = post,
                                targetAttachment = attachments[idx],
                                attachmentIndex = idx,
                                showMultiBadge = post.isMultiMedia
                            )
                        )
                    }
                }
                CreatorMediaTab.VIDEOS -> {
                    val idx = attachments.indexOfFirst { it.kind == "video" }
                    if (idx >= 0) {
                        add(
                            CreatorGridCell(
                                parentPost = post,
                                targetAttachment = attachments[idx],
                                attachmentIndex = idx,
                                showMultiBadge = post.isMultiMedia
                            )
                        )
                    }
                }
            }
        } else {
            attachments.forEachIndexed { idx, att ->
                val matchesTab = when (tab) {
                    CreatorMediaTab.ALL -> true
                    CreatorMediaTab.IMAGES -> att.kind == "image" || att.kind == "gif"
                    CreatorMediaTab.VIDEOS -> att.kind == "video"
                }
                if (matchesTab) {
                    add(
                        CreatorGridCell(
                            parentPost = post,
                            targetAttachment = att,
                            attachmentIndex = idx,
                            showMultiBadge = false
                        )
                    )
                }
            }
        }
    }
}

private data class CreatorGridCell(
    val parentPost: OnlyhavenMediaItem,
    val targetAttachment: OnlyhavenMediaItem,
    val attachmentIndex: Int,
    val showMultiBadge: Boolean
)

