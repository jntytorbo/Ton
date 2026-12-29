package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.local.entity.SettingsEntity
import com.example.network.GoogleTranslateService
import com.example.ui.SettingsSection
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import com.example.util.PasscodeAutoLockTimeout

// -----------------------------------------------------------------------------
// CAPTIONS HUB & SUB-PAGES
// -----------------------------------------------------------------------------

@Composable
fun SettingsCaptionsPage(
    enableSubtitleCat: Boolean,
    onEnableSubtitleCatChange: (Boolean) -> Unit,
    preferredCaptionLang: String,
    onPreferredCaptionLangChange: (String) -> Unit,
    translateDescriptions: Boolean,
    onTranslateDescriptionsChange: (Boolean) -> Unit,
    descriptionTargetLang: String,
    onDescriptionTargetLangChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()
    var showPreferredCaptionLangDialog by remember { mutableStateOf(false) }
    var showDescriptionTargetLangDialog by remember { mutableStateOf(false) }

    val preferredCaptionDisplay = remember(preferredCaptionLang) {
        GoogleTranslateService.getLanguageDisplayName(preferredCaptionLang)
    }
    val descriptionTargetDisplay = remember(descriptionTargetLang) {
        GoogleTranslateService.getLanguageDisplayName(descriptionTargetLang)
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        // 1. JAV & Video Subtitles
        Column {
            SettingsSectionHeader(text = "JAV & Video Subtitles")
            GroupedCard {
                SettingsRow(
                    title = "SubtitleCat",
                    iconRole = AppIconRole.SUBTITLE_CAT,
                    trailing = {
                        AppSwitch(
                            checked = enableSubtitleCat,
                            onCheckedChange = onEnableSubtitleCatChange,
                            modifier = Modifier.testTag("subtitlecat_switch")
                        )
                    },
                    onClick = { onEnableSubtitleCatChange(!enableSubtitleCat) },
                    modifier = Modifier.testTag("subtitlecat_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = "Preferred Language",
                    iconRole = AppIconRole.LANGUAGE_WEB,
                    trailing = {
                        SettingsValueChevron(
                            value = preferredCaptionDisplay,
                            colors = settingsColors
                        )
                    },
                    onClick = { showPreferredCaptionLangDialog = true },
                    modifier = Modifier.testTag("preferred_caption_language_row")
                )
            }
        }

        // 2. Description Translation
        Column {
            SettingsSectionHeader(text = "Description Translation")
            GroupedCard {
                SettingsRow(
                    title = "Translate Descriptions",
                    iconRole = AppIconRole.TRANSLATE,
                    trailing = {
                        AppSwitch(
                            checked = translateDescriptions,
                            onCheckedChange = onTranslateDescriptionsChange,
                            modifier = Modifier.testTag("translate_descriptions_switch")
                        )
                    },
                    onClick = { onTranslateDescriptionsChange(!translateDescriptions) },
                    modifier = Modifier.testTag("translate_descriptions_row")
                )

                SettingsExpandableVisibility(visible = translateDescriptions) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SettingsDivider()
                        SettingsRow(
                            title = "Target Language",
                            iconRole = AppIconRole.LANGUAGE_WEB,
                            trailing = {
                                SettingsValueChevron(
                                    value = descriptionTargetDisplay,
                                    colors = settingsColors
                                )
                            },
                            onClick = { showDescriptionTargetLangDialog = true },
                            modifier = Modifier.testTag("description_target_language_row")
                        )
                    }
                }
            }
        }
    }

    if (showPreferredCaptionLangDialog) {
        SystemLocalesLanguagePickerDialog(
            title = "Preferred Subtitle Language",
            selectedLanguageCode = preferredCaptionLang,
            onSelectLanguage = onPreferredCaptionLangChange,
            onDismiss = { showPreferredCaptionLangDialog = false },
            dialogTestTag = "preferred_caption_lang_dialog"
        )
    }

    if (showDescriptionTargetLangDialog) {
        SystemLocalesLanguagePickerDialog(
            title = "Description Target Language",
            selectedLanguageCode = descriptionTargetLang,
            onSelectLanguage = onDescriptionTargetLangChange,
            onDismiss = { showDescriptionTargetLangDialog = false },
            dialogTestTag = "description_target_lang_dialog"
        )
    }
}

// -----------------------------------------------------------------------------
// CATALOGUES MANAGEMENT HUB
// -----------------------------------------------------------------------------

@Composable
fun SettingsCataloguesHub(
    currentSettings: SettingsEntity,
    onNavigateTo: (SettingsSection) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        Column {
            SettingsSectionHeader(text = "Catalogues & Feeds")
            GroupedCard {
                SettingsRow(
                    title = "Catalogues & Order",
                    iconRole = AppIconRole.SETTINGS_CATALOGUES,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.CATALOGUES_ORDER) },
                    modifier = Modifier.testTag("settings_catalogues_order_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = "Card Logos",
                    iconRole = AppIconRole.IMAGE,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.CATALOGUES_LOGOS) },
                    modifier = Modifier.testTag("settings_catalogues_logos_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = "Filters",
                    iconRole = AppIconRole.SETTINGS_FILTER,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.CATALOGUES_FILTERS) },
                    modifier = Modifier.testTag("settings_catalogues_filters_row")
                )
            }
        }
    }
}

// -----------------------------------------------------------------------------
// NOTIFICATIONS HUB & SUB-PAGES
// -----------------------------------------------------------------------------

@Composable
fun SettingsNotificationsHub(
    hasPermission: Boolean,
    monitoredActorsCount: Int,
    monitoredStudiosCount: Int,
    isBatteryOptimizationIgnored: Boolean,
    onNavigateTo: (SettingsSection) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        Column {
            SettingsSectionHeader(text = "Alerts & Background Sync")
            GroupedCard {
                SettingsRow(
                    title = "Alerts & Permissions",
                    iconRole = AppIconRole.NOTIFICATION,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.NOTIFICATIONS_PERMISSIONS) },
                    modifier = Modifier.testTag("settings_notifications_permissions_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = "Monitored Sources",
                    iconRole = AppIconRole.USER_GROUP,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.NOTIFICATIONS_SOURCES) },
                    modifier = Modifier.testTag("settings_notifications_sources_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = "Background & Battery",
                    iconRole = AppIconRole.SETTINGS_BATTERY,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.NOTIFICATIONS_BATTERY) },
                    modifier = Modifier.testTag("settings_notifications_battery_row")
                )
            }
        }
    }
}

@Composable
fun SettingsNotificationsUnifiedPage(
    hasPermission: Boolean,
    isSendingTest: Boolean,
    statusMessage: String,
    monitoredActorsTotal: Int,
    @Suppress("UNUSED_PARAMETER") monitoredActorsCount: Int,
    monitoredStudiosCount: Int,
    monitoredWebCataloguesCount: Int,
    sexMexNotificationsEnabled: Boolean,
    isSexMexDeleted: Boolean,
    pornhubNotificationsEnabled: Boolean,
    pornhubCatalogues: List<WebNotificationCatalogueItem>,
    enabledPornhubCatalogueIds: Set<String>,
    xhamsterNotificationsEnabled: Boolean,
    xhamsterCatalogues: List<WebNotificationCatalogueItem>,
    enabledXhamsterCatalogueIds: Set<String>,
    onlyhavenNotificationsEnabled: Boolean,
    savedOnlyhavenCreatorsCount: Int,
    smartPowerGuardEnabled: Boolean,
    isBatteryOptimizationIgnored: Boolean,
    onRequestPermission: () -> Unit,
    onOpenSystemSettings: () -> Unit,
    onSendTestNotification: () -> Unit,
    onSexMexNotificationsChange: (Boolean) -> Unit,
    onPornhubNotificationsChange: (Boolean) -> Unit,
    onPornhubCatalogueNotificationChange: (String, Boolean) -> Unit,
    onXhamsterNotificationsChange: (Boolean) -> Unit,
    onXhamsterCatalogueNotificationChange: (String, Boolean) -> Unit,
    onOnlyhavenNotificationsChange: (Boolean) -> Unit,
    onSmartPowerGuardChange: (Boolean) -> Unit,
    onOpenBatteryOptimizationSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        SettingsNotificationsPermissionsPage(
            hasPermission = hasPermission,
            isSendingTest = isSendingTest,
            statusMessage = statusMessage,
            monitoredActorsTotal = monitoredActorsTotal,
            monitoredStudiosCount = monitoredStudiosCount,
            monitoredWebCataloguesCount = monitoredWebCataloguesCount,
            onRequestPermission = onRequestPermission,
            onOpenSystemSettings = onOpenSystemSettings,
            onSendTestNotification = onSendTestNotification
        )

        SettingsNotificationsSourcesPage(
            sexMexNotificationsEnabled = sexMexNotificationsEnabled,
            isSexMexDeleted = isSexMexDeleted,
            pornhubNotificationsEnabled = pornhubNotificationsEnabled,
            pornhubCatalogues = pornhubCatalogues,
            enabledPornhubCatalogueIds = enabledPornhubCatalogueIds,
            xhamsterNotificationsEnabled = xhamsterNotificationsEnabled,
            xhamsterCatalogues = xhamsterCatalogues,
            enabledXhamsterCatalogueIds = enabledXhamsterCatalogueIds,
            onlyhavenNotificationsEnabled = onlyhavenNotificationsEnabled,
            savedOnlyhavenCreatorsCount = savedOnlyhavenCreatorsCount,
            onSexMexNotificationsChange = onSexMexNotificationsChange,
            onPornhubNotificationsChange = onPornhubNotificationsChange,
            onPornhubCatalogueNotificationChange = onPornhubCatalogueNotificationChange,
            onXhamsterNotificationsChange = onXhamsterNotificationsChange,
            onXhamsterCatalogueNotificationChange = onXhamsterCatalogueNotificationChange,
            onOnlyhavenNotificationsChange = onOnlyhavenNotificationsChange
        )

        SettingsNotificationsBatteryPage(
            smartPowerGuardEnabled = smartPowerGuardEnabled,
            isBatteryOptimizationIgnored = isBatteryOptimizationIgnored,
            onSmartPowerGuardChange = onSmartPowerGuardChange,
            onOpenBatteryOptimizationSettings = onOpenBatteryOptimizationSettings
        )
    }
}

@Composable
fun SettingsNotificationsPermissionsPage(
    hasPermission: Boolean,
    isSendingTest: Boolean,
    statusMessage: String,
    monitoredActorsTotal: Int,
    monitoredStudiosCount: Int,
    monitoredWebCataloguesCount: Int,
    onRequestPermission: () -> Unit,
    onOpenSystemSettings: () -> Unit,
    onSendTestNotification: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()
    val allowSummaryText = remember(monitoredActorsTotal, monitoredStudiosCount, monitoredWebCataloguesCount) {
        if (monitoredWebCataloguesCount > 0) {
            "Be notified when new scenes are released for your $monitoredActorsTotal actors, $monitoredStudiosCount studios, and $monitoredWebCataloguesCount enabled web catalogue${if (monitoredWebCataloguesCount == 1) "" else "s"}."
        } else {
            "Be notified when new scenes are released for your $monitoredActorsTotal actors and $monitoredStudiosCount studios."
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        Column {
            SettingsSectionHeader(text = "Alerts & Permissions")
            GroupedCard {
                SettingsRow(
                    title = "Allow notifications",
                    trailing = {
                        AppSwitch(
                            checked = hasPermission,
                            onCheckedChange = { wantEnabled ->
                                if (wantEnabled && !hasPermission) {
                                    onRequestPermission()
                                } else {
                                    onOpenSystemSettings()
                                }
                            },
                            modifier = Modifier.testTag("settings_allow_notifications_switch")
                        )
                    },
                    onClick = if (hasPermission) onOpenSystemSettings else onRequestPermission,
                    modifier = Modifier.testTag("settings_grant_notification_permission_button")
                )
            }
        }

        Column {
            SettingsSectionHeader(text = "Testing")
            GroupedCard {
                SettingsRow(
                    title = if (isSendingTest) "Sending Test Notification..." else "Send Test Notification",
                    iconRole = AppIconRole.NOTIFICATION,
                    trailing = {
                        if (isSendingTest) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = settingsColors.textPrimary
                            )
                        } else {
                            SettingsNavigationChevron()
                        }
                    },
                    onClick = if (isSendingTest) null else onSendTestNotification,
                    modifier = Modifier.testTag("settings_send_test_notification_button")
                )

                SettingsExpandableVisibility(
                    visible = statusMessage.isNotBlank(),
                    label = "notification_status_feedback"
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SettingsDivider()
                        Text(
                            text = statusMessage,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            ),
                            color = settingsColors.textSecondary,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsNotificationsSourcesPage(
    sexMexNotificationsEnabled: Boolean,
    isSexMexDeleted: Boolean,
    pornhubNotificationsEnabled: Boolean,
    pornhubCatalogues: List<WebNotificationCatalogueItem>,
    enabledPornhubCatalogueIds: Set<String>,
    xhamsterNotificationsEnabled: Boolean,
    xhamsterCatalogues: List<WebNotificationCatalogueItem>,
    enabledXhamsterCatalogueIds: Set<String>,
    onlyhavenNotificationsEnabled: Boolean,
    savedOnlyhavenCreatorsCount: Int,
    onSexMexNotificationsChange: (Boolean) -> Unit,
    onPornhubNotificationsChange: (Boolean) -> Unit,
    onPornhubCatalogueNotificationChange: (String, Boolean) -> Unit,
    onXhamsterNotificationsChange: (Boolean) -> Unit,
    onXhamsterCatalogueNotificationChange: (String, Boolean) -> Unit,
    onOnlyhavenNotificationsChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        WebNotificationSourcesSection(
            sexMexEnabled = sexMexNotificationsEnabled,
            isSexMexDeleted = isSexMexDeleted,
            pornhubEnabled = pornhubNotificationsEnabled,
            pornhubCatalogues = pornhubCatalogues,
            enabledPornhubCatalogueIds = enabledPornhubCatalogueIds,
            xhamsterEnabled = xhamsterNotificationsEnabled,
            xhamsterCatalogues = xhamsterCatalogues,
            enabledXhamsterCatalogueIds = enabledXhamsterCatalogueIds,
            onlyhavenEnabled = onlyhavenNotificationsEnabled,
            savedOnlyhavenCreatorsCount = savedOnlyhavenCreatorsCount,
            onSexMexEnabledChange = onSexMexNotificationsChange,
            onPornhubEnabledChange = onPornhubNotificationsChange,
            onPornhubCatalogueToggle = onPornhubCatalogueNotificationChange,
            onXhamsterEnabledChange = onXhamsterNotificationsChange,
            onXhamsterCatalogueToggle = onXhamsterCatalogueNotificationChange,
            onOnlyhavenEnabledChange = onOnlyhavenNotificationsChange,
            settingsColors = settingsColors
        )
    }
}

@Composable
fun SettingsNotificationsBatteryPage(
    smartPowerGuardEnabled: Boolean,
    isBatteryOptimizationIgnored: Boolean,
    onSmartPowerGuardChange: (Boolean) -> Unit,
    onOpenBatteryOptimizationSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        Column {
            SettingsSectionHeader(text = "Battery protection")
            GroupedCard {
                SettingsRow(
                    title = "Smart Power Guard",
                    trailing = {
                        AppSwitch(
                            checked = smartPowerGuardEnabled,
                            onCheckedChange = onSmartPowerGuardChange,
                            modifier = Modifier.testTag("settings_smart_power_guard_switch")
                        )
                    },
                    onClick = { onSmartPowerGuardChange(!smartPowerGuardEnabled) },
                    modifier = Modifier.testTag("settings_smart_power_guard_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = "Battery Optimization",
                    trailing = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = if (isBatteryOptimizationIgnored) "Unrestricted" else "Optimize",
                                color = if (isBatteryOptimizationIgnored) {
                                    settingsColors.textSecondary
                                } else {
                                    settingsColors.danger
                                },
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                            SettingsNavigationChevron()
                        }
                    },
                    onClick = onOpenBatteryOptimizationSettings,
                    modifier = Modifier.testTag("settings_battery_optimization_button")
                )
            }
        }
    }
}

// -----------------------------------------------------------------------------
// PRIVACY HUB & SUB-PAGES
// -----------------------------------------------------------------------------

@Composable
private fun autoLockTimeoutLabel(timeout: PasscodeAutoLockTimeout): String = when (timeout) {
    PasscodeAutoLockTimeout.IMMEDIATE -> stringResource(R.string.passcode_auto_lock_immediate)
    PasscodeAutoLockTimeout.SECONDS_30 -> stringResource(R.string.passcode_auto_lock_30s)
    PasscodeAutoLockTimeout.MINUTE_1 -> stringResource(R.string.passcode_auto_lock_1m)
    PasscodeAutoLockTimeout.MINUTES_5 -> stringResource(R.string.passcode_auto_lock_5m)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsAppLockSecuritySection(
    isPasscodeEnabled: Boolean,
    passcodeHash: String,
    autoLockTimeout: PasscodeAutoLockTimeout,
    onAutoLockTimeoutChange: (PasscodeAutoLockTimeout) -> Unit,
    onEnablePasscode: (String) -> Unit,
    onDisablePasscode: () -> Unit,
    onChangePasscode: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val settingsColors = rememberSettingsColors()
    var activeDialogMode by remember { mutableStateOf<PasscodeDialogMode?>(null) }
    var showAutoLockSheet by remember { mutableStateOf(false) }

    if (activeDialogMode != null) {
        PasscodeSetupDialog(
            mode = activeDialogMode!!,
            storedHash = passcodeHash,
            onSuccess = { newPin ->
                when (activeDialogMode) {
                    PasscodeDialogMode.SETUP_NEW -> {
                        if (newPin != null) onEnablePasscode(newPin)
                    }
                    PasscodeDialogMode.VERIFY_TO_DISABLE -> {
                        onDisablePasscode()
                    }
                    PasscodeDialogMode.CHANGE_OLD -> {
                        if (newPin != null) onChangePasscode(newPin)
                    }
                    null -> {}
                }
                activeDialogMode = null
            },
            onDismiss = { activeDialogMode = null }
        )
    }

    if (showAutoLockSheet) {
        SettingsModalBottomSheet(
            title = stringResource(R.string.passcode_auto_lock_sheet_title),
            onDismissRequest = { showAutoLockSheet = false },
            colors = settingsColors
        ) {
            GroupedCard {
                PasscodeAutoLockTimeout.entries.forEachIndexed { index, option ->
                    if (index > 0) SettingsDivider()
                    SettingsBottomSheetOptionRow(
                        title = autoLockTimeoutLabel(option),
                        selected = option == autoLockTimeout,
                        onClick = {
                            onAutoLockTimeoutChange(option)
                            showAutoLockSheet = false
                        },
                        colors = settingsColors,
                        modifier = Modifier.testTag("auto_lock_option_${option.id}")
                    )
                }
            }
        }
    }

    Column(modifier = modifier) {
        SettingsSectionHeader(text = stringResource(R.string.passcode_security_title))
        GroupedCard {
            SettingsRow(
                title = stringResource(R.string.passcode_row_title),
                iconRole = if (isPasscodeEnabled) AppIconRole.LOCK else AppIconRole.LOCK_OPEN,
                trailing = {
                    AppSwitch(
                        checked = isPasscodeEnabled,
                        onCheckedChange = { enable ->
                            activeDialogMode = if (enable) {
                                PasscodeDialogMode.SETUP_NEW
                            } else {
                                PasscodeDialogMode.VERIFY_TO_DISABLE
                            }
                        },
                        modifier = Modifier.testTag("app_passcode_switch")
                    )
                },
                onClick = {
                    activeDialogMode = if (isPasscodeEnabled) {
                        PasscodeDialogMode.VERIFY_TO_DISABLE
                    } else {
                        PasscodeDialogMode.SETUP_NEW
                    }
                },
                modifier = Modifier.testTag("settings_privacy_app_lock_row")
            )

            SettingsExpandableVisibility(visible = isPasscodeEnabled) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SettingsDivider()
                    SettingsRow(
                        title = stringResource(R.string.passcode_change_row_title),
                        iconRole = AppIconRole.KEY,
                        trailing = { SettingsNavigationChevron() },
                        onClick = { activeDialogMode = PasscodeDialogMode.CHANGE_OLD },
                        modifier = Modifier.testTag("settings_change_passcode_row")
                    )
                    SettingsDivider()
                    SettingsRow(
                        title = stringResource(R.string.passcode_auto_lock_row_title),
                        iconRole = AppIconRole.HISTORY,
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = autoLockTimeoutLabel(autoLockTimeout),
                                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                                    color = settingsColors.textSecondary
                                )
                                SettingsNavigationChevron()
                            }
                        },
                        onClick = { showAutoLockSheet = true },
                        modifier = Modifier.testTag("settings_auto_lock_row")
                    )
                }
            }
        }
        Text(
            text = stringResource(R.string.passcode_privacy_footer),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
            color = settingsColors.textSecondary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)
        )
    }
}

@Composable
fun SettingsPrivacyHub(
    isPasscodeEnabled: Boolean,
    betaTestPrivacy: Boolean,
    onNavigateTo: (SettingsSection) -> Unit,
    passcodeHash: String = "",
    autoLockTimeout: PasscodeAutoLockTimeout = PasscodeAutoLockTimeout.IMMEDIATE,
    onAutoLockTimeoutChange: ((PasscodeAutoLockTimeout) -> Unit)? = null,
    onEnablePasscode: ((String) -> Unit)? = null,
    onDisablePasscode: (() -> Unit)? = null,
    onChangePasscode: ((String) -> Unit)? = null,
    onBetaTestPrivacyChange: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val inlinePasscodeEnabled = onEnablePasscode != null && onDisablePasscode != null && onChangePasscode != null

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        if (inlinePasscodeEnabled) {
            SettingsAppLockSecuritySection(
                isPasscodeEnabled = isPasscodeEnabled,
                passcodeHash = passcodeHash,
                autoLockTimeout = autoLockTimeout,
                onAutoLockTimeoutChange = { onAutoLockTimeoutChange?.invoke(it) },
                onEnablePasscode = onEnablePasscode!!,
                onDisablePasscode = onDisablePasscode!!,
                onChangePasscode = onChangePasscode!!
            )
        } else {
            Column {
                SettingsSectionHeader(text = stringResource(R.string.passcode_security_title))
                GroupedCard {
                    SettingsRow(
                        title = stringResource(R.string.passcode_row_title),
                        iconRole = if (isPasscodeEnabled) AppIconRole.LOCK else AppIconRole.LOCK_OPEN,
                        trailing = { SettingsNavigationChevron() },
                        onClick = { onNavigateTo(SettingsSection.PRIVACY_APP_LOCK) },
                        modifier = Modifier.testTag("settings_privacy_app_lock_row")
                    )
                }
            }
        }

        Column {
            SettingsSectionHeader(text = "Media Privacy")
            GroupedCard {
                if (onBetaTestPrivacyChange != null) {
                    SettingsRow(
                        title = "Beta Test Privacy",
                        iconRole = AppIconRole.VISIBILITY_OFF,
                        trailing = {
                            AppSwitch(
                                checked = betaTestPrivacy,
                                onCheckedChange = onBetaTestPrivacyChange,
                                modifier = Modifier.testTag("beta_test_privacy_switch")
                            )
                        },
                        onClick = { onBetaTestPrivacyChange(!betaTestPrivacy) },
                        modifier = Modifier.testTag("settings_privacy_media_blur_row")
                    )
                } else {
                    SettingsRow(
                        title = "Media & Cover Blur",
                        iconRole = AppIconRole.VISIBILITY_OFF,
                        trailing = { SettingsNavigationChevron() },
                        onClick = { onNavigateTo(SettingsSection.PRIVACY_MEDIA_BLUR) },
                        modifier = Modifier.testTag("settings_privacy_media_blur_row")
                    )
                }
            }
        }
    }
}

@Composable
fun SettingsPrivacyAppLockPage(
    isPasscodeEnabled: Boolean,
    passcodeHash: String,
    onEnablePasscode: (String) -> Unit,
    onDisablePasscode: () -> Unit,
    onChangePasscode: (String) -> Unit,
    autoLockTimeout: PasscodeAutoLockTimeout = PasscodeAutoLockTimeout.IMMEDIATE,
    onAutoLockTimeoutChange: (PasscodeAutoLockTimeout) -> Unit = {},
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        SettingsAppLockSecuritySection(
            isPasscodeEnabled = isPasscodeEnabled,
            passcodeHash = passcodeHash,
            autoLockTimeout = autoLockTimeout,
            onAutoLockTimeoutChange = onAutoLockTimeoutChange,
            onEnablePasscode = onEnablePasscode,
            onDisablePasscode = onDisablePasscode,
            onChangePasscode = onChangePasscode
        )
    }
}

@Composable
fun SettingsPrivacyMediaBlurPage(
    betaTestPrivacy: Boolean,
    onBetaTestPrivacyChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        Column {
            SettingsSectionHeader(text = "Media Privacy")
            GroupedCard {
                SettingsRow(
                    title = "Beta Test Privacy",
                    trailing = {
                        AppSwitch(
                            checked = betaTestPrivacy,
                            onCheckedChange = onBetaTestPrivacyChange,
                            modifier = Modifier.testTag("beta_test_privacy_switch")
                        )
                    },
                    onClick = { onBetaTestPrivacyChange(!betaTestPrivacy) }
                )
            }
        }
    }
}

// -----------------------------------------------------------------------------
// INTEGRATIONS HUB
// -----------------------------------------------------------------------------

@Composable
fun SettingsIntegrationsHub(
    currentSettings: SettingsEntity,
    onNavigateTo: (SettingsSection) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(SettingsTokens.GroupSpacing)
    ) {
        Column {
            SettingsSectionHeader(text = "Connected Services")
            GroupedCard {
                SettingsRow(
                    title = "Debrid Services",
                    iconRole = AppIconRole.CLOUD,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.INTEGRATIONS_DEBRID) },
                    modifier = Modifier.testTag("settings_integrations_debrid_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = "Metadata Providers",
                    iconRole = AppIconRole.SETTINGS_INTEGRATIONS,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.INTEGRATIONS_METADATA) },
                    modifier = Modifier.testTag("settings_integrations_metadata_row")
                )

                SettingsDivider()

                SettingsRow(
                    title = "AI Services",
                    iconRole = AppIconRole.SETTINGS_AI,
                    trailing = { SettingsNavigationChevron() },
                    onClick = { onNavigateTo(SettingsSection.INTEGRATIONS_AI) },
                    modifier = Modifier.testTag("settings_integrations_ai_row")
                )
            }
        }
    }
}
