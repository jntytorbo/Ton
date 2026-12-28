package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.util.CompilationFilterPolicy
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsFilterSection(
    modifier: Modifier = Modifier,
    enableStudioFilter: Boolean,
    onEnableStudioFilterChange: (Boolean) -> Unit,
    blockMalePerformers: Boolean = true,
    onBlockMalePerformersChange: (Boolean) -> Unit = {},
    hideStashCompilations: Boolean = false,
    onHideStashCompilationsChange: (Boolean) -> Unit = {},
    compilationExcludedKeywords: List<String> = CompilationFilterPolicy.DEFAULT_KEYWORDS,
    onAddCompilationKeyword: (String) -> CompilationFilterPolicy.AddKeywordResult = {
        CompilationFilterPolicy.addKeyword(compilationExcludedKeywords, it)
    },
    onRemoveCompilationKeyword: (String) -> Unit = {},
    onResetCompilationKeywords: () -> Unit = {},
    showUpcomingReleasesToggle: Boolean = false,
    hideUpcomingJavScenes: Boolean = false,
    onHideUpcomingJavScenesChange: (Boolean) -> Unit = {},
    blockedStudioNames: List<String>,
    onBlockStudio: (String) -> Unit = {},
    onUnblockStudio: (String) -> Unit,
    onClearAll: () -> Unit
) {
    val settingsColors = rememberSettingsColors()
    var showClearConfirmDialog by remember { mutableStateOf(false) }

    if (showClearConfirmDialog) {
        SettingsConfirmBottomSheet(
            title = "Clear All Blocked Studios?",
            subtitle = "${blockedStudioNames.size} studio${if (blockedStudioNames.size == 1) "" else "s"} will be unblocked",
            message = "All blocked studios will be removed from the filter and will be allowed to appear in StashDB results again.",
            confirmLabel = "Clear All",
            cancelLabel = "Cancel",
            isDanger = true,
            dismissOnConfirm = true,
            iconRole = AppIconRole.DELETE,
            onConfirm = onClearAll,
            onDismissRequest = { showClearConfirmDialog = false },
            colors = settingsColors
        )
    }

    @Suppress("UNUSED_PARAMETER") val unusedReset = onResetCompilationKeywords

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        // 1. General Content & Release Filters
        Column {
            SettingsSectionHeader(text = "General")
            GroupedCard {
                if (showUpcomingReleasesToggle) {
                    SettingsRow(
                        title = "Hide Upcoming Releases",
                        trailing = {
                            AppSwitch(
                                checked = hideUpcomingJavScenes,
                                onCheckedChange = onHideUpcomingJavScenesChange,
                                modifier = Modifier.testTag("hide_upcoming_scenes_switch")
                            )
                        },
                        onClick = { onHideUpcomingJavScenesChange(!hideUpcomingJavScenes) },
                        modifier = Modifier.testTag("hide_upcoming_scenes_row")
                    )
                    SettingsDivider()
                }
                SettingsRow(
                    title = "Block Male Performers",
                    trailing = {
                        AppSwitch(
                            checked = blockMalePerformers,
                            onCheckedChange = onBlockMalePerformersChange,
                            modifier = Modifier.testTag("block_male_performers_switch")
                        )
                    },
                    onClick = { onBlockMalePerformersChange(!blockMalePerformers) }
                )
            }
        }

        // 2. StashDB Scenes Keyword Filter
        val sanitizedKeywords = remember(compilationExcludedKeywords) {
            CompilationFilterPolicy.sanitizeKeywords(compilationExcludedKeywords)
        }
        var draftKeyword by rememberSaveable { mutableStateOf("") }
        var inlineKeywordError by rememberSaveable { mutableStateOf<String?>(null) }
        var cachedKeywordError by remember { mutableStateOf("") }
        if (inlineKeywordError != null) {
            cachedKeywordError = inlineKeywordError.orEmpty()
        }

        val errorShort = stringResource(
            R.string.settings_filter_excluded_keywords_error_short,
            CompilationFilterPolicy.MIN_KEYWORD_LENGTH
        )
        val errorLong = stringResource(
            R.string.settings_filter_excluded_keywords_error_long,
            CompilationFilterPolicy.MAX_KEYWORD_LENGTH
        )
        val errorDuplicate = stringResource(R.string.settings_filter_excluded_keywords_error_duplicate)
        val errorLimit = stringResource(
            R.string.settings_filter_excluded_keywords_error_limit,
            CompilationFilterPolicy.MAX_KEYWORDS
        )

        val submitKeyword: () -> Unit = {
            when (onAddCompilationKeyword(draftKeyword)) {
                is CompilationFilterPolicy.AddKeywordResult.Added -> {
                    draftKeyword = ""
                    inlineKeywordError = null
                }
                CompilationFilterPolicy.AddKeywordResult.Empty -> {
                    inlineKeywordError = null
                }
                CompilationFilterPolicy.AddKeywordResult.TooShort -> {
                    inlineKeywordError = errorShort
                }
                CompilationFilterPolicy.AddKeywordResult.TooLong -> {
                    inlineKeywordError = errorLong
                }
                CompilationFilterPolicy.AddKeywordResult.Duplicate -> {
                    inlineKeywordError = errorDuplicate
                }
                CompilationFilterPolicy.AddKeywordResult.LimitReached -> {
                    inlineKeywordError = errorLimit
                }
            }
        }

        val accent = LocalAccentColor.current
        val keywordsScrollState = rememberScrollState()

        Column {
            SettingsSectionHeader(
                text = stringResource(R.string.settings_filter_scenes_section)
            )
            GroupedCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = SettingsTokens.RowMinHeightSingle)
                        .clickable { onHideStashCompilationsChange(!hideStashCompilations) }
                        .padding(
                            horizontal = SettingsTokens.RowHorizontalPadding,
                            vertical = 12.dp
                        )
                        .testTag("hide_compilation_row"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(SettingsTokens.IconTextGap)
                    ) {
                        Icon(
                            imageVector = appIcon(AppIconRole.SETTINGS_FILTER),
                            contentDescription = null,
                            tint = if (hideStashCompilations) accent else settingsColors.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = stringResource(R.string.settings_filter_hide_compilation_title),
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 16.sp,
                                lineHeight = 21.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = settingsColors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (sanitizedKeywords.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(
                                        if (hideStashCompilations) {
                                            accent.copy(alpha = if (settingsColors.isLight) 0.14f else 0.22f)
                                        } else {
                                            settingsColors.buttonContainer
                                        }
                                    )
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "${sanitizedKeywords.size}",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = if (hideStashCompilations) accent else settingsColors.textSecondary
                                )
                            }
                        }
                    }

                    AppSwitch(
                        checked = hideStashCompilations,
                        onCheckedChange = onHideStashCompilationsChange,
                        modifier = Modifier.testTag("hide_compilation_switch")
                    )
                }

                SettingsExpandableVisibility(
                    visible = hideStashCompilations,
                    label = "keyword_filter_body_expand"
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SettingsDivider()

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    horizontal = SettingsTokens.RowHorizontalPadding,
                                    vertical = 12.dp
                                ),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SettingsCapsuleTextField(
                                    value = draftKeyword,
                                    onValueChange = { updated ->
                                        if (updated.length <= 120) {
                                            draftKeyword = updated
                                            if (inlineKeywordError != null) {
                                                inlineKeywordError = null
                                            }
                                        }
                                    },
                                    placeholder = stringResource(R.string.settings_filter_excluded_keywords_placeholder),
                                    colors = settingsColors,
                                    height = 48.dp,
                                    isError = inlineKeywordError != null,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                    keyboardActions = KeyboardActions(onDone = { submitKeyword() }),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("compilation_keyword_input")
                                )

                                val canSubmit = draftKeyword.trim().isNotEmpty()
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (canSubmit) accent
                                            else settingsColors.buttonContainer
                                        )
                                        .clickable(
                                            enabled = canSubmit,
                                            role = Role.Button,
                                            onClickLabel = stringResource(
                                                R.string.settings_filter_excluded_keywords_add_cd
                                            ),
                                            onClick = submitKeyword
                                        )
                                        .testTag("add_compilation_keyword_button"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = appIcon(AppIconRole.ADD),
                                        contentDescription = stringResource(
                                            R.string.settings_filter_excluded_keywords_add_cd
                                        ),
                                        tint = if (canSubmit) {
                                            androidx.compose.ui.graphics.Color.White
                                        } else {
                                            settingsColors.textSecondary
                                        },
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            SettingsExpandableVisibility(
                                visible = inlineKeywordError != null,
                                label = "compilation_keyword_error_expand"
                            ) {
                                Text(
                                    text = cachedKeywordError,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    color = settingsColors.danger,
                                    modifier = Modifier
                                        .padding(start = 6.dp, end = 6.dp)
                                        .testTag("compilation_keyword_error")
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(116.dp)
                            ) {
                                if (sanitizedKeywords.isEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .testTag("compilation_keywords_empty_state"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = stringResource(R.string.settings_filter_excluded_keywords_empty),
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontSize = 13.sp,
                                                lineHeight = 18.sp
                                            ),
                                            color = settingsColors.textSecondary,
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                } else {
                                    FlowRow(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .verticalScroll(keywordsScrollState),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(0.dp)
                                    ) {
                                        sanitizedKeywords.forEach { keyword ->
                                            val removeLabel = stringResource(
                                                R.string.settings_filter_excluded_keywords_remove_cd,
                                                keyword
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .clip(CircleShape)
                                                    .clickable(
                                                        role = Role.Button,
                                                        onClickLabel = removeLabel
                                                    ) {
                                                        inlineKeywordError = null
                                                        onRemoveCompilationKeyword(keyword)
                                                    }
                                                    .testTag("remove_compilation_keyword_$keyword"),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .clip(CircleShape)
                                                        .background(settingsColors.buttonContainer)
                                                        .padding(start = 13.dp, end = 10.dp, top = 7.dp, bottom = 7.dp)
                                                        .testTag("compilation_keyword_chip_$keyword"),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Text(
                                                        text = keyword,
                                                        style = MaterialTheme.typography.bodyMedium.copy(
                                                            fontSize = 12.5.sp,
                                                            lineHeight = 16.sp,
                                                            fontWeight = FontWeight.Medium
                                                        ),
                                                        color = settingsColors.textPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.widthIn(max = 200.dp)
                                                    )
                                                    Icon(
                                                        imageVector = appIcon(AppIconRole.CLOSE),
                                                        contentDescription = removeLabel,
                                                        tint = settingsColors.textSecondary,
                                                        modifier = Modifier.size(12.dp)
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
            }
        }

        // 3. Studios Filter
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SettingsSectionHeader(
                    text = "Blocked Studios (${blockedStudioNames.size})",
                    modifier = Modifier.padding(bottom = 0.dp)
                )
                AnimatedVisibility(
                    visible = blockedStudioNames.isNotEmpty(),
                    enter = AppMotion.DefaultFadeIn + expandHorizontally(
                        animationSpec = AppMotion.DefaultIntSizeSpec,
                        expandFrom = Alignment.End
                    ),
                    exit = AppMotion.DefaultFadeOut + shrinkHorizontally(
                        animationSpec = AppMotion.DefaultIntSizeSpec,
                        shrinkTowards = Alignment.End
                    ),
                    label = "clear_blocked_studios_visibility"
                ) {
                    TextButton(
                        onClick = { showClearConfirmDialog = true },
                        modifier = Modifier.minimumInteractiveComponentSize(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                    ) {
                        Text(
                            text = "Clear All",
                            color = settingsColors.danger,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            val displayedBlockedStudios = remember(blockedStudioNames) {
                blockedStudioNames.distinct()
            }
            val blockedStudiosListState = rememberLazyListState()

            GroupedCard(
                modifier = Modifier
                    .height(300.dp)
                    .testTag("blocked_studios_card")
            ) {
                SettingsRow(
                    title = "Enable Studio Filter",
                    iconRole = AppIconRole.SETTINGS_FILTER,
                    trailing = {
                        AppSwitch(
                            checked = enableStudioFilter,
                            onCheckedChange = onEnableStudioFilterChange,
                            modifier = Modifier.testTag("enable_studio_filter_switch")
                        )
                    },
                    onClick = { onEnableStudioFilterChange(!enableStudioFilter) }
                )

                SettingsDivider()

                if (displayedBlockedStudios.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 20.dp)
                            .testTag("blocked_studios_empty_state"),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = appIcon(AppIconRole.SETTINGS_FILTER),
                                contentDescription = null,
                                tint = settingsColors.textSecondary,
                                modifier = Modifier.size(24.dp)
                            )
                            Text(
                                text = "No Blocked Studios",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = settingsColors.textPrimary
                            )
                            Text(
                                text = "Studios you block from StashDB will appear here.",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                color = settingsColors.textSecondary,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        state = blockedStudiosListState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .testTag("blocked_studios_list")
                    ) {
                        itemsIndexed(
                            items = displayedBlockedStudios,
                            key = { _, studioName -> studioName }
                        ) { index, studioName ->
                            if (index > 0) {
                                SettingsDivider()
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = SettingsTokens.RowMinHeightSingle)
                                    .padding(
                                        horizontal = SettingsTokens.RowHorizontalPadding,
                                        vertical = 6.dp
                                    ),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(SettingsTokens.IconTextGap),
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 12.dp)
                                ) {
                                    Icon(
                                        imageVector = appIcon(AppIconRole.STUDIO),
                                        contentDescription = null,
                                        tint = settingsColors.textPrimary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = studioName,
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 15.5.sp
                                        ),
                                        color = settingsColors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) { onUnblockStudio(studioName) }
                                        .testTag("unblock_studio_button_$studioName"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(settingsColors.buttonContainer)
                                            .padding(horizontal = 14.dp, vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "Unblock",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = settingsColors.textPrimary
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
}
