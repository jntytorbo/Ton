package com.example.ui.screens.instagram

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.ui.screens.homeShimmerBackground
import com.example.ui.screens.rememberHomeShimmerColors
import com.example.ui.screens.rememberHomeSkeletonWavePhase

/**
 * Skeleton matching the clean (card-free) Instagram Profile layout:
 * 76.dp circular avatar, 3 stat columns, full name + @username + bio lines,
 * capsule tab bar, and a 3-column 4:5 Onlyhaven-style media grid.
 */
@Composable
internal fun InstagramProfileSkeleton(
    modifier: Modifier = Modifier
) {
    val wavePhase = rememberHomeSkeletonWavePhase(active = true)
    val phaseProvider = { wavePhase.value }
    val (baseColor, highlightColor) = rememberHomeShimmerColors()
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .clip(CircleShape)
                        .homeShimmerBackground(phaseProvider, 0, baseColor, highlightColor, isRtl)
                )
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    repeat(3) { idx ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(40.dp)
                                    .height(16.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .homeShimmerBackground(phaseProvider, idx + 1, baseColor, highlightColor, isRtl)
                            )
                            Box(
                                modifier = Modifier
                                    .width(52.dp)
                                    .height(11.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .homeShimmerBackground(phaseProvider, idx + 1, baseColor, highlightColor, isRtl)
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    modifier = Modifier
                        .width(150.dp)
                        .height(16.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .homeShimmerBackground(phaseProvider, 2, baseColor, highlightColor, isRtl)
                )
                Box(
                    modifier = Modifier
                        .width(108.dp)
                        .height(12.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .homeShimmerBackground(phaseProvider, 3, baseColor, highlightColor, isRtl)
                )
                Spacer(modifier = Modifier.height(2.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.92f)
                        .height(12.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .homeShimmerBackground(phaseProvider, 4, baseColor, highlightColor, isRtl)
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.64f)
                        .height(12.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .homeShimmerBackground(phaseProvider, 5, baseColor, highlightColor, isRtl)
                )
            }

            // Flat underline tab bar placeholder matching InstagramProfileScreen
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    repeat(2) { idx ->
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(56.dp)
                                    .height(14.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .homeShimmerBackground(phaseProvider, idx + 3, baseColor, highlightColor, isRtl)
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.5f)
                        .height(3.dp)
                        .homeShimmerBackground(phaseProvider, 3, baseColor, highlightColor, isRtl)
                )
            }
        }

        InstagramGridSkeleton(tileCount = 12)
    }
}

/**
 * Lightweight skeleton matching Instagram feed post cards (avatar + handle + 4:5 media + action row).
 */
@Composable
internal fun InstagramFeedSkeleton(
    cardCount: Int = 2,
    modifier: Modifier = Modifier
) {
    val wavePhase = rememberHomeSkeletonWavePhase(active = true)
    val phaseProvider = { wavePhase.value }
    val (baseColor, highlightColor) = rememberHomeShimmerColors()
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        repeat(cardCount) { idx ->
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .homeShimmerBackground(phaseProvider, idx, baseColor, highlightColor, isRtl)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(
                            modifier = Modifier
                                .width(120.dp)
                                .height(13.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .homeShimmerBackground(phaseProvider, idx + 1, baseColor, highlightColor, isRtl)
                        )
                        Box(
                            modifier = Modifier
                                .width(54.dp)
                                .height(10.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .homeShimmerBackground(phaseProvider, idx + 2, baseColor, highlightColor, isRtl)
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(4f / 5f)
                        .homeShimmerBackground(phaseProvider, idx + 1, baseColor, highlightColor, isRtl)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    repeat(3) { col ->
                        Box(
                            modifier = Modifier
                                .width(42.dp)
                                .height(14.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .homeShimmerBackground(phaseProvider, idx + col + 2, baseColor, highlightColor, isRtl)
                        )
                    }
                }
            }
        }
    }
}

/**
 * 3-column 4:5 media grid skeleton matching CreatorDetailsScreen and Home skeleton wave language.
 */
@Composable
internal fun InstagramGridSkeleton(
    tileCount: Int = 12,
    modifier: Modifier = Modifier
) {
    val wavePhase = rememberHomeSkeletonWavePhase(active = true)
    val phaseProvider = { wavePhase.value }
    val (baseColor, highlightColor) = rememberHomeShimmerColors()
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val rowCount = (tileCount + 2) / 3

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        repeat(rowCount) { rowIdx ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                repeat(3) { colIdx ->
                    val index = rowIdx * 3 + colIdx
                    if (index < tileCount) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(4f / 5f)
                                .clip(RoundedCornerShape(3.dp))
                                .homeShimmerBackground(
                                    phaseProvider = phaseProvider,
                                    staggerIndex = index,
                                    baseColor = baseColor,
                                    highlightColor = highlightColor,
                                    isRtl = isRtl
                                )
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/**
 * Horizontal story circle skeleton row matching the Home skeleton wave language.
 */
@Composable
internal fun InstagramStoriesTraySkeleton(
    count: Int = 6,
    modifier: Modifier = Modifier
) {
    val wavePhase = rememberHomeSkeletonWavePhase(active = true)
    val phaseProvider = { wavePhase.value }
    val (baseColor, highlightColor) = rememberHomeShimmerColors()
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        repeat(count) { idx ->
            Column(
                modifier = Modifier.width(66.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .clip(CircleShape)
                        .homeShimmerBackground(phaseProvider, idx, baseColor, highlightColor, isRtl)
                )
                Box(
                    modifier = Modifier
                        .width(46.dp)
                        .height(10.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .homeShimmerBackground(phaseProvider, idx + 1, baseColor, highlightColor, isRtl)
                )
            }
        }
    }
}
