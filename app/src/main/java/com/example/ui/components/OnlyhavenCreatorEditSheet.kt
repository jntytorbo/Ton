package com.example.ui.components

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.example.R
import com.example.data.util.ActorPhotoFraming
import com.example.network.OnlyhavenCreator
import com.example.ui.theme.GoonyScrims
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.LocalBetaTestPrivacy
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import com.example.ui.theme.privacyImageBlur
import java.util.Locale

private enum class CreatorEditSheetStep {
    DETAILS,
    ADJUST_PHOTO
}

/**
 * Clean bottom sheet for editing an Onlyhaven/Pawchive creator's display name, profile URL,
 * and avatar framing (using the exact same Adjust Photo X/Y/Z sliders as performers).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditOnlyhavenCreatorSheet(
    creator: OnlyhavenCreator,
    onSave: (OnlyhavenCreator) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val accent = LocalAccentColor.current
    val isBetaTest = LocalBetaTestPrivacy.current
    val colors = rememberSettingsColors()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var step by remember(creator.id, creator.service) { mutableStateOf(CreatorEditSheetStep.DETAILS) }
    var editedName by remember(creator.id, creator.service) {
        mutableStateOf(creator.displayName.ifBlank { creator.name })
    }
    var editedProfileUrl by remember(creator.id, creator.service) {
        mutableStateOf(creator.profileUrl)
    }
    var posX by remember(creator.id, creator.service) { mutableFloatStateOf(creator.avatarPosX) }
    var posY by remember(creator.id, creator.service) { mutableFloatStateOf(creator.avatarPosY) }
    var zoom by remember(creator.id, creator.service) { mutableFloatStateOf(creator.avatarZoom) }
    var nameError by remember { mutableStateOf<String?>(null) }
    var urlError by remember { mutableStateOf<String?>(null) }

    val nameEmptyError = stringResource(R.string.creator_edit_name_empty_error)
    val urlInvalidError = stringResource(R.string.creator_edit_url_invalid_error)
    val savedToast = stringResource(R.string.creator_edit_saved_toast)

    SettingsModalBottomSheet(
        title = if (step == CreatorEditSheetStep.DETAILS) stringResource(R.string.creator_edit_title) else "",
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        colors = colors,
        showHeader = step == CreatorEditSheetStep.DETAILS,
        showCloseButton = step == CreatorEditSheetStep.DETAILS,
        modifier = Modifier.testTag("edit_creator_sheet")
    ) {
        val animatedDismiss = LocalBottomSheetDismiss.current ?: onDismiss

        AnimatedContent(
            targetState = step == CreatorEditSheetStep.ADJUST_PHOTO,
            transitionSpec = AppMotion.horizontalBoolStateTransitionSpec(),
            label = "creator_edit_sheet_step"
        ) { isAdjustPhoto ->
            if (!isAdjustPhoto) {
                val safePosX = posX.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: ActorPhotoFraming.DEFAULT_POS_X
                val safePosY = posY.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: ActorPhotoFraming.DEFAULT_POS_Y
                val safeZoom = zoom.takeIf { it.isFinite() }?.coerceIn(1f, 3f) ?: ActorPhotoFraming.DEFAULT_ZOOM
                val biasX = (safePosX - 50f) / 50f
                val biasY = (safePosY - 50f) / 50f
                val accentFg = remember(accent) { if (accent.luminance() > 0.55f) Color.Black else Color.White }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // Live Avatar Preview + Adjust Photo trigger
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(92.dp)
                                .clip(CircleShape)
                                .background(colors.buttonContainer)
                                .border(2.dp, accent, CircleShape)
                                .clickable(
                                    enabled = creator.avatarUrl.isNotBlank(),
                                    role = Role.Button,
                                    onClick = { step = CreatorEditSheetStep.ADJUST_PHOTO }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (creator.avatarUrl.isNotBlank()) {
                                val avatarRequest = remember(creator.avatarUrl, context) {
                                    ImageRequest.Builder(context)
                                        .data(creator.avatarUrl)
                                        .size(320, 320)
                                        .precision(Precision.INEXACT)
                                        .allowHardware(true)
                                        .build()
                                }
                                AsyncImage(
                                    model = avatarRequest,
                                    contentDescription = editedName,
                                    contentScale = ContentScale.Crop,
                                    alignment = BiasAlignment(biasX, biasY),
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .privacyImageBlur(isBetaTest)
                                        .applyActorZoomAndPan(safeZoom, biasX, biasY)
                                )
                            } else {
                                Text(
                                    text = editedName.ifBlank { "CR" }.take(2).uppercase(Locale.US),
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = accent
                                )
                            }
                        }

                        if (creator.avatarUrl.isNotBlank()) {
                            Surface(
                                onClick = { step = CreatorEditSheetStep.ADJUST_PHOTO },
                                shape = CircleShape,
                                color = colors.buttonContainer,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("edit_creator_adjust_photo_button")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = appIcon(AppIconRole.EDIT),
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.creator_edit_adjust_photo),
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.textPrimary
                                    )
                                }
                            }
                        }
                    }

                    // Fields Card
                    GroupedCard(
                        colors = colors,
                        contentPadding = PaddingValues(14.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OutlinedTextField(
                                value = editedName,
                                onValueChange = {
                                    editedName = it
                                    nameError = null
                                },
                                label = { Text(stringResource(R.string.creator_edit_name_label)) },
                                singleLine = true,
                                isError = nameError != null,
                                supportingText = nameError?.let { msg -> { Text(msg) } },
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = accent,
                                    focusedLabelColor = accent,
                                    cursorColor = accent,
                                    unfocusedBorderColor = colors.divider,
                                    focusedTextColor = colors.textPrimary,
                                    unfocusedTextColor = colors.textPrimary
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("edit_creator_name_input")
                            )

                            OutlinedTextField(
                                value = editedProfileUrl,
                                onValueChange = {
                                    editedProfileUrl = it
                                    urlError = null
                                },
                                label = { Text(stringResource(R.string.creator_edit_profile_url_label)) },
                                singleLine = true,
                                isError = urlError != null,
                                supportingText = urlError?.let { msg -> { Text(msg) } },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                trailingIcon = if (editedProfileUrl.isNotEmpty()) {
                                    {
                                        IconButton(
                                            onClick = {
                                                editedProfileUrl = ""
                                                urlError = null
                                            }
                                        ) {
                                            Icon(
                                                imageVector = appIcon(AppIconRole.CLOSE),
                                                contentDescription = "Clear URL",
                                                tint = colors.textSecondary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                } else null,
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = accent,
                                    focusedLabelColor = accent,
                                    cursorColor = accent,
                                    unfocusedBorderColor = colors.divider,
                                    focusedTextColor = colors.textPrimary,
                                    unfocusedTextColor = colors.textPrimary
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("edit_creator_profile_url_input")
                            )
                        }
                    }

                    // Primary Save Button
                    Button(
                        onClick = {
                            val cleanName = editedName.trim()
                            val cleanUrl = editedProfileUrl.trim()
                            if (cleanName.isEmpty()) {
                                nameError = nameEmptyError
                                return@Button
                            }
                            if (cleanUrl.isNotEmpty() &&
                                !cleanUrl.startsWith("http://", ignoreCase = true) &&
                                !cleanUrl.startsWith("https://", ignoreCase = true)
                            ) {
                                urlError = urlInvalidError
                                return@Button
                            }
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onSave(
                                creator.copy(
                                    displayName = cleanName,
                                    profileUrl = cleanUrl,
                                    avatarPosX = safePosX,
                                    avatarPosY = safePosY,
                                    avatarZoom = safeZoom
                                )
                            )
                            Toast.makeText(context, savedToast, Toast.LENGTH_SHORT).show()
                            animatedDismiss()
                        },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = accent,
                            contentColor = accentFg
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("edit_creator_save_button")
                    ) {
                        Text(
                            text = stringResource(R.string.creator_edit_save),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Surface(
                        onClick = animatedDismiss,
                        shape = CircleShape,
                        color = colors.buttonContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("edit_creator_cancel_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = stringResource(R.string.follow_choice_cancel),
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary
                            )
                        }
                    }
                }
            } else {
                CreatorPhotoAdjustContent(
                    creatorName = editedName.ifBlank { creator.name },
                    imageUrl = creator.avatarUrl,
                    initialPosX = posX,
                    initialPosY = posY,
                    initialZoom = zoom,
                    saveButtonLabel = stringResource(R.string.creator_edit_save),
                    colors = colors,
                    onBack = { step = CreatorEditSheetStep.DETAILS },
                    onConfirm = { newX, newY, newZoom ->
                        posX = newX
                        posY = newY
                        zoom = newZoom
                        step = CreatorEditSheetStep.DETAILS
                    }
                )
            }
        }
    }
}

/**
 * Standalone bottom sheet opened from Onlyhaven/Pawchive Preview when choosing
 * "Use as Profile Photo" for a previewed image.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreatorPhotoAdjustSheet(
    creator: OnlyhavenCreator,
    imageUrl: String,
    onSave: (OnlyhavenCreator) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val colors = rememberSettingsColors()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val toastMsg = stringResource(R.string.creator_avatar_updated_toast)

    SettingsModalBottomSheet(
        title = "",
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        colors = colors,
        showHeader = false,
        showCloseButton = false,
        modifier = Modifier.testTag("creator_photo_adjust_sheet")
    ) {
        val animatedDismiss = LocalBottomSheetDismiss.current ?: onDismiss
        CreatorPhotoAdjustContent(
            creatorName = creator.displayName.ifBlank { creator.name }.ifBlank { "Creator" },
            imageUrl = imageUrl,
            initialPosX = ActorPhotoFraming.DEFAULT_POS_X,
            initialPosY = ActorPhotoFraming.DEFAULT_POS_Y,
            initialZoom = ActorPhotoFraming.DEFAULT_ZOOM,
            saveButtonLabel = stringResource(R.string.creator_adjust_photo_save),
            colors = colors,
            onBack = animatedDismiss,
            onConfirm = { newX, newY, newZoom ->
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onSave(
                    creator.copy(
                        avatarUrl = imageUrl.trim(),
                        avatarPosX = newX,
                        avatarPosY = newY,
                        avatarZoom = newZoom
                    )
                )
                Toast.makeText(context, toastMsg, Toast.LENGTH_SHORT).show()
                animatedDismiss()
            }
        )
    }
}

/**
 * Shared Adjust Photo UI matching [ActorDetailsDialog]'s exact circular preview, status badge,
 * and X / Y / Z [SleekSlimSlider] controls.
 */
@Composable
fun CreatorPhotoAdjustContent(
    creatorName: String,
    imageUrl: String,
    initialPosX: Float,
    initialPosY: Float,
    initialZoom: Float,
    saveButtonLabel: String,
    colors: SettingsColors,
    onBack: () -> Unit,
    onConfirm: (posX: Float, posY: Float, zoom: Float) -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val accent = LocalAccentColor.current
    val isBetaTest = LocalBetaTestPrivacy.current
    val accentFg = remember(accent) { if (accent.luminance() > 0.55f) Color.Black else Color.White }

    var posX by remember(imageUrl) { mutableFloatStateOf(initialPosX) }
    var posY by remember(imageUrl) { mutableFloatStateOf(initialPosY) }
    var zoom by remember(imageUrl) { mutableFloatStateOf(initialZoom) }
    var resetRotationTarget by remember { mutableFloatStateOf(0f) }
    val resetRotation by animateFloatAsState(
        targetValue = resetRotationTarget,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 320f),
        label = "creator_adjust_reset_rotation"
    )

    val isModified = posX != ActorPhotoFraming.DEFAULT_POS_X ||
        posY != ActorPhotoFraming.DEFAULT_POS_Y ||
        zoom != ActorPhotoFraming.DEFAULT_ZOOM

    var isOriginalLoading by remember(imageUrl) { mutableStateOf(imageUrl.isNotBlank()) }
    var isOriginalError by remember(imageUrl) { mutableStateOf(false) }

    val circleBorderColor by animateColorAsState(
        targetValue = when {
            isOriginalError -> colors.danger
            isModified -> accent
            else -> colors.divider
        },
        animationSpec = AppMotion.DefaultColorSpec,
        label = "creator_adjust_ring_color"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        SettingsBottomSheetHeader(
            title = stringResource(R.string.creator_edit_adjust_photo),
            subtitle = creatorName.ifBlank { stringResource(R.string.creator_adjust_photo_subtitle) },
            leadingAction = {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(colors.buttonContainer)
                        .clickable(role = Role.Button, onClick = onBack)
                        .testTag("creator_adjust_photo_back_button")
                ) {
                    Icon(
                        imageVector = appIcon(AppIconRole.BACK),
                        contentDescription = "Back",
                        tint = colors.textPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            },
            trailingAction = {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            if (isModified) accent.copy(alpha = 0.14f) else colors.buttonContainer
                        )
                        .clickable(
                            role = Role.Button,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                resetRotationTarget -= 360f
                                posX = ActorPhotoFraming.DEFAULT_POS_X
                                posY = ActorPhotoFraming.DEFAULT_POS_Y
                                zoom = ActorPhotoFraming.DEFAULT_ZOOM
                            }
                        )
                        .testTag("creator_adjust_photo_reset_button")
                ) {
                    Icon(
                        imageVector = appIcon(AppIconRole.RESET),
                        contentDescription = "Reset",
                        tint = if (isModified) accent else colors.textSecondary,
                        modifier = Modifier
                            .size(18.dp)
                            .graphicsLayer { rotationZ = resetRotation }
                    )
                }
            },
            showCloseButton = false,
            colors = colors
        )

        val safePosX = posX.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: ActorPhotoFraming.DEFAULT_POS_X
        val safePosY = posY.takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: ActorPhotoFraming.DEFAULT_POS_Y
        val safeZoom = zoom.takeIf { it.isFinite() }?.coerceIn(1f, 3f) ?: ActorPhotoFraming.DEFAULT_ZOOM
        val biasX = (safePosX - 50f) / 50f
        val biasY = (safePosY - 50f) / 50f

        // Big Circular Preview
        Box(
            modifier = Modifier
                .size(164.dp)
                .shadow(3.dp, CircleShape)
                .clip(CircleShape)
                .background(colors.cardContainer),
            contentAlignment = Alignment.Center
        ) {
            if (imageUrl.isNotBlank()) {
                val previewRequest = remember(imageUrl, context) {
                    ImageRequest.Builder(context)
                        .data(imageUrl)
                        .size(1024, 1024)
                        .precision(Precision.INEXACT)
                        .allowHardware(true)
                        .build()
                }
                AsyncImage(
                    model = previewRequest,
                    contentDescription = creatorName,
                    contentScale = ContentScale.Crop,
                    alignment = BiasAlignment(biasX, biasY),
                    onLoading = {
                        isOriginalLoading = true
                        isOriginalError = false
                    },
                    onSuccess = {
                        isOriginalLoading = false
                        isOriginalError = false
                    },
                    onError = {
                        isOriginalLoading = false
                        isOriginalError = true
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .privacyImageBlur(isBetaTest)
                        .applyActorZoomAndPan(safeZoom, biasX, biasY)
                )
                if (isOriginalLoading && !isOriginalError) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.cardContainer.copy(alpha = 0.55f)),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            color = accent,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                } else if (isOriginalError) {
                    Icon(
                        imageVector = appIcon(AppIconRole.ACTOR),
                        contentDescription = creatorName,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(56.dp)
                    )
                }
                if (isBetaTest) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(GoonyScrims.Privacy)
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(2.5.dp, circleBorderColor, CircleShape)
            )
        }

        if (imageUrl.isNotBlank()) {
            val statusText = when {
                isOriginalError -> stringResource(R.string.adjust_photo_original_unavailable)
                isOriginalLoading -> stringResource(R.string.adjust_photo_loading_original)
                else -> stringResource(R.string.adjust_photo_full_hd_badge)
            }
            val statusColor = when {
                isOriginalError -> colors.danger
                isOriginalLoading -> colors.textSecondary
                else -> accent
            }
            Surface(
                shape = CircleShape,
                color = statusColor.copy(alpha = 0.12f)
            ) {
                Text(
                    text = statusText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = statusColor,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }
        }

        // X / Y / Z Sliders inside GroupedCard (exact match to ActorDetailsDialog)
        GroupedCard(
            colors = colors,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "X",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        modifier = Modifier.width(16.dp)
                    )
                    SleekSlimSlider(
                        value = posX,
                        onValueChange = { posX = it },
                        valueRange = 0f..100f,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${posX.toInt()}%",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        textAlign = TextAlign.End,
                        modifier = Modifier.width(38.dp)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Y",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        modifier = Modifier.width(16.dp)
                    )
                    SleekSlimSlider(
                        value = posY,
                        onValueChange = { posY = it },
                        valueRange = 0f..100f,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${posY.toInt()}%",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        textAlign = TextAlign.End,
                        modifier = Modifier.width(38.dp)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Z",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        modifier = Modifier.width(16.dp)
                    )
                    SleekSlimSlider(
                        value = zoom,
                        onValueChange = { zoom = it },
                        valueRange = 1.0f..3.0f,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = String.format(Locale.US, "%.1fx", zoom),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        textAlign = TextAlign.End,
                        modifier = Modifier.width(38.dp)
                    )
                }
            }
        }

        Button(
            onClick = { onConfirm(safePosX, safePosY, safeZoom) },
            enabled = imageUrl.isNotBlank() && !isOriginalError,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = accent,
                contentColor = accentFg
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .testTag("creator_adjust_photo_save_button")
        ) {
            Text(
                text = saveButtonLabel,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
