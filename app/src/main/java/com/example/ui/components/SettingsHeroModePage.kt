package com.example.ui.components

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.entity.SettingsEntity
import com.example.data.local.entity.parseCustomCatalogNames
import com.example.data.util.HeroCatalogOption
import com.example.data.util.HeroModePolicy
import com.example.ui.MainViewModel
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val HERO_SEARCH_FILTER_THRESHOLD = 8

@Immutable
private data class HeroCatalogCacheKey(
    val actorsRef: Any,
    val studiosRef: Any,
    val pornhubRef: Any,
    val xhamsterRef: Any,
    val deletedIds: Set<String>,
    val catalogOrder: List<String>,
    val customCatalogNamesJson: String
)

private data class HeroCatalogSnapshot(
    val options: List<HeroCatalogOption>,
    val validIds: Set<String>,
    val isReady: Boolean
)

private object HeroCatalogCache {
    @Volatile
    var lastKey: HeroCatalogCacheKey? = null

    @Volatile
    var lastSnapshot: HeroCatalogSnapshot? = null
}

@Composable
fun SettingsHeroModePage(
    viewModel: MainViewModel,
    currentSettings: SettingsEntity,
    modifier: Modifier = Modifier,
    contentTopPadding: Dp = 0.dp,
    contentBottomPadding: Dp = 0.dp
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val settingsColors = rememberSettingsColors()
    val accent = LocalAccentColor.current
    val listState = rememberLazyListState()

    val allActors by viewModel.allActors.collectAsStateWithLifecycle()
    val allStudios by viewModel.allStudios.collectAsStateWithLifecycle()
    val customPornhubCatalogues by viewModel.customPornhubCatalogues.collectAsStateWithLifecycle()
    val customXhamsterCatalogues by viewModel.customXhamsterCatalogues.collectAsStateWithLifecycle()
    val deletedCatalogIds by viewModel.deletedCatalogIds.collectAsStateWithLifecycle()

    val cacheKey = remember(
        allActors,
        allStudios,
        customPornhubCatalogues,
        customXhamsterCatalogues,
        deletedCatalogIds,
        currentSettings.catalogOrder,
        currentSettings.customCatalogNamesJson
    ) {
        HeroCatalogCacheKey(
            actorsRef = allActors,
            studiosRef = allStudios,
            pornhubRef = customPornhubCatalogues,
            xhamsterRef = customXhamsterCatalogues,
            deletedIds = deletedCatalogIds,
            catalogOrder = currentSettings.catalogOrder,
            customCatalogNamesJson = currentSettings.customCatalogNamesJson
        )
    }

    // Serve cached snapshot synchronously on Frame 0 when available; refresh off main thread if key changed.
    val initialSnapshot = remember(cacheKey) {
        HeroCatalogCache.lastSnapshot ?: HeroCatalogSnapshot(
            options = emptyList(),
            validIds = emptySet(),
            isReady = false
        )
    }

    val snapshot by produceState(
        initialValue = initialSnapshot,
        key1 = cacheKey
    ) {
        if (HeroCatalogCache.lastKey == cacheKey && HeroCatalogCache.lastSnapshot != null) {
            value = HeroCatalogCache.lastSnapshot!!
            return@produceState
        }
        val built = withContext(Dispatchers.Default) {
            val customCatalogNames = parseCustomCatalogNames(currentSettings.customCatalogNamesJson)
            val options = HeroModePolicy.buildAvailableCatalogOptions(
                allActors = allActors,
                allStudios = allStudios,
                customPornhubCatalogues = customPornhubCatalogues,
                customXhamsterCatalogues = customXhamsterCatalogues,
                deletedCatalogIds = deletedCatalogIds,
                catalogOrder = currentSettings.catalogOrder,
                customCatalogNames = customCatalogNames
            )
            val validIds = options.mapTo(HashSet(options.size)) { it.id }
            HeroCatalogSnapshot(
                options = options,
                validIds = validIds,
                isReady = true
            )
        }
        HeroCatalogCache.lastKey = cacheKey
        HeroCatalogCache.lastSnapshot = built
        value = built
    }

    val availableCatalogs = snapshot.options
    val validAvailableIds = snapshot.validIds
    val selectedIds = remember(currentSettings.heroCatalogIds, validAvailableIds) {
        HeroModePolicy.sanitizeSelectedCatalogIds(currentSettings.heroCatalogIds, validAvailableIds)
    }
    val selectedSet = remember(selectedIds) { selectedIds.toHashSet() }
    val selectedCount = selectedIds.size
    val meetsMinimum = selectedCount >= HeroModePolicy.MIN_CATALOGUES
    val isEnabled = currentSettings.heroModeEnabled && meetsMinimum

    var searchQuery by rememberSaveable { mutableStateOf("") }
    val trimmedQuery = searchQuery.trim()
    val filteredCatalogs = remember(availableCatalogs, trimmedQuery) {
        if (trimmedQuery.isEmpty()) {
            availableCatalogs
        } else {
            availableCatalogs.filter {
                it.displayTitle.contains(trimmedQuery, ignoreCase = true) ||
                    it.subtitle.contains(trimmedQuery, ignoreCase = true) ||
                    it.badge.contains(trimmedQuery, ignoreCase = true)
            }
        }
    }

    val needMinToast = stringResource(R.string.hero_mode_toast_need_min, HeroModePolicy.MIN_CATALOGUES)
    val keepMinToast = stringResource(R.string.hero_mode_toast_keep_min, HeroModePolicy.MIN_CATALOGUES)

    val handleToggleEnabled = remember(meetsMinimum, validAvailableIds, needMinToast, context, haptic, viewModel) {
        { targetEnabled: Boolean ->
            if (targetEnabled && !meetsMinimum) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                Toast.makeText(context, needMinToast, Toast.LENGTH_SHORT).show()
            } else {
                val changed = viewModel.setHeroModeEnabled(targetEnabled, validAvailableIds)
                if (targetEnabled && !changed) {
                    Toast.makeText(context, needMinToast, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val handleToggleCatalog = remember(validAvailableIds, keepMinToast, context, haptic, viewModel) {
        { catalogId: String ->
            val updated = viewModel.toggleHeroCatalogSelection(catalogId, validAvailableIds)
            if (!updated) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                Toast.makeText(context, keepMinToast, Toast.LENGTH_SHORT).show()
            } else {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
    }

    val cardRadius = SettingsTokens.CardRadius
    val topCardShape = remember(cardRadius) {
        RoundedCornerShape(topStart = cardRadius, topEnd = cardRadius)
    }
    val bottomCardShape = remember(cardRadius) {
        RoundedCornerShape(bottomStart = cardRadius, bottomEnd = cardRadius)
    }
    val singleCardShape = remember(cardRadius) { RoundedCornerShape(cardRadius) }
    val middleCardShape = remember { RoundedCornerShape(0.dp) }

    val showSearch = availableCatalogs.size > HERO_SEARCH_FILTER_THRESHOLD
    val showMinWarning = snapshot.isReady && availableCatalogs.size < HeroModePolicy.MIN_CATALOGUES
    val showFilteredEmpty = snapshot.isReady && filteredCatalogs.isEmpty() && trimmedQuery.isNotEmpty()
    val showSkeleton = !snapshot.isReady && availableCatalogs.isEmpty()

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                start = SettingsTokens.PageGutter,
                end = SettingsTokens.PageGutter,
                top = contentTopPadding,
                bottom = contentBottomPadding
            ),
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp)
                .testTag("hero_mode_lazy_list")
        ) {
            // 1. Master Hero Mode Toggle
            item(key = "hero_master_toggle", contentType = "hero_master_toggle") {
                GroupedCard(colors = settingsColors) {
                    SettingsRow(
                        title = stringResource(R.string.hero_mode_title),
                        iconRole = AppIconRole.HERO_MODE,
                        trailing = {
                            AppSwitch(
                                checked = isEnabled,
                                onCheckedChange = handleToggleEnabled,
                                modifier = Modifier.testTag("hero_mode_enable_switch")
                            )
                        },
                        onClick = { handleToggleEnabled(!isEnabled) },
                        modifier = Modifier.testTag("hero_mode_enable_row")
                    )
                }
                Spacer(modifier = Modifier.height(SettingsTokens.GroupSpacing))
            }

            // 2. Section header + count badge
            item(key = "hero_catalogs_header", contentType = "hero_catalogs_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SettingsSectionHeader(
                        text = stringResource(R.string.hero_mode_section_catalogues),
                        modifier = Modifier
                            .weight(1f)
                            .padding(bottom = 0.dp)
                    )
                    val badgeBg by animateColorAsState(
                        targetValue = if (meetsMinimum) {
                            accent.copy(alpha = if (settingsColors.isLight) 0.14f else 0.22f)
                        } else {
                            settingsColors.buttonContainer
                        },
                        animationSpec = AppMotion.DefaultColorSpec,
                        label = "hero_count_badge_bg"
                    )
                    val badgeTextColor by animateColorAsState(
                        targetValue = if (meetsMinimum) {
                            if (settingsColors.isLight) accent else Color.White
                        } else {
                            settingsColors.textSecondary
                        },
                        animationSpec = AppMotion.DefaultColorSpec,
                        label = "hero_count_badge_text"
                    )
                    val countLabel = if (meetsMinimum) {
                        stringResource(R.string.hero_mode_count_selected, selectedCount)
                    } else {
                        stringResource(
                            R.string.hero_mode_count_min_progress,
                            selectedCount,
                            HeroModePolicy.MIN_CATALOGUES
                        )
                    }
                    Box(
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .clip(CircleShape)
                            .background(badgeBg)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .testTag("hero_mode_selected_count_badge")
                    ) {
                        Text(
                            text = countLabel,
                            color = badgeTextColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
            }

            // 3. Search filter bar
            if (showSearch) {
                item(key = "hero_search_bar", contentType = "hero_search_bar") {
                    SettingsCapsuleTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = stringResource(R.string.hero_mode_search_placeholder),
                        colors = settingsColors,
                        leadingIcon = {
                            Icon(
                                imageVector = appIcon(AppIconRole.SEARCH),
                                contentDescription = null,
                                tint = settingsColors.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = {
                            AnimatedVisibility(
                                visible = searchQuery.isNotEmpty(),
                                enter = AppMotion.defaultScaleFadeIn(0.8f),
                                exit = AppMotion.defaultScaleFadeOut(0.8f),
                                label = "hero_mode_search_clear_visibility"
                            ) {
                                Box(
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) { searchQuery = "" }
                                        .testTag("hero_mode_search_clear_button"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = appIcon(AppIconRole.CANCEL_CLOSE),
                                        contentDescription = stringResource(R.string.hero_mode_clear_search),
                                        tint = settingsColors.textSecondary,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                            .testTag("hero_mode_search_input")
                    )
                }
            }

            // 4. Minimum catalogue warning
            if (showMinWarning) {
                item(key = "hero_min_warning", contentType = "hero_min_warning") {
                    GroupedCard(
                        colors = settingsColors,
                        modifier = Modifier.padding(bottom = 12.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    horizontal = SettingsTokens.RowHorizontalPadding,
                                    vertical = SettingsTokens.RowVerticalPadding
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = appIcon(AppIconRole.WARNING),
                                contentDescription = null,
                                tint = settingsColors.textSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = stringResource(
                                    R.string.hero_mode_not_enough_catalogues,
                                    HeroModePolicy.MIN_CATALOGUES
                                ),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 13.5.sp,
                                    lineHeight = 18.sp
                                ),
                                color = settingsColors.textSecondary
                            )
                        }
                    }
                }
            }

            // 5. Cold-open shimmer placeholder while building off main thread
            if (showSkeleton) {
                item(key = "hero_loading_skeleton", contentType = "hero_loading_skeleton") {
                    val shimmerBrush = ShimmerBrush()
                    GroupedCard(colors = settingsColors) {
                        repeat(4) { idx ->
                            if (idx > 0) SettingsDivider(colors = settingsColors)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        horizontal = SettingsTokens.RowHorizontalPadding,
                                        vertical = 16.dp
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .size(width = 140.dp, height = 14.dp)
                                            .clip(CircleShape)
                                            .background(shimmerBrush)
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(width = 96.dp, height = 11.dp)
                                            .clip(CircleShape)
                                            .background(shimmerBrush)
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(shimmerBrush)
                                )
                            }
                        }
                    }
                }
            } else if (showFilteredEmpty) {
                item(key = "hero_filtered_empty", contentType = "hero_filtered_empty") {
                    GroupedCard(colors = settingsColors) {
                        Text(
                            text = stringResource(R.string.hero_mode_empty_filtered, trimmedQuery),
                            color = settingsColors.textSecondary,
                            fontSize = 14.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    horizontal = SettingsTokens.RowHorizontalPadding,
                                    vertical = 20.dp
                                )
                        )
                    }
                }
            } else {
                item(key = "hero_catalogs_card", contentType = "hero_catalogs_card") {
                    val catalogListState = rememberLazyListState()
                    val lastIdx = filteredCatalogs.lastIndex
                    GroupedCard(
                        colors = settingsColors,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("hero_catalogs_card")
                    ) {
                        LazyColumn(
                            state = catalogListState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 340.dp)
                                .testTag("hero_catalogs_inner_list")
                        ) {
                            itemsIndexed(
                                items = filteredCatalogs,
                                key = { _, option -> option.id },
                                contentType = { _, _ -> "hero_catalog_row" }
                            ) { index, option ->
                                val isSelected = option.id in selectedSet
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    SettingsRow(
                                        title = option.displayTitle,
                                        trailing = {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .clip(CircleShape)
                                                        .background(settingsColors.buttonContainer)
                                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                                ) {
                                                    Text(
                                                        text = option.badge,
                                                        color = settingsColors.textSecondary,
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        maxLines = 1
                                                    )
                                                }
                                                SettingsRadioIndicator(
                                                    selected = isSelected,
                                                    colors = settingsColors
                                                )
                                            }
                                        },
                                        onClick = { handleToggleCatalog(option.id) },
                                        modifier = Modifier.testTag("hero_catalog_row_${option.id}")
                                    )
                                    if (index < lastIdx) {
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
}
