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
import coil.request.ImageRequest
import com.example.R
import com.example.data.local.entity.StudioEntity
import com.example.data.local.entity.normalizeStudioConfigKey
import com.example.ui.MainViewModel
import com.example.ui.components.AppMotion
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
import com.example.ui.components.SettingsSectionHeader
import com.example.ui.components.SettingsTokens
import com.example.ui.components.ShimmerBrush
import com.example.ui.components.isAppLightTheme
import com.example.ui.components.rememberResolvedStudioCircleBackground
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

@Composable
internal fun StudiosManagementPageContent(
    viewModel: MainViewModel,
    studios: List<StudioEntity>,
    filteredStudios: List<StudioEntity>,
    studioLogoConfigs: Map<String, com.example.data.local.entity.StudioLogoConfig>,
    sortOption: ManagementSortOption,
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
        if (studios.isEmpty()) {
            DirectoryEmptyStateCard(
                icon = appIcon(AppIconRole.STUDIO),
                title = "No studios in library",
                subtitle = "Save studios from scenes or add a studio manually to organize your directory.",
                actionLabel = "Add Studio",
                onActionClick = onOpenAddDialog,
                usePrimaryCta = true,
                actionTestTag = "studios_empty_add_button",
                colors = settingsColors,
                modifier = Modifier.padding(top = topPadding, bottom = 96.dp)
            )
        } else if (filteredStudios.isEmpty()) {
            val isManualEmpty = searchQuery.isBlank() && manualOnly
            DirectoryEmptyStateCard(
                icon = appIcon(if (isManualEmpty) AppIconRole.ADD_CIRCLE else AppIconRole.SEARCH),
                title = if (isManualEmpty) {
                    androidx.compose.ui.res.stringResource(com.example.R.string.directory_empty_manual_studios_title)
                } else {
                    "No studios found"
                },
                subtitle = if (isManualEmpty) {
                    androidx.compose.ui.res.stringResource(com.example.R.string.directory_empty_manual_studios_subtitle)
                } else {
                    "No saved studios match \"$searchQuery\"."
                },
                actionLabel = if (isManualEmpty) {
                    androidx.compose.ui.res.stringResource(com.example.R.string.directory_show_all_studios)
                } else {
                    "Clear Search"
                },
                onActionClick = if (isManualEmpty) {
                    { viewModel.setStudioManagementManualOnly(false) }
                } else {
                    onClearSearch
                },
                usePrimaryCta = false,
                actionTestTag = if (isManualEmpty) {
                    "studios_management_show_all_button"
                } else {
                    "studios_management_clear_search_button"
                },
                colors = settingsColors,
                modifier = Modifier.padding(top = topPadding, bottom = 96.dp)
            )
        } else {
            val activeSortKey = sortOption to manualOnly
            val lastScrollBySort = remember { mutableMapOf<Pair<ManagementSortOption, Boolean>, Pair<Int, Int>>() }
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
                label = "studio_management_sort_transition"
            ) { (renderedSort, renderedManualOnly) ->
                val renderedStudios = if (renderedSort == sortOption && renderedManualOnly == manualOnly) {
                    filteredStudios
                } else {
                    remember(studios, renderedSort, renderedManualOnly, searchQuery) {
                        val filtered = if (renderedManualOnly) {
                            studios.filter { com.example.data.util.DirectoryFilterPolicy.isManuallyAddedStudio(it) }
                        } else {
                            studios
                        }
                        val sorted = when (renderedSort) {
                            ManagementSortOption.NAME_AZ -> filtered.sortedBy { it.name.lowercase() }
                            ManagementSortOption.NAME_ZA -> filtered.sortedByDescending { it.name.lowercase() }
                            ManagementSortOption.NEWEST -> filtered.sortedByDescending { it.createdAt }
                            ManagementSortOption.OLDEST -> filtered.sortedBy { it.createdAt }
                        }
                        if (searchQuery.isBlank()) sorted
                        else {
                            val q = searchQuery.trim().lowercase()
                            sorted.filter { it.name.lowercase().contains(q) }
                        }
                    }
                }
                val renderedListState = if (renderedSort == sortOption && renderedManualOnly == manualOnly) {
                    listState
                } else {
                    val snapshot = remember(renderedSort, renderedManualOnly) {
                        lastScrollBySort[renderedSort to renderedManualOnly]
                            ?: (listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset)
                    }
                    rememberLazyListState(
                        initialFirstVisibleItemIndex = snapshot.first,
                        initialFirstVisibleItemScrollOffset = snapshot.second
                    )
                }
                val sectionTitle = remember(renderedStudios.size, searchQuery, renderedManualOnly) {
                    when {
                        searchQuery.isNotBlank() -> "Matching Studios · ${renderedStudios.size}"
                        renderedManualOnly -> "Manual Studios · ${renderedStudios.size}"
                        else -> "Saved Studios · ${renderedStudios.size}"
                    }
                }
                val totalCount = renderedStudios.size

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
                        .testTag("studio_management_list")
                ) {
                    item(
                        key = "studios_section_header",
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
                        items = renderedStudios,
                        key = { _, studio -> studio.id },
                        contentType = { _, _ -> "studio_management_row" }
                    ) { index, studio ->
                        val isBetaTest = LocalBetaTestPrivacy.current
                        val manualBgHex = remember(studio.logoBgColor, studio.name, studioLogoConfigs) {
                            studio.logoBgColor?.trim()?.takeIf { it.isNotEmpty() }
                                ?: studioLogoConfigs[normalizeStudioConfigKey(studio.name)]?.circleBgColorHex?.trim()?.takeIf { it.isNotEmpty() }
                        }
                        val effectiveLogoUrl = remember(studio.logoUrl, studio.imageUrl, studio.name) {
                            studio.logoUrl?.trim()?.takeIf { it.isNotEmpty() }
                                ?: studio.imageUrl?.trim()?.takeIf { it.isNotEmpty() }
                                ?: if (studio.name.trim().equals("SexMex", ignoreCase = true)) {
                                    com.example.network.SexMexScraper.SEXMEX_LOGO_URL
                                } else {
                                    null
                                }
                        }
                        val studioCustomBg = rememberResolvedStudioCircleBackground(
                            logoUrl = effectiveLogoUrl,
                            manualBgColorHex = manualBgHex
                        ).color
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
                                            viewModel.openStudioProfile(studio)
                                        }
                                        .padding(
                                            start = SettingsTokens.RowHorizontalPadding,
                                            end = 10.dp,
                                            top = 10.dp,
                                            bottom = 10.dp
                                        )
                                        .testTag("studio_list_row_${studio.id}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    // Circular Studio Logo
                                    if (!effectiveLogoUrl.isNullOrEmpty()) {
                                        val context = LocalContext.current
                                        val imageRequest = remember(effectiveLogoUrl, context) {
                                            ImageRequest.Builder(context)
                                                .data(effectiveLogoUrl)
                                                .size(200, 200)
                                                .memoryCacheKey("${effectiveLogoUrl}_200")
                                                .crossfade(false)
                                                .build()
                                        }
                                        var isLogoLoaded by remember(effectiveLogoUrl) { mutableStateOf(false) }
                                        var isLogoError by remember(effectiveLogoUrl) { mutableStateOf(false) }
                                        var wasLogoCacheHit by remember(effectiveLogoUrl) { mutableStateOf(false) }
                                        val logoReveal = rememberSceneCoverRevealState(
                                            isImageLoaded = isLogoLoaded,
                                            isImageError = isLogoError,
                                            wasMemoryCacheHit = wasLogoCacheHit,
                                            label = "studio_row_logo_reveal"
                                        )

                                        Box(
                                            modifier = Modifier
                                                .size(50.dp)
                                                .clip(CircleShape)
                                                .background(studioCustomBg)
                                                .border(1.25.dp, circleBorderColor, CircleShape),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (logoReveal.alpha < 0.99f && !isLogoError) {
                                                val shimmerBrush = ShimmerBrush(targetValue = 700f)
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .graphicsLayer { alpha = (1f - logoReveal.alpha).coerceIn(0f, 1f) }
                                                        .background(settingsColors.buttonContainer)
                                                        .background(shimmerBrush)
                                                )
                                            }

                                            AsyncImage(
                                                model = imageRequest,
                                                contentDescription = studio.name,
                                                contentScale = ContentScale.Fit,
                                                onSuccess = { state ->
                                                    if (state.result.dataSource == DataSource.MEMORY_CACHE) {
                                                        wasLogoCacheHit = true
                                                    }
                                                    isLogoLoaded = true
                                                    isLogoError = false
                                                },
                                                onError = {
                                                    isLogoLoaded = true
                                                    isLogoError = true
                                                },
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .padding(6.dp)
                                                    .graphicsLayer {
                                                        alpha = logoReveal.alpha
                                                        scaleX = logoReveal.scale
                                                        scaleY = logoReveal.scale
                                                        transformOrigin = TransformOrigin.Center
                                                    }
                                                    .privacyImageBlur(isBetaTest)
                                            )
                                            if (isBetaTest) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .background(PrivacyScrim)
                                                )
                                            }
                                        }
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(50.dp)
                                                .clip(CircleShape)
                                                .background(settingsColors.buttonContainer)
                                                .border(1.25.dp, circleBorderColor, CircleShape),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = appIcon(AppIconRole.STUDIO),
                                                contentDescription = null,
                                                tint = settingsColors.textSecondary,
                                                modifier = Modifier.size(24.dp)
                                            )
                                        }
                                    }

                                    // Studio Name
                                    Text(
                                        text = studio.name,
                                        color = settingsColors.textPrimary,
                                        fontSize = 16.sp,
                                        lineHeight = 21.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )

                                    // Heart Action Button (theme-adaptive tint)
                                    IconButton(
                                        onClick = {
                                            viewModel.toggleSaveStudio(
                                                studioId = studio.stashDbId ?: studio.id,
                                                studioName = studio.name,
                                                studioLogo = studio.logoUrl ?: studio.imageUrl
                                            )
                                        },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("studio_card_heart_${studio.id}")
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
internal fun StudiosSortBottomSheet(
    viewModel: MainViewModel,
    sortOption: ManagementSortOption,
    manualOnly: Boolean,
    onDismiss: () -> Unit
) {
    val accent = LocalAccentColor.current
    val sortSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val settingsColors = rememberSettingsColors()
    val studioSortOptions = listOf(
        ManagementSortOption.NAME_AZ to "A - Z",
        ManagementSortOption.NAME_ZA to "Z - A",
        ManagementSortOption.NEWEST to "Newest",
        ManagementSortOption.OLDEST to "Oldest"
    )
    SettingsModalBottomSheet(
        title = "Sort Studios",
        subtitle = "Organize your saved studios list",
        onDismissRequest = onDismiss,
        sheetState = sortSheetState,
        colors = settingsColors,
        trailingAction = if (sortOption != ManagementSortOption.NAME_AZ || manualOnly) {
            {
                val animatedDismiss = LocalBottomSheetDismiss.current ?: onDismiss
                Box(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(CircleShape)
                        .background(settingsColors.buttonContainer)
                        .clickable {
                            viewModel.setStudioManagementSort(ManagementSortOption.NAME_AZ)
                            viewModel.setStudioManagementManualOnly(false)
                            animatedDismiss()
                        }
                        .padding(horizontal = 14.dp)
                        .testTag("studios_management_reset_sort_button"),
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
                studioSortOptions.forEachIndexed { index, (option, label) ->
                    if (index > 0) {
                        SettingsDivider(colors = settingsColors)
                    }
                    val isSelected = sortOption == option
                    SettingsBottomSheetOptionRow(
                        title = label,
                        selected = isSelected,
                        colors = settingsColors,
                        modifier = Modifier.testTag("studios_management_sort_${option.name.lowercase()}"),
                        onClick = {
                            viewModel.setStudioManagementSort(option)
                            animatedDismiss()
                        }
                    )
                }
            }

            GroupedCard(colors = settingsColors) {
                SettingsBottomSheetOptionRow(
                    title = androidx.compose.ui.res.stringResource(com.example.R.string.directory_filter_manually_added),
                    iconRole = AppIconRole.ADD_CIRCLE,
                    selected = manualOnly,
                    colors = settingsColors,
                    modifier = Modifier.testTag("studios_management_filter_manual_only"),
                    onClick = {
                        viewModel.setStudioManagementManualOnly(!manualOnly)
                        animatedDismiss()
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddStudioDialog(
    viewModel: MainViewModel,
    studios: List<StudioEntity>,
    onDismiss: () -> Unit
) {
    val settingsColors = rememberSettingsColors()
    val isLight = isAppLightTheme()
    val isBetaTest = LocalBetaTestPrivacy.current
    val circleBorderColor = if (isLight) Color.Black else Color.White

    var name by remember { mutableStateOf("") }
    var logoUrl by remember { mutableStateOf("") }

    val trimmedName = name.trim()
    val trimmedLogoUrl = logoUrl.trim()
    val isDuplicate = remember(trimmedName, studios) {
        trimmedName.isNotEmpty() && studios.any { it.name.equals(trimmedName, ignoreCase = true) }
    }
    val hasInvalidLogoUrl = remember(trimmedLogoUrl) {
        trimmedLogoUrl.isNotEmpty() &&
            com.example.util.CloudBackupCodec.sanitizeExternalUrl(trimmedLogoUrl) == null
    }
    val previewBgColor = rememberResolvedStudioCircleBackground(
        logoUrl = trimmedLogoUrl.ifEmpty { null }
    ).color
    val titleText = stringResource(R.string.add_studio_title)
    val subtitleText = stringResource(R.string.add_studio_subtitle)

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
                            .background(if (trimmedLogoUrl.isNotEmpty()) previewBgColor else settingsColors.fieldContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        if (trimmedLogoUrl.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .padding(14.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                AsyncImage(
                                    model = trimmedLogoUrl,
                                    contentDescription = stringResource(R.string.add_studio_preview_cd),
                                    contentScale = ContentScale.Fit,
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
                            }
                        } else {
                            Icon(
                                imageVector = appIcon(AppIconRole.STUDIO),
                                contentDescription = null,
                                tint = settingsColors.textSecondary,
                                modifier = Modifier.size(38.dp)
                            )
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .border(2.dp, circleBorderColor, CircleShape)
                        )
                    }

                    Text(
                        text = trimmedName.ifEmpty { stringResource(R.string.add_studio_name_placeholder) },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (trimmedName.isNotEmpty()) settingsColors.textPrimary else settingsColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = stringResource(
                            if (trimmedLogoUrl.isNotEmpty()) R.string.add_studio_preview_ready
                            else R.string.add_studio_preview_empty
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
                        placeholder = stringResource(R.string.add_studio_name_placeholder),
                        readOnly = false,
                        trailingIcon = { PasteTrailingIcon(onPaste = { name = it }) },
                        backgroundColor = settingsColors.fieldContainer,
                        testTag = "studio_name_input",
                        modifier = Modifier.fillMaxWidth()
                    )

                    SettingsExpandableVisibility(
                        visible = isDuplicate,
                        label = "add_studio_duplicate_error"
                    ) {
                        Text(
                            text = stringResource(R.string.add_studio_duplicate_error),
                            color = settingsColors.danger,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }

                    SceneInputField(
                        value = logoUrl,
                        onValueChange = { logoUrl = it },
                        placeholder = stringResource(R.string.add_studio_logo_url_placeholder),
                        readOnly = false,
                        trailingIcon = { PasteTrailingIcon(onPaste = { logoUrl = it }) },
                        backgroundColor = settingsColors.fieldContainer,
                        testTag = "studio_logo_url_input",
                        modifier = Modifier.fillMaxWidth()
                    )

                    SettingsExpandableVisibility(
                        visible = hasInvalidLogoUrl,
                        label = "add_studio_invalid_url_warning"
                    ) {
                        Text(
                            text = stringResource(
                                if (trimmedLogoUrl.length > com.example.util.CloudBackupCodec.MAX_URL_LENGTH) {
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

            SettingsBottomSheetActionRow(
                secondaryLabel = stringResource(R.string.directory_sheet_cancel),
                onSecondaryClick = animatedDismiss,
                primaryLabel = stringResource(R.string.directory_sheet_save),
                onPrimaryClick = {
                    if (trimmedName.isNotEmpty() && !isDuplicate) {
                        val newStudio = StudioEntity(
                            id = UUID.randomUUID().toString(),
                            name = trimmedName,
                            logoUrl = trimmedLogoUrl.ifEmpty { null }
                        )
                        viewModel.saveStudio(newStudio)
                        animatedDismiss()
                    }
                },
                primaryEnabled = trimmedName.isNotEmpty() && !isDuplicate,
                useAccentPrimary = true,
                secondaryTestTag = "add_studio_cancel_button",
                primaryTestTag = "add_studio_save_button",
                colors = settingsColors
            )
        }
    }
}
