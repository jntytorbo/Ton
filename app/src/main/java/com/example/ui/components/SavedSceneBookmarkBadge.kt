package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.example.data.util.HistorySceneLookup
import com.example.data.util.SavedSceneLookup
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon

import android.content.Context
import androidx.compose.ui.graphics.luminance
import com.example.ui.theme.LocalAccentColor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

val LocalSavedSceneLookup = compositionLocalOf { SavedSceneLookup.EMPTY }
val LocalHistorySceneLookup = compositionLocalOf { HistorySceneLookup.EMPTY }
val LocalAccentCardStatusBadges = compositionLocalOf { false }

/**
 * Zero-migration preference holder synced with `startup_prefs_v1` controlling whether
 * Saved and History circular badges on scene cards react to the active Colour accent.
 */
object CardBadgeAccentPreferences {
    private const val PREFS_NAME = "startup_prefs_v1"
    private const val KEY_USE_ACCENT = "card_status_badges_use_accent"

    private val _useAccent = MutableStateFlow(false)
    val useAccent: StateFlow<Boolean> = _useAccent

    @Volatile
    private var hydrated = false

    fun hydrate(context: Context) {
        if (hydrated) return
        synchronized(this) {
            if (hydrated) return
            runCatching {
                val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                _useAccent.value = prefs.getBoolean(KEY_USE_ACCENT, false)
                hydrated = true
            }
        }
    }

    fun setUseAccent(context: Context, enabled: Boolean) {
        _useAccent.value = enabled
        hydrated = true
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_USE_ACCENT, enabled)
                .apply()
        }
    }
}

@Composable
private fun SceneCoverCircleBadge(
    iconRole: AppIconRole,
    contentDescription: String,
    testTag: String,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    val badgeSize = if (compact) 20.dp else 24.dp
    val iconSize = if (compact) 11.dp else 13.dp
    val borderWidth = if (compact) 0.65.dp else 0.75.dp
    val useAccent = LocalAccentCardStatusBadges.current
    val accent = LocalAccentColor.current
    val bgColor = if (useAccent) accent else Color.Black
    val isBrightAccent = useAccent && accent.luminance() > 0.5f
    val borderColor = when {
        isBrightAccent -> Color.Black.copy(alpha = 0.16f)
        useAccent -> Color.White.copy(alpha = 0.28f)
        else -> Color.White.copy(alpha = 0.22f)
    }
    val iconTint = if (isBrightAccent) Color.Black else Color.White

    Box(
        modifier = modifier
            .size(badgeSize)
            .clip(CircleShape)
            .background(bgColor)
            .border(
                width = borderWidth,
                color = borderColor,
                shape = CircleShape
            )
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = appIcon(iconRole, isActive = true),
            contentDescription = contentDescription,
            tint = iconTint,
            modifier = Modifier.size(iconSize)
        )
    }
}

/**
 * Compact top-right circular bookmark badge displayed on scene covers whenever the scene
 * is saved in the user's Vault. Uses physical [AbsoluteAlignment.TopRight] so it remains
 * anchored to the top-right corner regardless of system layout direction.
 */
@Composable
fun BoxScope.SavedSceneBookmarkBadge(
    sceneId: String,
    alphaMultiplier: Float = 1f,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    SceneCoverStatusBadges(
        sceneId = sceneId,
        isSaved = true,
        isWatched = false,
        alphaMultiplier = alphaMultiplier,
        compact = compact,
        modifier = modifier
    )
}

/**
 * Compact top-right circular history badge displayed on scene covers whenever the scene
 * has been watched or played and is present in Watch History.
 */
@Composable
fun BoxScope.HistorySceneBadge(
    sceneId: String,
    alphaMultiplier: Float = 1f,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    SceneCoverStatusBadges(
        sceneId = sceneId,
        isSaved = false,
        isWatched = true,
        alphaMultiplier = alphaMultiplier,
        compact = compact,
        modifier = modifier
    )
}

/**
 * Anchors the Saved (bookmark) and/or Watched (history) circular badges at the physical
 * top-right corner of a scene cover. Always lays out left-to-right so Saved remains
 * pinned at the outer right edge and History sits cleanly to its left regardless of RTL.
 */
@Composable
fun BoxScope.SceneCoverStatusBadges(
    sceneId: String,
    isSaved: Boolean,
    isWatched: Boolean,
    alphaMultiplier: Float = 1f,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    if (!isSaved && !isWatched) return
    val effectiveAlpha = alphaMultiplier.coerceIn(0f, 1f)
    if (effectiveAlpha <= 0.001f) return

    val edgePadding = if (compact) 5.dp else 7.dp
    val badgeSpacing = if (compact) 3.dp else 4.dp

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = modifier
                .align(AbsoluteAlignment.TopRight)
                .zIndex(3f)
                .padding(edgePadding)
                .graphicsLayer { alpha = effectiveAlpha },
            horizontalArrangement = Arrangement.spacedBy(badgeSpacing),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isWatched) {
                SceneCoverCircleBadge(
                    iconRole = AppIconRole.HISTORY,
                    contentDescription = "Watched Scene",
                    testTag = "scene_cover_history_badge_$sceneId",
                    compact = compact
                )
            }
            if (isSaved) {
                SceneCoverCircleBadge(
                    iconRole = AppIconRole.BOOKMARK,
                    contentDescription = "Saved Scene",
                    testTag = "scene_cover_bookmark_badge_$sceneId",
                    compact = compact
                )
            }
        }
    }
}

