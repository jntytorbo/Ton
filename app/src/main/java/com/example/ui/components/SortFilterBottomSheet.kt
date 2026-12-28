package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.network.StashSceneSortMode
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon

internal fun StashSceneSortMode.sheetIconRole(): AppIconRole = when (this) {
    StashSceneSortMode.RELEASE_DATE -> AppIconRole.CALENDAR
    StashSceneSortMode.RELEASE_DATE_ASC -> AppIconRole.HISTORY
    StashSceneSortMode.TITLE -> AppIconRole.SORT_ASC
    StashSceneSortMode.TRENDING -> AppIconRole.FIRE
    StashSceneSortMode.POPULARITY -> AppIconRole.STAR
    StashSceneSortMode.CREATED_AT -> AppIconRole.ADD_CIRCLE
    StashSceneSortMode.UPDATED_AT -> AppIconRole.REFRESH
    StashSceneSortMode.DURATION -> AppIconRole.VIDEO_LIBRARY
}

/**
 * Unified Sort & Filter bottom sheet styled identically to the rest of the app's
 * [SettingsModalBottomSheet] sheets (consistent headers, GroupedCard surfaces,
 * icon-paired option rows, animated dismiss, and 48dp accessible touch targets).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StashSortFilterBottomSheet(
    currentSort: StashSceneSortMode,
    hasActiveCustomization: Boolean,
    showJavStashFilters: Boolean,
    showUpcomingFilter: Boolean,
    hideJavCompilations: Boolean,
    hideJavVr: Boolean,
    hideUpcoming: Boolean,
    onSelectSort: (StashSceneSortMode) -> Unit,
    onToggleHideCompilations: (Boolean) -> Unit,
    onToggleHideVr: (Boolean) -> Unit,
    onToggleHideUpcoming: (Boolean) -> Unit,
    onReset: () -> Unit,
    onDismissRequest: () -> Unit,
    sortOptionTestTagPrefix: String,
    resetTestTag: String,
    hideCompilationsSwitchTag: String,
    hideVrSwitchTag: String,
    hideUpcomingSwitchTag: String,
    modifier: Modifier = Modifier
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val settingsColors = rememberSettingsColors()
    val accent = LocalAccentColor.current

    SettingsModalBottomSheet(
        title = stringResource(R.string.sort_filter_sheet_title),
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        colors = settingsColors,
        trailingAction = if (hasActiveCustomization) {
            {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onReset)
                        .testTag(resetTestTag),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .height(36.dp)
                            .clip(CircleShape)
                            .background(settingsColors.sheetButtonContainer)
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.sort_filter_reset),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accent
                        )
                    }
                }
            }
        } else {
            null
        },
        modifier = modifier
    ) {
        val animatedDismiss = LocalBottomSheetDismiss.current ?: onDismissRequest
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column {
                SettingsSectionHeader(text = stringResource(R.string.sort_filter_section_sort))
                GroupedCard(colors = settingsColors) {
                    StashSceneSortMode.entries.forEachIndexed { index, mode ->
                        if (index > 0) {
                            SettingsDivider(colors = settingsColors)
                        }
                        SettingsBottomSheetOptionRow(
                            title = mode.displayName,
                            iconRole = mode.sheetIconRole(),
                            selected = currentSort == mode,
                            colors = settingsColors,
                            modifier = Modifier.testTag("${sortOptionTestTagPrefix}_${mode.name.lowercase()}"),
                            onClick = {
                                onSelectSort(mode)
                                animatedDismiss()
                            }
                        )
                    }
                }
            }

            if (showJavStashFilters || showUpcomingFilter) {
                Column {
                    SettingsSectionHeader(
                        text = stringResource(
                            if (showJavStashFilters) R.string.sort_filter_section_javstash_filters
                            else R.string.sort_filter_section_filters
                        )
                    )
                    GroupedCard(colors = settingsColors) {
                        var hasPrevRow = false
                        if (showJavStashFilters) {
                            SortFilterSheetSwitchRow(
                                title = stringResource(R.string.sort_filter_hide_compilations),
                                iconRole = AppIconRole.SETTINGS_FILTER,
                                checked = hideJavCompilations,
                                onCheckedChange = onToggleHideCompilations,
                                switchTestTag = hideCompilationsSwitchTag,
                                colors = settingsColors
                            )
                            SettingsDivider(colors = settingsColors)
                            SortFilterSheetSwitchRow(
                                title = stringResource(R.string.sort_filter_hide_vr),
                                iconRole = AppIconRole.VR,
                                checked = hideJavVr,
                                onCheckedChange = onToggleHideVr,
                                switchTestTag = hideVrSwitchTag,
                                colors = settingsColors
                            )
                            hasPrevRow = true
                        }
                        if (showUpcomingFilter) {
                            if (hasPrevRow) {
                                SettingsDivider(colors = settingsColors)
                            }
                            SortFilterSheetSwitchRow(
                                title = stringResource(R.string.sort_filter_hide_upcoming),
                                iconRole = AppIconRole.CALENDAR,
                                checked = hideUpcoming,
                                onCheckedChange = onToggleHideUpcoming,
                                switchTestTag = hideUpcomingSwitchTag,
                                colors = settingsColors
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SortFilterSheetSwitchRow(
    title: String,
    iconRole: AppIconRole,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchTestTag: String,
    colors: SettingsColors,
    modifier: Modifier = Modifier
) {
    val accent = LocalAccentColor.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .clickable(role = Role.Switch) { onCheckedChange(!checked) }
            .padding(horizontal = SettingsTokens.RowHorizontalPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier.size(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = appIcon(iconRole, isActive = checked),
                contentDescription = null,
                tint = if (checked) accent else colors.textPrimary,
                modifier = Modifier.size(20.dp)
            )
        }
        Text(
            text = title,
            fontSize = 15.5.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        AppSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(switchTestTag)
        )
    }
}
