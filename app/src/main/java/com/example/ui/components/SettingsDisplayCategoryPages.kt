package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.entity.SettingsEntity
import com.example.ui.SettingsSection
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.AppIconStyle
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SettingsDisplayHub(
    @Suppress("UNUSED_PARAMETER") currentSettings: SettingsEntity,
    onNavigateTo: (SettingsSection) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        GroupedCard {
            SettingsRow(
                title = "Appearance",
                iconRole = AppIconRole.SETTINGS_DISPLAY,
                trailing = { SettingsNavigationChevron() },
                onClick = { onNavigateTo(SettingsSection.DISPLAY_THEME_COLORS) },
                modifier = Modifier.testTag("settings_display_theme_row")
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsDisplayThemeColorsPage(
    themeName: String,
    onThemeChange: (String) -> Unit,
    accentHex: String,
    onAccentChange: (String) -> Unit,
    iconStyle: String,
    onIconStyleChange: (String) -> Unit,
    showHeaderIconCircles: Boolean = true,
    onShowHeaderIconCirclesChange: (Boolean) -> Unit = {},
    animationDurationMs: Int = AppMotion.DefaultNormalDurationMs,
    onAnimationDurationMsChange: (Int) -> Unit = {},
    heroModeEnabled: Boolean = false,
    heroCatalogCount: Int = 0,
    onOpenHeroMode: (() -> Unit)? = null,
    onOpenSceneDetails: (() -> Unit)? = null,
    onPreferenceChanged: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()
    val accent = LocalAccentColor.current
    var showIconStyleDialog by remember { mutableStateOf(false) }
    val parsedIconStyleEnum = AppIconStyle.fromName(iconStyle)
    val activeIconStyleEnum = if (parsedIconStyleEnum == AppIconStyle.SOLID) {
        AppIconStyle.OUTLINE
    } else {
        parsedIconStyleEnum
    }

    val context = LocalContext.current
    remember(context) {
        com.example.ui.theme.ThemeTintPreferences.hydrate(context)
        CardBadgeAccentPreferences.hydrate(context)
        true
    }
    val tintStrength by com.example.ui.theme.ThemeTintPreferences.tintStrength.collectAsState()
    val accentCardBadges by CardBadgeAccentPreferences.useAccent.collectAsStateWithLifecycle()

    val clampedAnimationMs = animationDurationMs.coerceIn(AppMotion.MinDurationMs, AppMotion.MaxDurationMs)
    var draftAnimationMs by remember(clampedAnimationMs) { mutableStateOf(clampedAnimationMs) }
    val isDefaultAnimationMs = draftAnimationMs == AppMotion.DefaultNormalDurationMs

    Column(
        modifier = modifier
    ) {
        NativeThemeSelector(
            selectedTheme = themeName,
            onSelectTheme = onThemeChange
        )

        Spacer(modifier = Modifier.height(SettingsTokens.GroupSpacing))

        ColorPalettePicker(
            selectedId = accentHex,
            onSelectPalette = onAccentChange
        )

        Spacer(modifier = Modifier.height(SettingsTokens.GroupSpacing))

        SurfaceTintStrengthSelector(
            selectedStrength = tintStrength,
            settingsColors = settingsColors,
            onSelectStrength = { strength ->
                if (tintStrength != strength) {
                    com.example.ui.theme.ThemeTintPreferences.setTintStrength(context, strength)
                    onPreferenceChanged()
                }
            }
        )

        Spacer(modifier = Modifier.height(SettingsTokens.GroupSpacing))

        Column {
            SettingsSectionHeader(text = "Iconography")
            GroupedCard {
                SettingsRow(
                    title = stringResource(id = R.string.settings_icon_style_title),
                    trailing = {
                        SettingsValueChevron(
                            value = activeIconStyleEnum.label,
                            colors = settingsColors
                        )
                    },
                    onClick = { showIconStyleDialog = true },
                    modifier = Modifier.testTag("settings_icon_style_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = stringResource(id = R.string.settings_header_circles_title),
                    trailing = {
                        AppSwitch(
                            checked = showHeaderIconCircles,
                            onCheckedChange = onShowHeaderIconCirclesChange,
                            modifier = Modifier.testTag("header_icon_circles_switch")
                        )
                    },
                    onClick = { onShowHeaderIconCirclesChange(!showHeaderIconCircles) },
                    modifier = Modifier.testTag("settings_header_icon_circles_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = stringResource(id = R.string.settings_accent_card_badges_title),
                    trailing = {
                        AppSwitch(
                            checked = accentCardBadges,
                            onCheckedChange = { next ->
                                CardBadgeAccentPreferences.setUseAccent(context, next)
                                onPreferenceChanged()
                            },
                            modifier = Modifier.testTag("accent_card_badges_switch")
                        )
                    },
                    onClick = {
                        CardBadgeAccentPreferences.setUseAccent(context, !accentCardBadges)
                        onPreferenceChanged()
                    },
                    modifier = Modifier.testTag("settings_accent_card_badges_row")
                )
            }
        }

        if (onOpenHeroMode != null || onOpenSceneDetails != null) {
            Spacer(modifier = Modifier.height(SettingsTokens.GroupSpacing))
            Column {
                SettingsSectionHeader(text = "Layout & Screens")
                GroupedCard {
                    if (onOpenHeroMode != null) {
                        val isHeroOn = heroModeEnabled && heroCatalogCount >= com.example.data.util.HeroModePolicy.MIN_CATALOGUES
                        SettingsRow(
                            title = stringResource(id = R.string.hero_mode_title),
                            iconRole = AppIconRole.HERO_MODE,
                            trailing = {
                                SettingsValueChevron(
                                    value = stringResource(
                                        id = if (isHeroOn) R.string.hero_mode_status_on else R.string.hero_mode_status_off
                                    ),
                                    colors = settingsColors
                                )
                            },
                            onClick = onOpenHeroMode,
                            modifier = Modifier.testTag("settings_display_home_hero_mode_row")
                        )
                    }
                    if (onOpenHeroMode != null && onOpenSceneDetails != null) {
                        SettingsDivider()
                    }
                    if (onOpenSceneDetails != null) {
                        SettingsRow(
                            title = "Scene Details",
                            iconRole = AppIconRole.INFO_CIRCLE,
                            trailing = { SettingsNavigationChevron() },
                            onClick = onOpenSceneDetails,
                            modifier = Modifier.testTag("settings_display_scene_details_row")
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(SettingsTokens.GroupSpacing))

        // Animation & Transition Speed (compact card)
        Column {
            SettingsSectionHeader(text = "Animation & Transitions")
            GroupedCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 32.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Animation & Transition Speed",
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 15.sp,
                                lineHeight = 19.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = settingsColors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            AnimatedVisibility(
                                visible = !isDefaultAnimationMs,
                                enter = AppMotion.DefaultFadeIn + expandHorizontally(
                                    animationSpec = AppMotion.DefaultIntSizeSpec,
                                    expandFrom = Alignment.End
                                ),
                                exit = AppMotion.DefaultFadeOut + shrinkHorizontally(
                                    animationSpec = AppMotion.DefaultIntSizeSpec,
                                    shrinkTowards = Alignment.End
                                ),
                                label = "animation_speed_reset_visibility"
                            ) {
                                Box(
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) {
                                            draftAnimationMs = AppMotion.DefaultNormalDurationMs
                                            AppMotion.updateDurationMs(AppMotion.DefaultNormalDurationMs)
                                            onAnimationDurationMsChange(AppMotion.DefaultNormalDurationMs)
                                        }
                                        .testTag("animation_speed_reset_button"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(settingsColors.buttonContainer)
                                            .padding(horizontal = 9.dp, vertical = 4.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "Reset",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 11.5.sp
                                            ),
                                            color = settingsColors.textPrimary
                                        )
                                    }
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(accent.copy(alpha = if (settingsColors.isLight) 0.12f else 0.18f))
                                    .padding(horizontal = 9.dp, vertical = 3.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "$draftAnimationMs ms",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    ),
                                    color = accent,
                                    modifier = Modifier.testTag("animation_speed_ms_value")
                                )
                            }
                        }
                    }

                    SmoothFluidSlider(
                        value = draftAnimationMs.toFloat(),
                        onValueChange = { rawValue ->
                            val roundedMs = ((rawValue.roundToInt() + 5) / 10 * 10)
                                .coerceIn(AppMotion.MinDurationMs, AppMotion.MaxDurationMs)
                            draftAnimationMs = roundedMs
                            AppMotion.updateDurationMs(roundedMs)
                        },
                        onValueChangeFinished = {
                            if (draftAnimationMs != clampedAnimationMs) {
                                onAnimationDurationMsChange(draftAnimationMs)
                            }
                        },
                        valueRange = AppMotion.MinDurationMs.toFloat()..AppMotion.MaxDurationMs.toFloat(),
                        activeColor = accent,
                        inactiveTrackColor = settingsColors.divider.copy(alpha = 0.25f),
                        trackHeight = 6.dp,
                        thumbDiameter = 16.dp,
                        expandedThumbDiameter = 20.dp,
                        testTag = "animation_speed_ms_slider",
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${AppMotion.MinDurationMs} ms",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = settingsColors.textSecondary
                        )
                        Text(
                            text = "${AppMotion.DefaultNormalDurationMs} ms",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 11.sp,
                                fontWeight = if (isDefaultAnimationMs) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            color = if (isDefaultAnimationMs) accent else settingsColors.textSecondary
                        )
                        Text(
                            text = "${AppMotion.MaxDurationMs} ms",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = settingsColors.textSecondary
                        )
                    }
                }
            }
        }
    }

    if (showIconStyleDialog) {
        SettingsModalBottomSheet(
            title = stringResource(id = R.string.settings_icon_style_title),
            onDismissRequest = { showIconStyleDialog = false },
            colors = settingsColors,
            modifier = Modifier.testTag("icon_style_picker_dialog")
        ) {
            val animatedDismiss = LocalBottomSheetDismiss.current ?: { showIconStyleDialog = false }
            IconStyleSelector(
                selectedStyle = iconStyle,
                onSelectStyle = { selected ->
                    onIconStyleChange(selected)
                    animatedDismiss()
                }
            )
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = animatedDismiss,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = settingsColors.buttonContainer,
                    contentColor = settingsColors.textPrimary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
            ) {
                Text(
                    text = "Done",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.5.sp
                )
            }
        }
    }
}

@Composable
fun SettingsDisplaySceneDetailsPage(
    sceneDetailsDominantColor: Boolean,
    onSceneDetailsDominantColorChange: (Boolean) -> Unit,
    highQualityJavPhotoset: Boolean,
    onHighQualityJavPhotosetChange: (Boolean) -> Unit,
    onPreferenceChanged: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settingsColors = rememberSettingsColors()
    LaunchedEffect(context) {
        withContext(Dispatchers.IO) {
            SceneDetailsCardStylePreferences.hydrate(context)
        }
    }
    val stageCardsEnabled by SceneDetailsCardStylePreferences.stageCardsEnabled
        .collectAsStateWithLifecycle()
    val dominantColorSource by SceneDetailsCardStylePreferences.dominantColorSource
        .collectAsStateWithLifecycle()
    val dominantPlayButtonEnabled by SceneDetailsCardStylePreferences.dominantPlayButtonEnabled
        .collectAsStateWithLifecycle()
    val keepStageCardWhilePlaying by SceneDetailsCardStylePreferences.keepStageCardWhilePlaying
        .collectAsStateWithLifecycle()
    val hidePlayButton by SceneDetailsCardStylePreferences.hidePlayButton
        .collectAsStateWithLifecycle()
    val trailerCaptureEnabled by SceneDetailsCardStylePreferences.trailerCaptureEnabled
        .collectAsStateWithLifecycle()
    val viperGirlsEnabled by SceneDetailsCardStylePreferences.viperGirlsEnabled
        .collectAsStateWithLifecycle()

    val sourceOptions = DominantColorSource.entries
    val posterLabel = stringResource(id = R.string.settings_scene_details_dominant_source_poster)
    val studioLogoLabel = stringResource(id = R.string.settings_scene_details_dominant_source_studio_logo)
    val sourceTabs = remember(posterLabel, studioLogoLabel) {
        sourceOptions.map { source ->
            when (source) {
                DominantColorSource.POSTER -> posterLabel to AppIconRole.IMAGE
                DominantColorSource.STUDIO_LOGO -> studioLogoLabel to AppIconRole.STUDIO
            }
        }
    }
    val selectedSourceIndex = sourceOptions.indexOf(dominantColorSource).coerceAtLeast(0)

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        Column {
            SettingsSectionHeader(text = "Player & Layout")
            GroupedCard(colors = settingsColors) {
                SettingsRow(
                    title = stringResource(id = R.string.settings_scene_details_hide_play_button_title),
                    subtitle = stringResource(id = R.string.settings_scene_details_hide_play_button_subtitle),
                    trailing = {
                        AppSwitch(
                            checked = hidePlayButton,
                            onCheckedChange = { next ->
                                SceneDetailsCardStylePreferences.setHidePlayButton(context, next)
                                onPreferenceChanged()
                            },
                            modifier = Modifier.testTag("scene_details_hide_play_button_switch")
                        )
                    },
                    onClick = {
                        SceneDetailsCardStylePreferences.setHidePlayButton(context, !hidePlayButton)
                        onPreferenceChanged()
                    },
                    modifier = Modifier.testTag("settings_scene_details_hide_play_button_row")
                )

                SettingsDivider(colors = settingsColors)

                SettingsRow(
                    title = stringResource(id = R.string.settings_scene_details_stage_cards_title),
                    subtitle = stringResource(id = R.string.settings_scene_details_stage_cards_subtitle),
                    trailing = {
                        AppSwitch(
                            checked = stageCardsEnabled,
                            onCheckedChange = { next ->
                                SceneDetailsCardStylePreferences.setStageCardsEnabled(context, next)
                                onPreferenceChanged()
                            },
                            modifier = Modifier.testTag("scene_details_stage_cards_switch")
                        )
                    },
                    onClick = {
                        SceneDetailsCardStylePreferences.setStageCardsEnabled(context, !stageCardsEnabled)
                        onPreferenceChanged()
                    },
                    modifier = Modifier.testTag("settings_scene_details_stage_cards_row")
                )

                SettingsDivider(colors = settingsColors)

                SettingsRow(
                    title = stringResource(id = R.string.settings_scene_details_keep_card_playing_title),
                    subtitle = stringResource(id = R.string.settings_scene_details_keep_card_playing_subtitle),
                    trailing = {
                        AppSwitch(
                            checked = keepStageCardWhilePlaying,
                            onCheckedChange = { next ->
                                SceneDetailsCardStylePreferences.setKeepStageCardWhilePlaying(context, next)
                                onPreferenceChanged()
                            },
                            modifier = Modifier.testTag("scene_details_keep_card_playing_switch")
                        )
                    },
                    onClick = {
                        SceneDetailsCardStylePreferences.setKeepStageCardWhilePlaying(
                            context,
                            !keepStageCardWhilePlaying
                        )
                        onPreferenceChanged()
                    },
                    modifier = Modifier.testTag("settings_scene_details_keep_card_playing_row")
                )

                SettingsDivider(colors = settingsColors)

                SettingsRow(
                    title = stringResource(id = R.string.settings_scene_details_trailer_capture_title),
                    trailing = {
                        AppSwitch(
                            checked = trailerCaptureEnabled,
                            onCheckedChange = { next ->
                                SceneDetailsCardStylePreferences.setTrailerCaptureEnabled(context, next)
                                onPreferenceChanged()
                            },
                            modifier = Modifier.testTag("scene_details_trailer_capture_switch")
                        )
                    },
                    onClick = {
                        SceneDetailsCardStylePreferences.setTrailerCaptureEnabled(context, !trailerCaptureEnabled)
                        onPreferenceChanged()
                    },
                    modifier = Modifier.testTag("settings_scene_details_trailer_capture_row")
                )

                SettingsDivider(colors = settingsColors)

                SettingsRow(
                    title = stringResource(id = R.string.settings_scene_details_dominant_color_title),
                    subtitle = stringResource(id = R.string.settings_scene_details_dominant_color_subtitle),
                    trailing = {
                        AppSwitch(
                            checked = sceneDetailsDominantColor,
                            onCheckedChange = onSceneDetailsDominantColorChange,
                            modifier = Modifier.testTag("scene_details_dominant_color_switch")
                        )
                    },
                    onClick = { onSceneDetailsDominantColorChange(!sceneDetailsDominantColor) },
                    modifier = Modifier.testTag("settings_scene_details_dominant_color_row")
                )

                SettingsExpandableVisibility(
                    visible = sceneDetailsDominantColor,
                    label = "scene_details_stage_cards_expand"
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SettingsDivider(colors = settingsColors)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = SettingsTokens.RowHorizontalPadding, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(id = R.string.settings_scene_details_dominant_source_title),
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontSize = 16.sp,
                                    lineHeight = 21.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = settingsColors.textPrimary
                            )
                            Text(
                                text = stringResource(id = R.string.settings_scene_details_dominant_source_subtitle),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontSize = 13.sp,
                                    lineHeight = 17.sp
                                ),
                                color = settingsColors.textSecondary
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            SlidingCapsuleTabBar(
                                tabs = sourceTabs,
                                selectedIndex = selectedSourceIndex,
                                onSelectTab = { index ->
                                    sourceOptions.getOrNull(index)?.let { source ->
                                        SceneDetailsCardStylePreferences.setDominantColorSource(context, source)
                                        onPreferenceChanged()
                                    }
                                },
                                colors = settingsColors,
                                testTagPrefix = "dominant_source_option",
                                containerColor = settingsColors.background,
                                pillColor = if (settingsColors.isLight) settingsColors.cardContainer else settingsColors.buttonContainer,
                                contentPadding = PaddingValues(0.dp),
                                testTagForIndex = { idx, _ ->
                                    "dominant_source_option_${sourceOptions[idx].id}"
                                }
                            )
                        }
                        SettingsDivider(colors = settingsColors)
                        SettingsRow(
                            title = stringResource(id = R.string.settings_scene_details_dominant_play_button_title),
                            subtitle = stringResource(id = R.string.settings_scene_details_dominant_play_button_subtitle),
                            trailing = {
                                AppSwitch(
                                    checked = dominantPlayButtonEnabled,
                                    onCheckedChange = { next ->
                                        SceneDetailsCardStylePreferences.setDominantPlayButtonEnabled(context, next)
                                        onPreferenceChanged()
                                    },
                                    modifier = Modifier.testTag("scene_details_dominant_play_button_switch")
                                )
                            },
                            onClick = {
                                SceneDetailsCardStylePreferences.setDominantPlayButtonEnabled(
                                    context,
                                    !dominantPlayButtonEnabled
                                )
                                onPreferenceChanged()
                            },
                            modifier = Modifier.testTag("settings_scene_details_dominant_play_button_row")
                        )
                    }
                }
            }
        }

        Column {
            SettingsSectionHeader(text = "Photosets")
            GroupedCard(colors = settingsColors) {
                SettingsRow(
                    title = stringResource(id = R.string.settings_scene_details_vipergirls_title),
                    trailing = {
                        AppSwitch(
                            checked = viperGirlsEnabled,
                            onCheckedChange = { next ->
                                SceneDetailsCardStylePreferences.setViperGirlsEnabled(context, next)
                                onPreferenceChanged()
                            },
                            modifier = Modifier.testTag("scene_details_vipergirls_switch")
                        )
                    },
                    onClick = {
                        SceneDetailsCardStylePreferences.setViperGirlsEnabled(context, !viperGirlsEnabled)
                        onPreferenceChanged()
                    },
                    modifier = Modifier.testTag("settings_scene_details_vipergirls_row")
                )

                SettingsDivider(colors = settingsColors)

                SettingsRow(
                    title = stringResource(id = R.string.settings_scene_details_hq_jav_photoset_title),
                    trailing = {
                        AppSwitch(
                            checked = highQualityJavPhotoset,
                            onCheckedChange = onHighQualityJavPhotosetChange,
                            modifier = Modifier.testTag("high_quality_jav_photoset_switch")
                        )
                    },
                    onClick = { onHighQualityJavPhotosetChange(!highQualityJavPhotoset) },
                    modifier = Modifier.testTag("settings_scene_details_hq_jav_photoset_row")
                )
            }
        }
    }
}

@Composable
private fun SurfaceTintStrengthSelector(
    selectedStrength: com.example.ui.theme.SurfaceTintStrength,
    settingsColors: SettingsColors,
    onSelectStrength: (com.example.ui.theme.SurfaceTintStrength) -> Unit,
    modifier: Modifier = Modifier
) {
    val options = com.example.ui.theme.SurfaceTintStrength.entries
    val selectedIndex = options.indexOf(selectedStrength).coerceAtLeast(0)

    Column(modifier = modifier.fillMaxWidth()) {
        SettingsSectionHeader(text = stringResource(id = R.string.surface_tint_section))
        SlidingCapsuleTextBar(
            labels = remember(options) { options.map { it.label } },
            selectedIndex = selectedIndex,
            onSelectIndex = { index ->
                options.getOrNull(index)?.let(onSelectStrength)
            },
            colors = settingsColors,
            testTagPrefix = "surface_tint"
        )
    }
}
