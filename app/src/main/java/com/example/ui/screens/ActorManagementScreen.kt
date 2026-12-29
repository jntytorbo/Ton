package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.decode.DataSource
import com.example.R
import com.example.data.local.entity.ActorEntity
import com.example.ui.MainViewModel
import com.example.ui.components.AppMotion
import com.example.ui.components.AppSwitch
import com.example.ui.components.GroupedCard
import com.example.ui.components.LocalBottomSheetDismiss
import com.example.ui.components.PasteTrailingIcon
import com.example.ui.components.SceneInputField
import com.example.ui.components.SettingsBottomSheetActionRow
import com.example.ui.components.SettingsBottomSheetHeader
import com.example.ui.components.SettingsBottomSheetOptionRow
import com.example.ui.components.SettingsDivider
import com.example.ui.components.SettingsExpandableVisibility
import com.example.ui.components.SettingsModalBottomSheet
import com.example.ui.components.SettingsRow
import com.example.ui.components.SettingsSectionHeader
import com.example.ui.components.SettingsTokens
import com.example.ui.components.ShimmerBrush
import com.example.ui.components.applyActorZoomAndPan
import com.example.ui.components.isAppLightTheme
import com.example.ui.components.rememberSceneCoverRevealState
import com.example.ui.components.rememberSettingsColors
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.appInnerSurfaceBackground
import com.example.ui.theme.LocalBetaTestPrivacy
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import com.example.ui.theme.privacyImageBlur
import java.util.UUID

private val PrivacyScrim = Color.Black.copy(alpha = 0.75f)

enum class ManagementSortOption {
    NAME_AZ,
    NAME_ZA,
    NEWEST,
    OLDEST
}

@Composable
internal fun ActorsManagementPageContent(
    viewModel: MainViewModel,
    actors: List<ActorEntity>,
    javFilteredActors: List<ActorEntity>,
    filteredActors: List<ActorEntity>,
    sortOption: ManagementSortOption,
    javOnly: Boolean,
    manualOnly: Boolean,
    searchQuery: String,
    listState: androidx.compose.foundation.lazy.LazyListState,
    topPadding: Dp,
    onClearSearch: () -> Unit,
    onOpenAddDialog: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()
    val isLight = isAppLightTheme()
    val circleBorderColor = if (isLight) Color.Black.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.90f)

    Box(
        modifier = modifier.appInnerSurfaceBackground(settingsColors.background)
    ) {
        if (actors.isEmpty()) {
            DirectoryEmptyStateCard(
                icon = appIcon(AppIconRole.ACTOR),
                title = "No actors in library",
                subtitle = "Save performers from scenes or add an actor manually to build your directory.",
                actionLabel = "Add Actor",
                onActionClick = onOpenAddDialog,
                usePrimaryCta = true,
                actionTestTag = "actors_empty_add_button",
                colors = settingsColors,
                modifier = Modifier.padding(top = topPadding, bottom = 96.dp)
            )
        } else if (filteredActors.isEmpty()) {
            val emptyTitle = when {
                searchQuery.isNotBlank() -> "No actors found"
                manualOnly -> androidx.compose.ui.res.stringResource(com.example.R.string.directory_empty_manual_actors_title)
                else -> "No JAV actors saved yet"
            }
            val emptySubtitle = when {
                searchQuery.isNotBlank() -> "No saved actors match \"$searchQuery\"."
                manualOnly -> androidx.compose.ui.res.stringResource(com.example.R.string.directory_empty_manual_actors_subtitle)
                else -> "Turn off the JAV filter or save JAV performers to see them listed here."
            }
            DirectoryEmptyStateCard(
                icon = appIcon(
                    when {
                        searchQuery.isNotBlank() -> AppIconRole.SEARCH
                        manualOnly -> AppIconRole.ADD_CIRCLE
                        else -> AppIconRole.SUBTITLE_CAT
                    }
                ),
                title = emptyTitle,
                subtitle = emptySubtitle,
                actionLabel = if (searchQuery.isNotBlank()) "Clear Search" else if (javOnly || manualOnly) {
                    androidx.compose.ui.res.stringResource(com.example.R.string.directory_show_all_actors)
                } else null,
                onActionClick = if (searchQuery.isNotBlank()) {
                    onClearSearch
                } else if (javOnly || manualOnly) {
                    {
                        viewModel.setActorManagementJavOnly(false)
                        viewModel.setActorManagementManualOnly(false)
                    }
                } else {
                    null
                },
                usePrimaryCta = false,
                actionTestTag = if (searchQuery.isNotBlank()) {
                    "actors_management_clear_search_button"
                } else {
                    "actors_management_show_all_button"
                },
                colors = settingsColors,
                modifier = Modifier.padding(top = topPadding, bottom = 96.dp)
            )
        } else {
            val activeSortKey = Triple(sortOption, javOnly, manualOnly)
            val lastScrollBySort = remember { mutableMapOf<Triple<ManagementSortOption, Boolean, Boolean>, Pair<Int, Int>>() }
            LaunchedEffect(activeSortKey, listState) {
                snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
                    .collect { pos -> lastScrollBySort[activeSortKey] = pos }
            }
            AnimatedContent(
                targetState = activeSortKey,
                transitionSpec = {
                    (
                        AppMotion.DefaultFadeIn +
                            scaleIn(
                                initialScale = 0.985f,
                                animationSpec = AppMotion.DefaultFloatSpec
                            )
                        ) togetherWith (
                        AppMotion.DefaultFadeOut +
                            scaleOut(
                                targetScale = 0.992f,
                                animationSpec = AppMotion.DefaultFloatSpec
                            )
                        ) using SizeTransform(clip = false)
                },
                label = "actor_management_sort_transition"
            ) { (renderedSort, renderedJavOnly, renderedManualOnly) ->
                val renderedActors = if (
                    renderedSort == sortOption &&
                    renderedJavOnly == javOnly &&
                    renderedManualOnly == manualOnly
                ) {
                    filteredActors
                } else {
                    remember(actors, renderedSort, renderedJavOnly, renderedManualOnly, searchQuery) {
                        val sorted = when (renderedSort) {
                            ManagementSortOption.NAME_AZ -> actors.sortedBy { resolveDirectoryActorDisplayName(it).lowercase() }
                            ManagementSortOption.NAME_ZA -> actors.sortedByDescending { resolveDirectoryActorDisplayName(it).lowercase() }
                            ManagementSortOption.NEWEST -> actors.sortedByDescending { it.createdAt }
                            ManagementSortOption.OLDEST -> actors.sortedBy { it.createdAt }
                        }
                        val filtered = sorted.filter { actor ->
                            (!renderedJavOnly || actor.isJavStash) &&
                                (!renderedManualOnly || com.example.data.util.DirectoryFilterPolicy.isManuallyAddedActor(actor))
                        }
                        if (searchQuery.isBlank()) filtered
                        else {
                            val q = searchQuery.trim().lowercase()
                            filtered.filter {
                                resolveDirectoryActorDisplayName(it).lowercase().contains(q)
                            }
                        }
                    }
                }
                val renderedListState = if (
                    renderedSort == sortOption &&
                    renderedJavOnly == javOnly &&
                    renderedManualOnly == manualOnly
                ) {
                    listState
                } else {
                    val snapshot = remember(renderedSort, renderedJavOnly, renderedManualOnly) {
                        lastScrollBySort[Triple(renderedSort, renderedJavOnly, renderedManualOnly)]
                            ?: (listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset)
                    }
                    rememberLazyListState(
                        initialFirstVisibleItemIndex = snapshot.first,
                        initialFirstVisibleItemScrollOffset = snapshot.second
                    )
                }
                val sectionTitle = remember(renderedActors.size, searchQuery, renderedJavOnly, renderedManualOnly) {
                    when {
                        searchQuery.isNotBlank() -> "Matching Actors · ${renderedActors.size}"
                        renderedJavOnly && renderedManualOnly -> "Manual JAV Actors · ${renderedActors.size}"
                        renderedManualOnly -> "Manual Actors · ${renderedActors.size}"
                        renderedJavOnly -> "JAV Actors · ${renderedActors.size}"
                        else -> "Saved Actors · ${renderedActors.size}"
                    }
                }
                val totalCount = renderedActors.size

                LazyColumn(
                    state = renderedListState,
                    horizontalAlignment = Alignment.CenterHorizontally,
                    contentPadding = PaddingValues(
                        top = topPadding + 4.dp,
                        bottom = 116.dp
                    ),
                    modifier = Modifier
                        .fillMaxSize()
                        .elasticOverscroll(renderedListState)
                        .testTag("actors_management_list")
                ) {
                    item(
                        key = "actors_section_header",
                        contentType = "section_header"
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 600.dp)
                                .padding(horizontal = SettingsTokens.PageGutter)
                        ) {
                            SettingsSectionHeader(text = sectionTitle)
                        }
                    }

                    itemsIndexed(
                        items = renderedActors,
                        key = { _, actor -> actor.id },
                        contentType = { _, _ -> "actor_management_row" }
                    ) { index, actor ->
                        val isBetaTest = LocalBetaTestPrivacy.current
                        val isSexMexActor = remember(actor.stashDbId, actor.name) {
                            com.example.network.SexMexScraper.isSexMexActorId(actor.stashDbId) ||
                                actor.name.trim().endsWith(
                                    com.example.network.SexMexScraper.SEXMEX_CATALOG_NAME_SUFFIX,
                                    ignoreCase = true
                                )
                        }
                        val displayName = remember(actor.name, isSexMexActor) {
                            resolveDirectoryActorDisplayName(actor)
                        }
                        val rowSubtitle = remember(actor.isJavStash, isSexMexActor) {
                            when {
                                isSexMexActor -> "SexMex"
                                actor.isJavStash -> "JAV Performer"
                                else -> null
                            }
                        }
                        val itemShape = remember(index, totalCount) {
                            directoryGroupedItemShape(index = index, totalCount = totalCount)
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 600.dp)
                                .padding(horizontal = SettingsTokens.PageGutter)
                                .animateItem(
                                    fadeInSpec = AppMotion.DefaultFloatSpec,
                                    placementSpec = AppMotion.DefaultIntOffsetSpec,
                                    fadeOutSpec = AppMotion.DefaultFloatSpec
                                )
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(itemShape)
                                    .background(settingsColors.cardContainer)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = SettingsTokens.RowMinHeightTwoLine)
                                        .clickable {
                                            viewModel.openSavedActorProfile(actor)
                                        }
                                        .padding(
                                            start = SettingsTokens.RowHorizontalPadding,
                                            end = 10.dp,
                                            top = 10.dp,
                                            bottom = 10.dp
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(50.dp)
                                                .clip(CircleShape)
                                                .background(settingsColors.buttonContainer),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            val framing = remember(
                                                actor.id,
                                                actor.imageUrl,
                                                actor.name,
                                                actor.imagePositionX,
                                                actor.imagePositionY,
                                                actor.imageZoom
                                            ) {
                                                com.example.data.util.ActorPhotoFraming.resolveFraming(actor)
                                            }
                                            if (framing.imageUrl.isNotEmpty()) {
                                                val context = LocalContext.current
                                                val actorMediaVersion by com.example.util.ProfileImageOptimizer.actorMediaVersion.collectAsState()
                                                val actorDisplay = remember(
                                                    framing.imageUrl,
                                                    framing.posX,
                                                    framing.posY,
                                                    framing.zoom,
                                                    actorMediaVersion,
                                                    context
                                                ) {
                                                    com.example.util.ProfileImageOptimizer.resolveActorDisplay(
                                                        context = context,
                                                        rawUrl = framing.imageUrl,
                                                        posX = framing.posX,
                                                        posY = framing.posY,
                                                        zoom = framing.zoom,
                                                        sizePx = 200,
                                                        memoryKeySuffix = "200"
                                                    )
                                                }
                                                var isAvatarLoaded by remember(framing.imageUrl) { mutableStateOf(false) }
                                                var isAvatarError by remember(framing.imageUrl) { mutableStateOf(false) }
                                                var wasAvatarCacheHit by remember(framing.imageUrl) { mutableStateOf(false) }
                                                val avatarReveal = rememberSceneCoverRevealState(
                                                    isImageLoaded = isAvatarLoaded,
                                                    isImageError = isAvatarError,
                                                    wasMemoryCacheHit = wasAvatarCacheHit,
                                                    label = "actor_row_avatar_reveal"
                                                )

                                                if (avatarReveal.alpha < 0.99f && !isAvatarError) {
                                                    val shimmerBrush = ShimmerBrush(targetValue = 700f)
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .graphicsLayer { alpha = (1f - avatarReveal.alpha).coerceIn(0f, 1f) }
                                                            .background(settingsColors.buttonContainer)
                                                            .background(shimmerBrush)
                                                    )
                                                }

                                                AsyncImage(
                                                    model = actorDisplay.request,
                                                    contentDescription = displayName,
                                                    contentScale = ContentScale.Crop,
                                                    alignment = BiasAlignment(actorDisplay.biasX, actorDisplay.biasY),
                                                    onSuccess = { state ->
                                                        if (state.result.dataSource == DataSource.MEMORY_CACHE) {
                                                            wasAvatarCacheHit = true
                                                        }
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
                                                            alpha = avatarReveal.alpha
                                                            scaleX = avatarReveal.scale
                                                            scaleY = avatarReveal.scale
                                                            transformOrigin = TransformOrigin.Center
                                                        }
                                                        .privacyImageBlur(isBetaTest)
                                                        .applyActorZoomAndPan(
                                                            actorDisplay.zoom,
                                                            actorDisplay.biasX,
                                                            actorDisplay.biasY
                                                        )
                                                )
                                                if (isBetaTest) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .background(PrivacyScrim)
                                                    )
                                                }
                                            } else {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .background(settingsColors.buttonContainer),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = appIcon(AppIconRole.ACTOR),
                                                        contentDescription = null,
                                                        tint = settingsColors.textSecondary,
                                                        modifier = Modifier.size(24.dp)
                                                    )
                                                }
                                            }

                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .border(1.25.dp, circleBorderColor, CircleShape)
                                            )
                                        }

                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .padding(end = 4.dp),
                                            verticalArrangement = Arrangement.Center
                                        ) {
                                            Text(
                                                text = displayName,
                                                color = settingsColors.textPrimary,
                                                fontSize = 16.sp,
                                                lineHeight = 21.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (rowSubtitle != null) {
                                                Spacer(modifier = Modifier.height(2.dp))
                                                Text(
                                                    text = rowSubtitle,
                                                    color = settingsColors.textSecondary,
                                                    fontSize = 12.5.sp,
                                                    lineHeight = 16.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }

                                    IconButton(
                                        onClick = {
                                            viewModel.toggleSaveActor(
                                                com.example.network.StashPerformer(
                                                    id = actor.stashDbId ?: actor.id,
                                                    name = actor.name,
                                                    imageUrl = actor.imageUrl,
                                                    isJavStash = actor.isJavStash
                                                )
                                            )
                                        },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("actor_card_heart_${actor.id}")
                                    ) {
                                        Icon(
                                            imageVector = appIcon(AppIconRole.HEART, isActive = true),
                                            contentDescription = "Saved in Management",
                                            tint = settingsColors.textPrimary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }

                                if (index < totalCount - 1) {
                                    SettingsDivider(colors = settingsColors)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActorsSortBottomSheet(
    viewModel: MainViewModel,
    sortOption: ManagementSortOption,
    javOnly: Boolean,
    manualOnly: Boolean,
    onDismiss: () -> Unit
) {
    val accent = LocalAccentColor.current
    val sortSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val settingsColors = rememberSettingsColors()
    val actorSortOptions = listOf(
        ManagementSortOption.NAME_AZ to "A - Z",
        ManagementSortOption.NAME_ZA to "Z - A",
        ManagementSortOption.NEWEST to "Newest",
        ManagementSortOption.OLDEST to "Oldest"
    )
    SettingsModalBottomSheet(
        title = "Sort & Filter Performers",
        subtitle = "Organize your saved actors list",
        onDismissRequest = onDismiss,
        sheetState = sortSheetState,
        colors = settingsColors,
        trailingAction = if (sortOption != ManagementSortOption.NAME_AZ || javOnly || manualOnly) {
            {
                val animatedDismiss = LocalBottomSheetDismiss.current ?: onDismiss
                Box(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(CircleShape)
                        .background(settingsColors.buttonContainer)
                        .clickable {
                            viewModel.setActorManagementSort(ManagementSortOption.NAME_AZ)
                            viewModel.setActorManagementJavOnly(false)
                            viewModel.setActorManagementManualOnly(false)
                            animatedDismiss()
                        }
                        .padding(horizontal = 14.dp)
                        .testTag("actors_management_reset_sort_button"),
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
        } else {
            null
        }
    ) {
        val animatedDismiss = LocalBottomSheetDismiss.current ?: onDismiss
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            GroupedCard(colors = settingsColors) {
                actorSortOptions.forEachIndexed { index, (option, label) ->
                    if (index > 0) {
                        SettingsDivider(colors = settingsColors)
                    }
                    val isSelected = sortOption == option
                    SettingsBottomSheetOptionRow(
                        title = label,
                        selected = isSelected,
                        colors = settingsColors,
                        modifier = Modifier.testTag("actors_management_sort_${option.name.lowercase()}"),
                        onClick = {
                            viewModel.setActorManagementSort(option)
                            animatedDismiss()
                        }
                    )
                }
            }

            GroupedCard(colors = settingsColors) {
                SettingsBottomSheetOptionRow(
                    title = "JAV Performers Only",
                    iconRole = AppIconRole.SUBTITLE_CAT,
                    selected = javOnly,
                    colors = settingsColors,
                    modifier = Modifier.testTag("actors_management_sort_jav_actor"),
                    onClick = {
                        viewModel.setActorManagementJavOnly(!javOnly)
                        animatedDismiss()
                    }
                )
                SettingsDivider(colors = settingsColors)
                SettingsBottomSheetOptionRow(
                    title = androidx.compose.ui.res.stringResource(com.example.R.string.directory_filter_manually_added),
                    iconRole = AppIconRole.ADD_CIRCLE,
                    selected = manualOnly,
                    colors = settingsColors,
                    modifier = Modifier.testTag("actors_management_filter_manual_only"),
                    onClick = {
                        viewModel.setActorManagementManualOnly(!manualOnly)
                        animatedDismiss()
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddActorDialog(
    viewModel: MainViewModel,
    actors: List<ActorEntity>,
    onDismiss: () -> Unit
) {
    val settingsColors = rememberSettingsColors()
    val isLight = isAppLightTheme()
    val isBetaTest = LocalBetaTestPrivacy.current
    val circleBorderColor = if (isLight) Color.Black else Color.White

    var name by remember { mutableStateOf("") }
    var imageUrl by remember { mutableStateOf("") }
    var isJavActor by remember { mutableStateOf(false) }

    val trimmedName = name.trim()
    val trimmedImageUrl = imageUrl.trim()
    val isDuplicate = remember(trimmedName, actors) {
        trimmedName.isNotEmpty() && actors.any { it.name.equals(trimmedName, ignoreCase = true) }
    }
    val hasInvalidImageUrl = remember(trimmedImageUrl) {
        trimmedImageUrl.isNotEmpty() &&
            com.example.util.CloudBackupCodec.sanitizeExternalUrl(trimmedImageUrl) == null
    }
    val titleText = stringResource(R.string.add_actor_title)
    val subtitleText = stringResource(R.string.add_actor_subtitle)

    SettingsModalBottomSheet(
        title = titleText,
        subtitle = subtitleText,
        onDismissRequest = onDismiss,
        colors = settingsColors,
        showHeader = false
    ) {
        val animatedDismiss = LocalBottomSheetDismiss.current ?: onDismiss
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SettingsBottomSheetHeader(
                title = titleText,
                subtitle = subtitleText,
                onClose = animatedDismiss,
                colors = settingsColors
            )

            GroupedCard(
                colors = settingsColors,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 18.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(92.dp)
                            .shadow(2.dp, CircleShape)
                            .clip(CircleShape)
                            .background(settingsColors.fieldContainer)
                            .border(2.dp, circleBorderColor, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        if (trimmedImageUrl.isNotEmpty()) {
                            val previewContext = LocalContext.current
                            val previewRequest = remember(trimmedImageUrl, previewContext) {
                                com.example.util.ProfileImageOptimizer.buildActorImageRequest(
                                    context = previewContext,
                                    rawUrl = trimmedImageUrl,
                                    sizePx = 320
                                )
                            }
                            AsyncImage(
                                model = previewRequest,
                                contentDescription = stringResource(R.string.add_actor_preview_cd),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .privacyImageBlur(isBetaTest)
                            )
                            if (isBetaTest) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(PrivacyScrim)
                                )
                            }
                        } else {
                            Icon(
                                imageVector = appIcon(AppIconRole.ACTOR),
                                contentDescription = null,
                                tint = settingsColors.textSecondary,
                                modifier = Modifier.size(38.dp)
                            )
                        }
                    }

                    Text(
                        text = trimmedName.ifEmpty { stringResource(R.string.add_actor_name_placeholder) },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (trimmedName.isNotEmpty()) settingsColors.textPrimary else settingsColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = stringResource(
                            if (trimmedImageUrl.isNotEmpty()) R.string.add_actor_preview_ready
                            else R.string.add_actor_preview_empty
                        ),
                        fontSize = 12.sp,
                        color = settingsColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
            }

            GroupedCard(
                colors = settingsColors,
                contentPadding = PaddingValues(16.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SceneInputField(
                        value = name,
                        onValueChange = { name = it },
                        placeholder = stringResource(R.string.add_actor_name_placeholder),
                        readOnly = false,
                        trailingIcon = { PasteTrailingIcon(onPaste = { name = it }) },
                        backgroundColor = settingsColors.fieldContainer,
                        testTag = "actor_name_input",
                        modifier = Modifier.fillMaxWidth()
                    )

                    SettingsExpandableVisibility(
                        visible = isDuplicate,
                        label = "add_actor_duplicate_error"
                    ) {
                        Text(
                            text = stringResource(R.string.add_actor_duplicate_error),
                            color = settingsColors.danger,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }

                    SceneInputField(
                        value = imageUrl,
                        onValueChange = { imageUrl = it },
                        placeholder = stringResource(R.string.add_actor_image_url_placeholder),
                        readOnly = false,
                        trailingIcon = { PasteTrailingIcon(onPaste = { imageUrl = it }) },
                        backgroundColor = settingsColors.fieldContainer,
                        testTag = "add_actor_image_url_input",
                        modifier = Modifier.fillMaxWidth()
                    )

                    SettingsExpandableVisibility(
                        visible = hasInvalidImageUrl,
                        label = "add_actor_invalid_url_warning"
                    ) {
                        Text(
                            text = stringResource(
                                if (trimmedImageUrl.length > com.example.util.CloudBackupCodec.MAX_URL_LENGTH) {
                                    R.string.adjust_photo_url_too_long_warning
                                } else {
                                    R.string.adjust_photo_local_url_warning
                                }
                            ),
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            color = settingsColors.danger,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                }
            }

            GroupedCard(colors = settingsColors) {
                SettingsRow(
                    title = stringResource(R.string.add_actor_jav_title),
                    subtitle = stringResource(R.string.add_actor_jav_subtitle),
                    iconRole = AppIconRole.ACTOR,
                    minHeight = 52.dp,
                    verticalPadding = 8.dp,
                    trailing = {
                        AppSwitch(
                            checked = isJavActor,
                            onCheckedChange = { isJavActor = it }
                        )
                    },
                    onClick = { isJavActor = !isJavActor },
                    modifier = Modifier.testTag("add_actor_jav_toggle")
                )
            }

            SettingsBottomSheetActionRow(
                secondaryLabel = stringResource(R.string.directory_sheet_cancel),
                onSecondaryClick = animatedDismiss,
                primaryLabel = stringResource(R.string.directory_sheet_save),
                onPrimaryClick = {
                    if (trimmedName.isNotEmpty() && !isDuplicate) {
                        val newActor = ActorEntity(
                            id = UUID.randomUUID().toString(),
                            name = trimmedName,
                            imageUrl = trimmedImageUrl,
                            originalImageUrl = trimmedImageUrl.takeIf { it.isNotEmpty() },
                            imagePositionX = 50f,
                            imagePositionY = 0f,
                            imageZoom = 1.0f,
                            isJavStash = isJavActor
                        )
                        viewModel.saveActor(newActor)
                        animatedDismiss()
                    }
                },
                primaryEnabled = trimmedName.isNotEmpty() && !isDuplicate,
                useAccentPrimary = true,
                secondaryTestTag = "add_actor_cancel_button",
                primaryTestTag = "add_actor_save_button",
                colors = settingsColors
            )
        }
    }
}

internal fun resolveDirectoryActorDisplayName(actor: ActorEntity): String {
    val isSexMex = com.example.network.SexMexScraper.isSexMexActorId(actor.stashDbId) ||
        actor.name.trim().endsWith(
            com.example.network.SexMexScraper.SEXMEX_CATALOG_NAME_SUFFIX,
            ignoreCase = true
        )
    return if (isSexMex) {
        com.example.network.SexMexScraper.stripSexMexCatalogSuffix(actor.name).ifBlank { actor.name }
    } else {
        actor.name
    }
}
