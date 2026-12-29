package com.example.ui.components

import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.example.R
import com.example.data.util.ActorPhotoFraming
import com.example.network.SupabaseSyncService
import com.example.ui.MainViewModel
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import java.util.Locale
import kotlin.math.abs

enum class UserProfileMediaTarget {
    PROFILE_AVATAR,
    PROFILE_BANNER
}

data class PendingUserProfileMediaEdit(
    val target: UserProfileMediaTarget,
    val imageUrl: String
)

/**
 * Reusable option rows for preview 3-dot bottom sheets to set the currently viewed image
 * as the user's Settings Profile Picture or Settings Profile Banner (background).
 */
@Composable
fun PreviewUserProfileOptionRows(
    viewModel: MainViewModel,
    imageUrl: String,
    colors: SettingsColors,
    onDismissSheet: () -> Unit,
    onLaunchEditor: (PendingUserProfileMediaEdit) -> Unit,
    showLeadingDivider: Boolean = true,
    testTagPrefix: String = "preview"
) {
    val context = LocalContext.current
    val accent = LocalAccentColor.current
    val syncState by viewModel.supabaseSyncState.collectAsStateWithLifecycle()
    val signInRequiredMsg = stringResource(R.string.preview_user_profile_sign_in_required)
    val onlineRequiredMsg = stringResource(R.string.preview_user_media_online_required)

    fun handleSelect(target: UserProfileMediaTarget) {
        val cleanUrl = imageUrl.trim()
        onDismissSheet()
        if (!syncState.isAuthenticated || syncState.userId.isBlank()) {
            Toast.makeText(context, signInRequiredMsg, Toast.LENGTH_SHORT).show()
            return
        }
        if (cleanUrl.isEmpty() || SupabaseSyncService.sanitizeAvatarUrl(cleanUrl) == null) {
            Toast.makeText(context, onlineRequiredMsg, Toast.LENGTH_SHORT).show()
            return
        }
        onLaunchEditor(PendingUserProfileMediaEdit(target = target, imageUrl = cleanUrl))
    }

    if (showLeadingDivider) {
        SettingsDivider(colors = colors)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 60.dp)
            .clickable(role = Role.Button) { handleSelect(UserProfileMediaTarget.PROFILE_AVATAR) }
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("${testTagPrefix}_set_user_profile_option"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = appIcon(AppIconRole.ACTOR),
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp)
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = stringResource(R.string.preview_set_as_user_profile),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )
            Text(
                text = stringResource(R.string.preview_set_as_user_profile_subtitle),
                fontSize = 12.5.sp,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = appIcon(AppIconRole.CHEVRON_FORWARD),
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(16.dp)
        )
    }

    SettingsDivider(colors = colors)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 60.dp)
            .clickable(role = Role.Button) { handleSelect(UserProfileMediaTarget.PROFILE_BANNER) }
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("${testTagPrefix}_set_user_banner_option"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = appIcon(AppIconRole.IMAGE),
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp)
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = stringResource(R.string.preview_set_as_user_banner),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )
            Text(
                text = stringResource(R.string.preview_set_as_user_banner_subtitle),
                fontSize = 12.5.sp,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = appIcon(AppIconRole.CHEVRON_FORWARD),
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(16.dp)
        )
    }
}

/**
 * Clean framing bottom sheet for updating the user's Settings Profile Picture or Banner directly
 * from any image preview screen, preserving the other media slot untouched.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserProfileMediaAdjustSheet(
    viewModel: MainViewModel,
    edit: PendingUserProfileMediaEdit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val accent = LocalAccentColor.current
    val accentFg = remember(accent) { if (accent.luminance() > 0.55f) Color.Black else Color.White }
    val colors = rememberSettingsColors()
    val syncState by viewModel.supabaseSyncState.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var posX by remember(edit.imageUrl, edit.target) { mutableFloatStateOf(50f) }
    var posY by remember(edit.imageUrl, edit.target) { mutableFloatStateOf(50f) }
    var zoom by remember(edit.imageUrl, edit.target) { mutableFloatStateOf(1.0f) }
    var resetRotationTarget by remember { mutableFloatStateOf(0f) }
    val resetRotation by animateFloatAsState(
        targetValue = resetRotationTarget,
        animationSpec = AppMotion.DefaultFloatSpec,
        label = "user_media_reset_spin"
    )

    val safePosX = posX.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: 50f
    val safePosY = posY.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: 50f
    val safeZoom = zoom.takeIf { it.isFinite() }?.coerceIn(1f, 3f) ?: 1f
    val isDefault = abs(safePosX - 50f) < 0.1f && abs(safePosY - 50f) < 0.1f && abs(safeZoom - 1f) < 0.01f

    val isBanner = edit.target == UserProfileMediaTarget.PROFILE_BANNER
    val headerTitle = stringResource(
        if (isBanner) R.string.preview_set_as_user_banner else R.string.preview_set_as_user_profile
    )
    val headerSubtitle = stringResource(
        if (isBanner) R.string.preview_user_media_adjust_banner_subtitle
        else R.string.preview_user_media_adjust_profile_subtitle
    )
    val saveLabel = stringResource(
        if (isBanner) R.string.preview_user_banner_save else R.string.preview_user_profile_save
    )
    val updatedToast = stringResource(
        if (isBanner) R.string.preview_user_banner_updated_toast else R.string.preview_user_profile_updated_toast
    )
    val displayUsername = remember(syncState.username, syncState.email) {
        syncState.username.ifBlank { syncState.email.substringBefore('@') }.ifBlank { "Account" }
    }

    SettingsModalBottomSheet(
        title = "",
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        colors = colors,
        showHeader = false,
        showCloseButton = false,
        modifier = Modifier.testTag("user_profile_media_adjust_sheet")
    ) {
        val animatedDismiss = LocalBottomSheetDismiss.current ?: onDismiss
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SettingsCircleIconButton(
                    icon = appIcon(AppIconRole.BACK),
                    contentDescription = "Back",
                    onClick = animatedDismiss,
                    colors = colors
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = headerTitle,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = headerSubtitle,
                        fontSize = 12.sp,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                SettingsCircleIconButton(
                    icon = appIcon(AppIconRole.REFRESH),
                    contentDescription = "Reset framing",
                    onClick = {
                        resetRotationTarget += 360f
                        posX = 50f
                        posY = 50f
                        zoom = 1f
                    },
                    colors = colors,
                    modifier = Modifier.graphicsLayer { rotationZ = resetRotation }
                )
            }

            if (isBanner) {
                AccountProfileBannerCard(
                    username = displayUsername,
                    avatarUrl = syncState.avatarUrl,
                    avatarPosX = syncState.avatarPosX,
                    avatarPosY = syncState.avatarPosY,
                    avatarZoom = syncState.avatarZoom,
                    backgroundUrl = edit.imageUrl,
                    backgroundPosX = safePosX,
                    backgroundPosY = safePosY,
                    backgroundZoom = safeZoom,
                    showEditButton = false,
                    colors = colors
                )
            } else {
                val biasX = (safePosX - 50f) / 50f
                val biasY = (safePosY - 50f) / 50f
                val previewRequest = remember(edit.imageUrl, context) {
                    ImageRequest.Builder(context)
                        .data(edit.imageUrl)
                        .precision(Precision.INEXACT)
                        .crossfade(false)
                        .build()
                }
                Box(
                    modifier = Modifier
                        .size(164.dp)
                        .shadow(10.dp, CircleShape)
                        .clip(CircleShape)
                        .background(colors.cardContainer)
                        .border(2.5.dp, accent, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = previewRequest,
                        contentDescription = headerTitle,
                        contentScale = ContentScale.Crop,
                        alignment = BiasAlignment(biasX, biasY),
                        modifier = Modifier
                            .fillMaxSize()
                            .applyActorZoomAndPan(safeZoom, biasX, biasY)
                    )
                }
            }

            val badgeBg by animateColorAsState(
                targetValue = if (isDefault) colors.buttonContainer else accent.copy(alpha = 0.14f),
                animationSpec = AppMotion.DefaultColorSpec,
                label = "user_media_badge_bg"
            )
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(badgeBg)
                    .padding(horizontal = 12.dp, vertical = 5.dp)
            ) {
                Text(
                    text = String.format(
                        Locale.US,
                        "X %d%%  •  Y %d%%  •  %.1fx",
                        safePosX.toInt(),
                        safePosY.toInt(),
                        safeZoom
                    ),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isDefault) colors.textSecondary else accent
                )
            }

            GroupedCard(colors = colors) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    UserFramingSliderRow(
                        label = "Horizontal (X)",
                        valueText = "${safePosX.toInt()}%",
                        value = safePosX,
                        valueRange = 0f..100f,
                        onValueChange = { posX = it },
                        colors = colors
                    )
                    UserFramingSliderRow(
                        label = "Vertical (Y)",
                        valueText = "${safePosY.toInt()}%",
                        value = safePosY,
                        valueRange = 0f..100f,
                        onValueChange = { posY = it },
                        colors = colors
                    )
                    UserFramingSliderRow(
                        label = "Zoom",
                        valueText = String.format(Locale.US, "%.2fx", safeZoom),
                        value = safeZoom,
                        valueRange = 1f..3f,
                        onValueChange = { zoom = it },
                        colors = colors
                    )
                }
            }

            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (isBanner) {
                        viewModel.updateSupabaseProfileMedia(
                            rawAvatarUrl = syncState.avatarUrl,
                            avatarPosX = syncState.avatarPosX,
                            avatarPosY = syncState.avatarPosY,
                            avatarZoom = syncState.avatarZoom,
                            rawBackgroundUrl = edit.imageUrl,
                            backgroundPosX = safePosX,
                            backgroundPosY = safePosY,
                            backgroundZoom = safeZoom
                        )
                    } else {
                        viewModel.updateSupabaseProfileMedia(
                            rawAvatarUrl = edit.imageUrl,
                            avatarPosX = safePosX,
                            avatarPosY = safePosY,
                            avatarZoom = safeZoom,
                            rawBackgroundUrl = syncState.backgroundUrl,
                            backgroundPosX = syncState.backgroundPosX,
                            backgroundPosY = syncState.backgroundPosY,
                            backgroundZoom = syncState.backgroundZoom
                        )
                    }
                    Toast.makeText(context, updatedToast, Toast.LENGTH_SHORT).show()
                    animatedDismiss()
                },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accent,
                    contentColor = accentFg
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .height(50.dp)
                    .testTag("user_profile_media_save_button")
            ) {
                Icon(
                    imageVector = appIcon(AppIconRole.CHECK_CIRCLE, isActive = true),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = saveLabel,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun UserFramingSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    colors: SettingsColors
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary
            )
            Text(
                text = valueText,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textSecondary
            )
        }
        SleekSlimSlider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange
        )
    }
}
