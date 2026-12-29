package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon

/**
 * Shared fixed-slot elastic PIN indicator dots so sibling circles never shift or jitter
 * while animating fill/stretch states.
 */
@Composable
internal fun PasscodePinDotsRow(
    enteredLength: Int,
    isError: Boolean,
    shakeOffsetDp: Float,
    accentColor: Color,
    errorColor: Color,
    idleBorderColor: Color,
    modifier: Modifier = Modifier,
    pinLength: Int = 4
) {
    val progressCd = stringResource(R.string.passcode_dots_progress, enteredLength.coerceIn(0, pinLength))
    Row(
        modifier = modifier
            .offset(x = shakeOffsetDp.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = progressCd
            },
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in 0 until pinLength) {
            val isFilled = i < enteredLength
            val isActiveNext = i == enteredLength && !isError
            val dotWidth by animateDpAsState(
                targetValue = when {
                    isFilled -> 18.dp
                    isActiveNext -> 15.dp
                    else -> 13.dp
                },
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium
                ),
                label = "PasscodeDotWidth_$i"
            )
            val dotHeight by animateDpAsState(
                targetValue = if (isFilled) 18.dp else 13.dp,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium
                ),
                label = "PasscodeDotHeight_$i"
            )
            val dotColor by animateColorAsState(
                targetValue = when {
                    isError -> errorColor
                    isFilled -> accentColor
                    else -> Color.Transparent
                },
                animationSpec = AppMotion.DefaultColorSpec,
                label = "PasscodeDotColor_$i"
            )
            val dotBorderColor by animateColorAsState(
                targetValue = when {
                    isError -> errorColor
                    isFilled -> accentColor
                    isActiveNext -> accentColor.copy(alpha = 0.65f)
                    else -> idleBorderColor
                },
                animationSpec = AppMotion.DefaultColorSpec,
                label = "PasscodeDotBorder_$i"
            )

            Box(
                modifier = Modifier.size(22.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(width = dotWidth, height = dotHeight)
                        .clip(CircleShape)
                        .background(dotColor)
                        .border(
                            BorderStroke(if (isFilled || isActiveNext) 2.dp else 1.5.dp, dotBorderColor),
                            shape = CircleShape
                        )
                )
            }
        }
    }
}

/**
 * Shared standalone circular numeric keypad used by both [AppLockScreen] and [PasscodeSetupDialog]
 * for consistent visual hierarchy, touch targets, and spring press feedback.
 */
@Composable
internal fun PasscodeNumericKeypad(
    digitEnabled: Boolean,
    backspaceEnabled: Boolean,
    buttonContainerColor: Color,
    buttonBorderColor: Color,
    contentColor: Color,
    disabledContentColor: Color,
    onDigitClick: (String) -> Unit,
    onBackspaceClick: () -> Unit,
    keyTestTagPrefix: String,
    modifier: Modifier = Modifier,
    keySize: Dp = 70.dp
) {
    val rows = remember {
        listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("", "0", "DEL")
        )
    }
    val backspaceCd = stringResource(R.string.passcode_backspace_cd)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        for (row in rows) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(22.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                for (btn in row) {
                    when (btn) {
                        "" -> Spacer(modifier = Modifier.size(keySize))
                        "DEL" -> {
                            PasscodeCircleKey(
                                size = keySize,
                                backgroundColor = if (backspaceEnabled) buttonContainerColor else Color.Transparent,
                                borderColor = if (backspaceEnabled) buttonBorderColor else Color.Transparent,
                                enabled = backspaceEnabled,
                                testTag = "${keyTestTagPrefix}del",
                                onClick = onBackspaceClick
                            ) {
                                Icon(
                                    imageVector = appIcon(AppIconRole.BACKSPACE),
                                    contentDescription = backspaceCd,
                                    tint = if (backspaceEnabled) contentColor else disabledContentColor,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                        else -> {
                            val alpha = if (digitEnabled) 1f else 0.45f
                            PasscodeCircleKey(
                                size = keySize,
                                backgroundColor = buttonContainerColor.copy(alpha = buttonContainerColor.alpha * alpha),
                                borderColor = buttonBorderColor.copy(alpha = buttonBorderColor.alpha * alpha),
                                enabled = digitEnabled,
                                testTag = "${keyTestTagPrefix}$btn",
                                onClick = { onDigitClick(btn) }
                            ) {
                                Text(
                                    text = btn,
                                    style = MaterialTheme.typography.headlineMedium.copy(
                                        fontSize = 25.sp,
                                        platformStyle = PlatformTextStyle(
                                            includeFontPadding = false
                                        ),
                                        lineHeightStyle = LineHeightStyle(
                                            alignment = LineHeightStyle.Alignment.Center,
                                            trim = LineHeightStyle.Trim.Both
                                        )
                                    ),
                                    fontWeight = FontWeight.Medium,
                                    textAlign = TextAlign.Center,
                                    color = contentColor.copy(alpha = alpha)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PasscodeCircleKey(
    size: Dp,
    backgroundColor: Color,
    borderColor: Color,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scaleX by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.90f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "passcode_key_scale_x"
    )
    val scaleY by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.92f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "passcode_key_scale_y"
    )
    val animatedBg by animateColorAsState(
        targetValue = backgroundColor,
        animationSpec = AppMotion.DefaultColorSpec,
        label = "passcode_key_bg"
    )
    val animatedBorder by animateColorAsState(
        targetValue = borderColor,
        animationSpec = AppMotion.DefaultColorSpec,
        label = "passcode_key_border"
    )

    Surface(
        modifier = Modifier
            .size(size)
            .graphicsLayer {
                this.scaleX = scaleX
                this.scaleY = scaleY
            }
            .clip(CircleShape)
            .border(BorderStroke(0.8.dp, animatedBorder), CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .testTag(testTag),
        shape = CircleShape,
        color = animatedBg
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
            content = content
        )
    }
}
