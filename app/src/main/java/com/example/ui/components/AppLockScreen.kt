package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.example.util.PasscodeUnlockResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Fullscreen app lock overlay matching [PasscodeSetupDialog]'s modern elastic design,
 * with fixed-slot stretching dots, standalone circular keypad buttons, lockout countdown,
 * coroutine cleanup, accessibility semantics, and Room retry recovery.
 */
@Composable
fun AppLockScreen(
    onUnlock: (String) -> PasscodeUnlockResult,
    getRemainingLockoutSeconds: () -> Int = { 0 },
    onRetryLoadSettings: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val accentColor = LocalAccentColor.current
    val settingsColors = rememberSettingsColors()
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()

    val errorIncorrectText = stringResource(R.string.passcode_error_incorrect)
    val errorUnavailableText = stringResource(R.string.passcode_error_unavailable)
    val lockTitleText = stringResource(R.string.passcode_lock_title)
    val lockSubtitleText = stringResource(R.string.passcode_lock_subtitle)
    val lockedCd = stringResource(R.string.passcode_locked_cd)

    var enteredPin by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }
    var isUnlocking by remember { mutableStateOf(false) }
    var isUnavailableError by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var lockoutRemainingSeconds by remember { mutableIntStateOf(getRemainingLockoutSeconds()) }

    val shakeOffset = remember { Animatable(0f) }
    var shakeJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            shakeJob?.cancel()
            shakeJob = null
        }
    }

    // Live countdown ticker when temporarily locked out after repeated failed attempts
    LaunchedEffect(lockoutRemainingSeconds > 0) {
        while (lockoutRemainingSeconds > 0) {
            delay(1_000L)
            lockoutRemainingSeconds = getRemainingLockoutSeconds().coerceAtLeast(0)
            if (lockoutRemainingSeconds == 0 && !isUnavailableError) {
                isError = false
                errorMessage = null
                enteredPin = ""
            }
        }
    }

    val isLockedOut = lockoutRemainingSeconds > 0
    val lockoutMessage = if (isLockedOut) {
        stringResource(R.string.passcode_error_lockout, lockoutRemainingSeconds)
    } else {
        null
    }

    fun triggerShake(msg: String, keepUntilCleared: Boolean = false) {
        shakeJob?.cancel()
        shakeJob = coroutineScope.launch {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            isError = true
            errorMessage = msg
            shakeOffset.snapTo(0f)
            shakeOffset.animateTo(
                targetValue = 0f,
                animationSpec = keyframes {
                    durationMillis = 380
                    0f at 0
                    -20f at 50
                    20f at 100
                    -14f at 150
                    14f at 200
                    -8f at 255
                    8f at 310
                    0f at 380
                }
            )
            if (!keepUntilCleared) {
                delay(900L)
                if (!isLockedOut) {
                    enteredPin = ""
                    isError = false
                    errorMessage = null
                }
            } else {
                enteredPin = ""
            }
            shakeJob = null
        }
    }

    fun handleDigitPress(digit: String) {
        if (isUnlocking || isLockedOut || isError || enteredPin.length >= 4) return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val updated = enteredPin + digit
        enteredPin = updated
        if (updated.length == 4) {
            when (val result = onUnlock(updated)) {
                is PasscodeUnlockResult.Success -> {
                    isUnlocking = true
                    isUnavailableError = false
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
                is PasscodeUnlockResult.Invalid -> {
                    isUnavailableError = false
                    val msg = if (result.remainingAttemptsBeforeLockout in 1..2) {
                        context.getString(
                            R.string.passcode_error_attempts_left,
                            result.remainingAttemptsBeforeLockout
                        )
                    } else {
                        errorIncorrectText
                    }
                    triggerShake(msg)
                }
                is PasscodeUnlockResult.LockedOut -> {
                    isUnavailableError = false
                    lockoutRemainingSeconds = result.remainingSeconds
                    triggerShake(
                        msg = "",
                        keepUntilCleared = true
                    )
                }
                is PasscodeUnlockResult.Unavailable -> {
                    isUnavailableError = true
                    triggerShake(errorUnavailableText, keepUntilCleared = true)
                }
            }
        }
    }

    fun handleBackspace() {
        if (isUnlocking || isLockedOut || isError || enteredPin.isEmpty()) return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        enteredPin = enteredPin.dropLast(1)
        errorMessage = null
    }

    val badgeBg by animateColorAsState(
        targetValue = if (isError || isLockedOut) settingsColors.danger.copy(alpha = 0.14f) else accentColor.copy(alpha = 0.14f),
        animationSpec = AppMotion.DefaultColorSpec,
        label = "lock_badge_bg"
    )
    val badgeTint by animateColorAsState(
        targetValue = if (isError || isLockedOut) settingsColors.danger else accentColor,
        animationSpec = AppMotion.DefaultColorSpec,
        label = "lock_badge_tint"
    )
    val badgeScale by animateFloatAsState(
        targetValue = when {
            isError || isLockedOut -> 1.08f
            enteredPin.length == 4 -> 1.06f
            else -> 1f
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "lock_badge_scale"
    )

    val displayMessage = when {
        isLockedOut -> lockoutMessage
        isError && !errorMessage.isNullOrBlank() -> errorMessage
        else -> lockSubtitleText
    }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .testTag("app_lock_screen"),
        color = settingsColors.sheetBackground
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 36.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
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
                            if (isError || isLockedOut) AppIconRole.ERROR else AppIconRole.LOCK
                        ),
                        contentDescription = if (isError || isLockedOut) errorIncorrectText else lockedCd,
                        tint = badgeTint,
                        modifier = Modifier.size(30.dp)
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))

                Text(
                    text = lockTitleText,
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Bold
                    ),
                    color = settingsColors.textPrimary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = displayMessage.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                    color = if (isError || isLockedOut) settingsColors.danger else settingsColors.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )

                AnimatedVisibility(
                    visible = isUnavailableError && !isLockedOut,
                    enter = fadeIn(tween(180)) + expandVertically(),
                    exit = fadeOut(tween(140)) + shrinkVertically()
                ) {
                    TextButton(
                        onClick = {
                            isUnavailableError = false
                            isError = false
                            errorMessage = null
                            enteredPin = ""
                            onRetryLoadSettings()
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = accentColor),
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .testTag("app_lock_retry_button")
                    ) {
                        Text(
                            text = stringResource(R.string.passcode_retry_button),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(30.dp))

                PasscodePinDotsRow(
                    enteredLength = enteredPin.length,
                    isError = isError || isLockedOut,
                    shakeOffsetDp = shakeOffset.value,
                    accentColor = accentColor,
                    errorColor = settingsColors.danger,
                    idleBorderColor = settingsColors.textSecondary.copy(alpha = 0.42f)
                )

                Spacer(modifier = Modifier.height(38.dp))

                PasscodeNumericKeypad(
                    digitEnabled = !isUnlocking && !isLockedOut && !isError,
                    backspaceEnabled = !isUnlocking && !isLockedOut && !isError && enteredPin.isNotEmpty(),
                    buttonContainerColor = settingsColors.buttonContainer,
                    buttonBorderColor = settingsColors.divider,
                    contentColor = settingsColors.textPrimary,
                    disabledContentColor = settingsColors.textSecondary.copy(alpha = 0.4f),
                    onDigitClick = ::handleDigitPress,
                    onBackspaceClick = ::handleBackspace,
                    keyTestTagPrefix = "keypad_"
                )
            }
        }
    }
}
