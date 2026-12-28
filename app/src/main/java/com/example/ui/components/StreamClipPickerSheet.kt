package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.downloads.DownloadStorage
import com.example.ui.MainViewModel
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon

/**
 * Compact 1:1 square thumbnail shared across both Stream Clip Picker and Download Album Clip Picker
 * bottom sheets. Requests lightweight scaled thumbnails (max 160px) and falls back cleanly to a
 * video icon if the hoster does not expose a thumbnail URL.
 */
@Composable
fun ClipThumbnailSquare(
    thumbnailUrl: String?,
    contentDescription: String,
    hosterName: String,
    colors: SettingsColors,
    size: Dp = 48.dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val cleanUrl = thumbnailUrl?.trim().orEmpty()
    var hasFailed by remember(cleanUrl) { mutableStateOf(false) }

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.buttonContainer),
        contentAlignment = Alignment.Center
    ) {
        if (cleanUrl.isNotEmpty() && !hasFailed) {
            val request = remember(cleanUrl, hosterName, context) {
                ImageRequest.Builder(context)
                    .data(cleanUrl)
                    .size(160)
                    .crossfade(true)
                    .apply {
                        when {
                            hosterName.equals("Pixeldrain", ignoreCase = true) ->
                                addHeader("Referer", "https://pixeldrain.com/")
                            hosterName.equals("Bunkr", ignoreCase = true) ->
                                addHeader("Referer", "https://bunkr.cr/")
                            hosterName.equals("Gofile", ignoreCase = true) ->
                                addHeader("Referer", "https://gofile.io/")
                        }
                    }
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                onError = { hasFailed = true },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = appIcon(AppIconRole.VIDEO_LIBRARY),
                contentDescription = contentDescription,
                tint = colors.textSecondary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StreamClipPickerSheet(
    selection: MainViewModel.PendingStreamClipSelection,
    onSelectClip: (MainViewModel.StreamClipCandidate) -> Unit,
    onDismiss: () -> Unit
) {
    val settingsColors = rememberSettingsColors()
    val accent = LocalAccentColor.current

    var pendingChosenClip by remember(selection) { mutableStateOf<MainViewModel.StreamClipCandidate?>(null) }

    UnifiedAnimatedBottomSheet(
        onDismissRequest = {
            val chosen = pendingChosenClip
            pendingChosenClip = null
            if (chosen != null) {
                onSelectClip(chosen)
            } else {
                onDismiss()
            }
        },
        containerColor = settingsColors.sheetBackground,
        contentColor = settingsColors.textPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        scrimColor = Color.Black.copy(alpha = if (settingsColors.isLight) 0.40f else 0.65f),
        dragHandle = { SettingsBottomSheetDragHandle(colors = settingsColors) },
        modifier = Modifier.testTag("stream_clip_picker_sheet")
    ) {
        val animatedDismiss = LocalBottomSheetDismiss.current ?: {
            val chosen = pendingChosenClip
            pendingChosenClip = null
            if (chosen != null) onSelectClip(chosen) else onDismiss()
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(horizontal = SettingsTokens.PageGutter)
                .padding(top = 4.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SettingsBottomSheetHeader(
                title = selection.sceneTitle.ifBlank { "Select Video" },
                subtitle = "${selection.hosterName} • ${selection.clips.size} videos • Tap one to play",
                onClose = {
                    pendingChosenClip = null
                    animatedDismiss()
                },
                colors = settingsColors,
                modifier = Modifier.testTag("stream_clip_picker_header")
            )

            GroupedCard(colors = settingsColors) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .testTag("stream_clip_picker_list")
                ) {
                    itemsIndexed(selection.clips, key = { _, clip -> clip.clipId }) { idx, clip ->
                        if (idx > 0) {
                            SettingsDivider(colors = settingsColors)
                        }
                        StreamClipPickerRow(
                            clip = clip,
                            accent = accent,
                            colors = settingsColors,
                            onClick = {
                                if (pendingChosenClip == null) {
                                    pendingChosenClip = clip
                                    animatedDismiss()
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamClipPickerRow(
    clip: MainViewModel.StreamClipCandidate,
    accent: Color,
    colors: SettingsColors,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = 64.dp)
            .padding(horizontal = SettingsTokens.RowHorizontalPadding, vertical = 10.dp)
            .testTag("stream_clip_row_${clip.index}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ClipThumbnailSquare(
            thumbnailUrl = clip.thumbnailUrl,
            contentDescription = clip.title,
            hosterName = clip.hosterName,
            colors = colors,
            size = 48.dp
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = clip.title,
                color = colors.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            clip.sizeBytes?.takeIf { it > 0L }?.let { bytes ->
                Text(
                    text = DownloadStorage.formatBytes(bytes),
                    color = colors.textSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        Icon(
            imageVector = appIcon(AppIconRole.PLAY, isActive = true),
            contentDescription = "Play ${clip.title}",
            tint = accent,
            modifier = Modifier.size(18.dp)
        )
    }
}
