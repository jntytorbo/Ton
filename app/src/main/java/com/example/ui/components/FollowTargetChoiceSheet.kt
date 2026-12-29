package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.example.R
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.LocalBetaTestPrivacy
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import com.example.ui.theme.privacyImageBlur

enum class FollowTargetKind {
    ACTOR,
    STUDIO
}

/**
 * Clean bottom sheet shown when following a StashDB or JAVStash performer or studio,
 * letting the user choose between following only or following and adding a Home catalog.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FollowTargetChoiceSheet(
    name: String,
    kind: FollowTargetKind,
    isJavStash: Boolean,
    imageUrl: String? = null,
    logoBgColor: Color? = null,
    onFollowAndAddCatalog: () -> Unit,
    onFollowOnly: () -> Unit,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    colors: SettingsColors = rememberSettingsColors()
) {
    val accent = LocalAccentColor.current
    val haptic = LocalHapticFeedback.current
    val isBetaTest = LocalBetaTestPrivacy.current
    val context = LocalContext.current

    val sourceLabel = stringResource(
        if (isJavStash) R.string.follow_choice_source_javstash
        else R.string.follow_choice_source_stashdb
    )
    val kindLabel = stringResource(
        if (kind == FollowTargetKind.ACTOR) R.string.follow_choice_kind_actor
        else R.string.follow_choice_kind_studio
    )
    val subtitle = stringResource(R.string.follow_choice_subtitle_fmt, sourceLabel, kindLabel)
    val promptText = stringResource(R.string.follow_choice_prompt, kindLabel.lowercase())

    SettingsModalBottomSheet(
        title = name.ifBlank { kindLabel },
        subtitle = subtitle,
        onDismissRequest = onDismissRequest,
        colors = colors,
        leadingAction = {
            FollowTargetSheetAvatar(
                name = name,
                kind = kind,
                imageUrl = imageUrl,
                logoBgColor = logoBgColor,
                isBetaTest = isBetaTest,
                colors = colors,
                context = context
            )
        },
        modifier = modifier.testTag("follow_target_choice_sheet")
    ) {
        val animatedDismiss = LocalBottomSheetDismiss.current ?: onDismissRequest

        Text(
            text = promptText,
            color = colors.textSecondary,
            fontSize = 13.5.sp,
            lineHeight = 19.sp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
        )

        Spacer(modifier = Modifier.height(14.dp))

        GroupedCard(
            colors = colors,
            contentPadding = PaddingValues(vertical = 4.dp)
        ) {
            val accentIconFg = remember(accent) {
                if (accent.luminance() > 0.55f) Color.Black else Color.White
            }

            FollowChoiceOptionRow(
                title = stringResource(R.string.follow_choice_add_catalog_title),
                subtitle = stringResource(R.string.follow_choice_add_catalog_subtitle),
                iconRole = AppIconRole.SETTINGS_CATALOGUES,
                iconContainerColor = accent,
                iconTint = accentIconFg,
                badgeText = stringResource(R.string.follow_choice_recommended_badge),
                badgeBackground = accent.copy(alpha = 0.14f),
                badgeContentColor = accent,
                colors = colors,
                testTag = "follow_choice_follow_and_catalog",
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onFollowAndAddCatalog()
                    animatedDismiss()
                }
            )

            SettingsDivider(colors = colors)

            FollowChoiceOptionRow(
                title = stringResource(R.string.follow_choice_only_title),
                subtitle = stringResource(R.string.follow_choice_only_subtitle),
                iconRole = AppIconRole.HEART,
                iconContainerColor = colors.sheetButtonContainer,
                iconTint = colors.textPrimary,
                badgeText = null,
                badgeBackground = Color.Transparent,
                badgeContentColor = colors.textSecondary,
                colors = colors,
                testTag = "follow_choice_follow_only",
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onFollowOnly()
                    animatedDismiss()
                }
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Surface(
            onClick = animatedDismiss,
            shape = CircleShape,
            color = colors.sheetButtonContainer,
            contentColor = colors.textPrimary,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("follow_choice_cancel_button")
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.follow_choice_cancel),
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun FollowTargetSheetAvatar(
    name: String,
    kind: FollowTargetKind,
    imageUrl: String?,
    logoBgColor: Color?,
    isBetaTest: Boolean,
    colors: SettingsColors,
    context: android.content.Context
) {
    val cleanUrl = remember(imageUrl) {
        imageUrl?.trim()?.replace("http://", "https://")?.takeIf { it.isNotEmpty() }
    }
    var isImageError by remember(cleanUrl) { mutableStateOf(false) }
    val showImage = cleanUrl != null && !isImageError

    val containerBg = when {
        kind == FollowTargetKind.STUDIO && logoBgColor != null && showImage -> logoBgColor
        else -> colors.sheetButtonContainer
    }
    val borderColor = if (showImage) {
        colors.textPrimary.copy(alpha = 0.14f)
    } else {
        colors.divider.copy(alpha = 0.7f)
    }

    Box(
        modifier = Modifier
            .size(46.dp)
            .clip(CircleShape)
            .background(containerBg)
            .border(1.dp, borderColor, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (showImage) {
            val request = remember(cleanUrl, context) {
                ImageRequest.Builder(context)
                    .data(cleanUrl)
                    .size(184, 184)
                    .precision(Precision.INEXACT)
                    .allowHardware(true)
                    .memoryCacheKey(cleanUrl)
                    .diskCacheKey(cleanUrl)
                    .crossfade(true)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = name,
                contentScale = if (kind == FollowTargetKind.STUDIO) ContentScale.Fit else ContentScale.Crop,
                onError = { isImageError = true },
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (kind == FollowTargetKind.STUDIO) Modifier.padding(6.dp) else Modifier)
                    .privacyImageBlur(isBetaTest)
            )
        } else {
            Icon(
                imageVector = appIcon(
                    if (kind == FollowTargetKind.ACTOR) AppIconRole.ACTOR else AppIconRole.STUDIO
                ),
                contentDescription = name,
                tint = colors.textSecondary,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun FollowChoiceOptionRow(
    title: String,
    subtitle: String,
    iconRole: AppIconRole,
    iconContainerColor: Color,
    iconTint: Color,
    badgeText: String?,
    badgeBackground: Color,
    badgeContentColor: Color,
    colors: SettingsColors,
    testTag: String,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 68.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(testTag)
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(iconContainerColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = appIcon(iconRole),
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp)
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = title,
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (!badgeText.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(badgeBackground)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = badgeText,
                            color = badgeContentColor,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }

            Text(
                text = subtitle,
                color = colors.textSecondary,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Icon(
            imageVector = appIcon(AppIconRole.CHEVRON_FORWARD),
            contentDescription = null,
            tint = colors.textSecondary.copy(alpha = 0.55f),
            modifier = Modifier.size(18.dp)
        )
    }
}
