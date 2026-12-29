package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import com.example.util.PasscodeManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class PasscodeDialogMode {
    SETUP_NEW,         // Enter new passcode -> Confirm new passcode
    VERIFY_TO_DISABLE, // Verify current passcode before turning off
    CHANGE_OLD         // Verify current passcode -> Enter new -> Confirm new
}

/**
 * Clean, airy Verify / Setup Passcode bottom sheet with elastic stretch transitions,
 * shared standalone circular keypad buttons, lockout protection, and localized strings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PasscodeSetupDialog(
    mode: PasscodeDialogMode,
    storedHash: String,
    onSuccess: (newPasscode: String?) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val accentColor = LocalAccentColor.current
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val settingsColors = rememberSettingsColors()

    val errorIncorrectText = stringResource(R.string.passcode_error_incorrect)
    val errorMismatchText = stringResource(R.string.passcode_error_mismatch)
    val errorSamePinText = stringResource(R.string.passcode_error_same_as_current)
    val verifyTitle = stringResource(R.string.passcode_verify_title)
    val verifyDisableSubtitle = stringResource(R.string.passcode_verify_disable_subtitle)
    val verifyChangeSubtitle = stringResource(R.string.passcode_verify_change_subtitle)
    val setNewTitle = stringResource(R.string.passcode_set_new_title)
    val setNewSubtitle = stringResource(R.string.passcode_set_new_subtitle)
    val confirmTitle = stringResource(R.string.passcode_confirm_title)
    val confirmSubtitle = stringResource(R.string.passcode_confirm_subtitle)

    var currentStep by remember(mode) {
        mutableStateOf(
            when (mode) {
                PasscodeDialogMode.SETUP_NEW -> "ENTER_NEW"
                PasscodeDialogMode.VERIFY_TO_DISABLE -> "VERIFY_CURRENT"
                PasscodeDialogMode.CHANGE_OLD -> "VERIFY_CURRENT_FOR_CHANGE"
            }
        )
    }

    var firstEnteredPin by remember(mode) { mutableStateOf("") }
    var currentPinInput by remember(mode) { mutableStateOf("") }
    var isError by remember(mode) { mutableStateOf(false) }
    var statusMessage by remember(mode) { mutableStateOf<String?>(null) }
    var lockoutRemainingSeconds by remember(mode) {
        mutableIntStateOf(
            if (mode == PasscodeDialogMode.SETUP_NEW) 0 else PasscodeManager.getRemainingLockoutSeconds(context)
        )
    }

    val shakeOffset = remember { Animatable(0f) }
    var shakeJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            shakeJob?.cancel()
            shakeJob = null
        }
    }

    val isVerificationStep = currentStep == "VERIFY_CURRENT" || currentStep == "VERIFY_CURRENT_FOR_CHANGE"
    val isLockedOut = isVerificationStep && lockoutRemainingSeconds > 0

    LaunchedEffect(isLockedOut) {
        while (lockoutRemainingSeconds > 0) {
            delay(1_000L)
            lockoutRemainingSeconds = PasscodeManager.getRemainingLockoutSeconds(context).coerceAtLeast(0)
            if (lockoutRemainingSeconds == 0) {
                isError = false
                statusMessage = null
                currentPinInput = ""
            }
        }
    }

    fun triggerShake(msg: String, resetToStep: String? = null) {
        shakeJob?.cancel()
        shakeJob = coroutineScope.launch {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            isError = true
            statusMessage = msg
            shakeOffset.snapTo(0f)
            shakeOffset.animateTo(
                targetValue = 0f,
                animationSpec = keyframes {
                    durationMillis = 360
                    0f at 0
                    -18f at 45
                    18f at 95
                    -13f at 145
                    13f at 195
                    -6f at 255
                    6f at 305
                    0f at 360
                }
            )
            delay(950L)
            if (!isLockedOut) {
                currentPinInput = ""
                isError = false
                statusMessage = null
                if (resetToStep != null) {
                    firstEnteredPin = ""
                    currentStep = resetToStep
                }
            }
            shakeJob = null
        }
    }

    fun handleVerificationFailure() {
        val triggeredLockout = PasscodeManager.recordFailedAttempt(context)
        if (triggeredLockout > 0) {
            lockoutRemainingSeconds = triggeredLockout
            shakeJob?.cancel()
            shakeJob = coroutineScope.launch {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                isError = true
                shakeOffset.snapTo(0f)
                shakeOffset.animateTo(
                    targetValue = 0f,
                    animationSpec = keyframes {
                        durationMillis = 360
                        0f at 0
                        -18f at 45
                        18f at 95
                        -13f at 145
                        13f at 195
                        -6f at 255
                        6f at 305
                        0f at 360
                    }
                )
                currentPinInput = ""
                shakeJob = null
            }
        } else {
            triggerShake(errorIncorrectText)
        }
    }

    fun handlePinComplete(pin: String) {
        when (currentStep) {
            "VERIFY_CURRENT" -> {
                if (isLockedOut) return
                if (storedHash.isBlank() || PasscodeManager.verifyPasscode(pin, storedHash)) {
                    PasscodeManager.resetFailedAttempts(context)
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onSuccess(null)
                } else {
                    handleVerificationFailure()
                }
            }
            "VERIFY_CURRENT_FOR_CHANGE" -> {
                if (isLockedOut) return
                if (storedHash.isBlank() || PasscodeManager.verifyPasscode(pin, storedHash)) {
                    PasscodeManager.resetFailedAttempts(context)
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentPinInput = ""
                    currentStep = "ENTER_NEW"
                } else {
                    handleVerificationFailure()
                }
            }
            "ENTER_NEW" -> {
                if (mode == PasscodeDialogMode.CHANGE_OLD &&
                    storedHash.isNotBlank() &&
                    PasscodeManager.verifyPasscode(pin, storedHash)
                ) {
                    triggerShake(errorSamePinText)
                    return
                }
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                firstEnteredPin = pin
                currentPinInput = ""
                currentStep = "CONFIRM_NEW"
            }
            "CONFIRM_NEW" -> {
                if (pin == firstEnteredPin) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onSuccess(pin)
                } else {
                    // Keep CONFIRM_NEW title visible during shake before returning cleanly to ENTER_NEW
                    triggerShake(errorMismatchText, resetToStep = "ENTER_NEW")
                }
            }
        }
    }

    fun onDigit(digit: String) {
        if (isLockedOut || isError || currentPinInput.length >= 4) return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val updated = currentPinInput + digit
        currentPinInput = updated
        if (updated.length == 4) {
            handlePinComplete(updated)
        }
    }

    fun onDel() {
        if (isLockedOut || isError || currentPinInput.isEmpty()) return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        currentPinInput = currentPinInput.dropLast(1)
        statusMessage = null
    }

    val sheetTitle = when (currentStep) {
        "VERIFY_CURRENT", "VERIFY_CURRENT_FOR_CHANGE" -> verifyTitle
        "ENTER_NEW" -> setNewTitle
        "CONFIRM_NEW" -> confirmTitle
        else -> verifyTitle
    }
    val sheetSubtitle = when (currentStep) {
        "VERIFY_CURRENT" -> verifyDisableSubtitle
        "VERIFY_CURRENT_FOR_CHANGE" -> verifyChangeSubtitle
        "ENTER_NEW" -> setNewSubtitle
        "CONFIRM_NEW" -> confirmSubtitle
        else -> null
    }

    val displayedErrorMessage = if (isLockedOut) {
        stringResource(R.string.passcode_error_lockout, lockoutRemainingSeconds)
    } else if (isError) {
        statusMessage
    } else {
        null
    }

    val badgeBg by animateColorAsState(
        targetValue = if (isError || isLockedOut) settingsColors.danger.copy(alpha = 0.14f) else accentColor.copy(alpha = 0.14f),
        animationSpec = AppMotion.DefaultColorSpec,
        label = "passcode_badge_bg"
    )
    val badgeTint by animateColorAsState(
        targetValue = if (isError || isLockedOut) settingsColors.danger else accentColor,
        animationSpec = AppMotion.DefaultColorSpec,
        label = "passcode_badge_tint"
    )
    val badgeScale by animateFloatAsState(
        targetValue = when {
            isError || isLockedOut -> 1.08f
            currentPinInput.length == 4 -> 1.06f
            else -> 1f
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "passcode_badge_scale"
    )

    SettingsModalBottomSheet(
        title = "",
        onDismissRequest = onDismiss,
        colors = settingsColors,
        showHeader = false,
        showCloseButton = false,
        modifier = Modifier.testTag("passcode_dialog")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
                .padding(bottom = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(56.dp)
                        .graphicsLayer {
                            scaleX = badgeScale
                            scaleY = badgeScale
                        }
                        .clip(CircleShape)
                        .background(badgeBg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = appIcon(
                            when {
                                isError || isLockedOut -> AppIconRole.ERROR
                                currentStep == "CONFIRM_NEW" -> AppIconRole.CHECK_CIRCLE
                                else -> AppIconRole.LOCK
                            }
                        ),
                        contentDescription = null,
                        tint = badgeTint,
                        modifier = Modifier.size(26.dp)
                    )
                }

                SettingsCircleIconButton(
                    icon = appIcon(AppIconRole.CLOSE),
                    contentDescription = "Close",
                    onClick = onDismiss,
                    colors = settingsColors,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .testTag("passcode_close_button")
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            AnimatedContent(
                targetState = Pair(sheetTitle, sheetSubtitle),
                transitionSpec = {
                    (fadeIn(tween(200)) + expandVertically(spring(dampingRatio = 0.72f, stiffness = 360f)) + scaleIn(initialScale = 0.94f)) togetherWith
                        (fadeOut(tween(140)) + shrinkVertically(tween(160)) + scaleOut(targetScale = 0.96f))
                },
                label = "passcode_title_transition"
            ) { (title, subtitle) ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = settingsColors.textPrimary,
                        textAlign = TextAlign.Center
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                            color = settingsColors.textSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 24.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            PasscodePinDotsRow(
                enteredLength = currentPinInput.length,
                isError = isError || isLockedOut,
                shakeOffsetDp = shakeOffset.value,
                accentColor = accentColor,
                errorColor = settingsColors.danger,
                idleBorderColor = settingsColors.textSecondary.copy(alpha = 0.42f)
            )

            AnimatedVisibility(
                visible = !displayedErrorMessage.isNullOrBlank(),
                enter = fadeIn(tween(180)) + expandVertically(spring(dampingRatio = 0.72f, stiffness = 380f)),
                exit = fadeOut(tween(140)) + shrinkVertically(tween(160))
            ) {
                Text(
                    text = displayedErrorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = settingsColors.danger,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .padding(top = 12.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            }

            Spacer(modifier = Modifier.height(26.dp))

            PasscodeNumericKeypad(
                digitEnabled = !isLockedOut && !isError,
                backspaceEnabled = !isLockedOut && !isError && currentPinInput.isNotEmpty(),
                buttonContainerColor = settingsColors.buttonContainer,
                buttonBorderColor = settingsColors.divider,
                contentColor = settingsColors.textPrimary,
                disabledContentColor = settingsColors.textSecondary.copy(alpha = 0.4f),
                onDigitClick = ::onDigit,
                onBackspaceClick = ::onDel,
                keyTestTagPrefix = "dialog_keypad_"
            )
        }
    }
}
