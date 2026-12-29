package com.example.ui.components

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.network.OnlyhavenCreator
import com.example.network.OnlyhavenMediaItem
import com.example.ui.MainViewModel
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.LocalShowHeaderIconCircles
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import kotlinx.coroutines.launch
import java.text.BreakIterator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val OnlyhavenPostDateFormatter: ThreadLocal<SimpleDateFormat> = ThreadLocal.withInitial {
    SimpleDateFormat("MMM d, yyyy", Locale.US)
}

private fun formatOnlyhavenPostDate(publishedAtMillis: Long): String {
    if (publishedAtMillis <= 0L) return ""
    val normalizedMillis = if (publishedAtMillis < 100_000_000_000L) {
        publishedAtMillis * 1000L
    } else {
        publishedAtMillis
    }
    return try {
        OnlyhavenPostDateFormatter.get()?.format(Date(normalizedMillis)).orEmpty()
    } catch (_: Exception) {
        ""
    }
}

/**
 * Returns all valid grapheme cluster boundary indices in [text] (never splitting emojis / surrogate pairs).
 */
private fun collectGraphemeBoundaries(text: String): List<Int> {
    val boundaries = ArrayList<Int>()
    val iterator = BreakIterator.getCharacterInstance(Locale.US)
    iterator.setText(text)
    var index = iterator.first()
    while (index != BreakIterator.DONE) {
        boundaries.add(index)
        index = iterator.next()
    }
    return boundaries
}

/**
 * Unified, gallery-grade edge-to-edge immersive preview overlay for Onlyhaven media items.
 * - Video playback hides post description and date cleanly.
 * - Image opening skips low-res thumbnails and renders only a smooth white circular spinner.
 * - Image caption preserves its exact layer-free shadowed style with grapheme-safe 2-line truncation
 *   and displays the post date formatted as "Nov 24, 2026" underneath (even when caption is absent).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnlyhavenPreviewOverlay(
    parentPost: OnlyhavenMediaItem?,
    creator: OnlyhavenCreator,
    initialIndex: Int = 0,
    onDismiss: () -> Unit,
    viewModel: MainViewModel,
    onCreatorClick: ((OnlyhavenCreator) -> Unit)? = null
) {
    val isPawchiveSource = remember(parentPost?.thumbnailUrl, parentPost?.originalUrl, creator.service, creator.profileUrl, creator.avatarUrl) {
        com.example.network.PawchiveScraper.isPawchiveCreator(creator) ||
            (parentPost != null && com.example.network.PawchiveScraper.isPawchiveMedia(parentPost, creator.service))
    }

    if (isPawchiveSource) {
        PawchiveVerticalPostPreview(
            parentPost = parentPost,
            creator = creator,
            initialIndex = initialIndex,
            onDismiss = onDismiss,
            viewModel = viewModel,
            onCreatorClick = onCreatorClick
        )
        return
    }

    // 1. Reactive StateFlow subscriptions guarantee immediate UI updates on save/unsave & avatar edit
    val savedPostKeys by viewModel.savedPostKeys.collectAsStateWithLifecycle()
    val savedCreators by viewModel.savedOnlyhavenCreators.collectAsStateWithLifecycle()
    val showHeaderCircles = LocalShowHeaderIconCircles.current
    val settingsColors = rememberSettingsColors()
    val accent = LocalAccentColor.current
    val effectiveCreator = remember(savedCreators, creator) {
        val key = "${creator.service.trim().lowercase(Locale.US)}_${creator.id.trim().lowercase(Locale.US)}"
        savedCreators.firstOrNull {
            "${it.service.trim().lowercase(Locale.US)}_${it.id.trim().lowercase(Locale.US)}" == key
        } ?: creator
    }

    var retainedPost by remember { mutableStateOf(parentPost) }
    val parentIdentityKey = remember(parentPost?.id, parentPost?.postId, parentPost?.sha256) {
        parentPost?.let { "${it.id}|${it.postId}|${it.sha256}" }
    }
    LaunchedEffect(parentIdentityKey) {
        if (parentPost != null) {
            retainedPost = parentPost
        }
    }
    val activePost = parentPost ?: retainedPost

    var resolvedPostOverride by remember(activePost?.id, activePost?.postId, activePost?.sha256) {
        mutableStateOf<OnlyhavenMediaItem?>(null)
    }

    LaunchedEffect(parentPost?.id, parentPost?.postId, parentPost?.sha256, creator.service, creator.id) {
        val target = parentPost ?: return@LaunchedEffect
        if (com.example.network.PawchiveScraper.needsPostDetailResolution(target, creator.service)) {
            val fullPost = com.example.network.PawchiveScraper.resolveFullPostMedia(
                service = creator.service,
                creatorId = creator.id,
                postId = target.postId.ifEmpty { target.id },
                fallback = target
            )
            if (fullPost != null) {
                resolvedPostOverride = fullPost
                viewModel.refreshSavedOnlyhavenPostIfPresent(fullPost, creator)
            }
        }
    }

    AnimatedVisibility(
        visible = parentPost != null,
        enter = AppMotion.secondaryOverlaySlideIn(),
        exit = AppMotion.secondaryOverlaySlideOut()
    ) {
        DisposableEffect(Unit) {
            onDispose {
                if (parentPost == null) {
                    retainedPost = null
                }
            }
        }
        val effectivePost = resolvedPostOverride ?: activePost
        effectivePost?.let { post ->
            val postStateKey = remember(post.id, post.postId, post.sha256) {
                "${post.id}|${post.postId}|${post.sha256}"
            }
            val postAttachments = remember(postStateKey, post.postAttachments) {
                post.postAttachments.ifEmpty { listOf(post) }
            }
            val safeInitialPage = initialIndex.coerceIn(0, (postAttachments.size - 1).coerceAtLeast(0))
            val pagerState = rememberPagerState(
                initialPage = safeInitialPage,
                pageCount = { postAttachments.size }
            )

            val coroutineScope = rememberCoroutineScope()
            // Scoped zoom state keyed to post identity so closing/reopening never gets stuck
            val zoomedPagesState = remember(postStateKey) { mutableStateMapOf<Int, Boolean>() }
            val isCurrentPageZoomed = zoomedPagesState[pagerState.currentPage] == true

            var resetZoomTrigger by remember(postStateKey) { mutableIntStateOf(0) }
            var showControlsOverlay by remember(postStateKey) { mutableStateOf(true) }
            var isCaptionExpanded by remember(postStateKey, pagerState.currentPage) { mutableStateOf(false) }
            var showMoreSheet by remember(postStateKey) { mutableStateOf(false) }
            var adjustPhotoTargetUrl by remember(postStateKey) { mutableStateOf<String?>(null) }
            var pendingUserMediaEdit by remember(postStateKey) { mutableStateOf<PendingUserProfileMediaEdit?>(null) }

            val currentAttachment = postAttachments.getOrNull(pagerState.currentPage) ?: post
            val isCurrentPageVideo = currentAttachment.kind.equals("video", ignoreCase = true)
            val currentImageUrl = remember(currentAttachment.originalUrl, currentAttachment.thumbnailUrl) {
                com.example.network.OnlyhavenScraper.normalizeMediaUrl(currentAttachment.originalUrl)
                    .ifBlank { com.example.network.OnlyhavenScraper.normalizeMediaUrl(currentAttachment.thumbnailUrl) }
            }

            // Two-stage SafeOverlayBackHandler: Reset zoom to 1x first, or dismiss if already 1x
            SafeOverlayBackHandler(enabled = true) {
                if (isCurrentPageZoomed) {
                    resetZoomTrigger++
                } else {
                    onDismiss()
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                // 1. Horizontal Media Pager
                HorizontalPager(
                    state = pagerState,
                    userScrollEnabled = !isCurrentPageZoomed,
                    modifier = Modifier.fillMaxSize()
                ) { page ->
                    val pageItem = postAttachments[page]
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        if (pageItem.kind.equals("video", ignoreCase = true)) {
                            val videoUrl = com.example.network.OnlyhavenScraper.normalizeMediaUrl(pageItem.originalUrl)
                            Miniplayer(
                                videoUrl = videoUrl,
                                title = pageItem.originalFilename.ifEmpty { "Video Preview" },
                                isActiveInPager = (pagerState.settledPage == page && !pagerState.isScrollInProgress),
                                onToggleControls = {
                                    showControlsOverlay = !showControlsOverlay
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            val imgUrl = com.example.network.OnlyhavenScraper.normalizeMediaUrl(pageItem.originalUrl)
                            val fallbackThumb = com.example.network.OnlyhavenScraper.normalizeMediaUrl(pageItem.thumbnailUrl)
                                .takeIf { it.isNotBlank() && it != imgUrl }
                            ZoomableImage(
                                model = imgUrl,
                                thumbnailModel = fallbackThumb,
                                useSimpleWhiteSpinner = true,
                                contentDescription = "Original Quality Image",
                                resetKey = "${page}_${resetZoomTrigger}",
                                onZoomChanged = { zoomed ->
                                    zoomedPagesState[page] = zoomed
                                },
                                onTap = {
                                    showControlsOverlay = !showControlsOverlay
                                },
                                onNavigateNext = if (page < postAttachments.lastIndex) {
                                    {
                                        coroutineScope.launch {
                                            pagerState.animateScrollToPage(
                                                page = (pagerState.currentPage + 1).coerceAtMost(postAttachments.lastIndex),
                                                animationSpec = AppMotion.DefaultFloatSpec
                                            )
                                        }
                                    }
                                } else null,
                                onNavigatePrevious = if (page > 0) {
                                    {
                                        coroutineScope.launch {
                                            pagerState.animateScrollToPage(
                                                page = (pagerState.currentPage - 1).coerceAtLeast(0),
                                                animationSpec = AppMotion.DefaultFloatSpec
                                            )
                                        }
                                    }
                                } else null,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }

                // 2. Top Bar Controls with zIndex(10f) to guarantee clicks are never blocked by pager
                AnimatedVisibility(
                    visible = showControlsOverlay,
                    enter = AppMotion.horizontalOverlayControlEnter(),
                    exit = AppMotion.horizontalOverlayControlExit(),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .zIndex(10f)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Black.copy(alpha = 0.75f),
                                        Color.Black.copy(alpha = 0.40f),
                                        Color.Transparent
                                    )
                                )
                            )
                            .statusBarsPadding()
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        val headerFgColor = if (showHeaderCircles) settingsColors.textPrimary else Color.White
                        val pillBgColor by animateColorAsState(
                            targetValue = if (showHeaderCircles) settingsColors.buttonContainer else Color.Transparent,
                            animationSpec = AppMotion.DefaultColorSpec,
                            label = "onlyhaven_preview_pill_bg"
                        )

                        // Back Button + optional Creator Chip
                        Row(
                            modifier = Modifier.align(Alignment.CenterStart),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            HeaderActionIconButton(
                                onClick = onDismiss,
                                colors = settingsColors,
                                modifier = Modifier.testTag("preview_back_button")
                            ) { iconSize, _ ->
                                Icon(
                                    imageVector = appIcon(AppIconRole.BACK),
                                    contentDescription = "Back",
                                    tint = headerFgColor,
                                    modifier = Modifier.size(iconSize)
                                )
                            }

                            val creatorChipLabel = remember(effectiveCreator.name, effectiveCreator.displayName) {
                                effectiveCreator.displayName.ifBlank { effectiveCreator.name }.let { name ->
                                    if (name.isNotBlank()) "@$name" else ""
                                }
                            }
                            if (onCreatorClick != null && (effectiveCreator.id.isNotBlank() || effectiveCreator.name.isNotBlank()) && creatorChipLabel.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .clickable(role = Role.Button) {
                                            onCreatorClick(effectiveCreator)
                                        }
                                        .testTag("preview_creator_chip"),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .height(SettingsTokens.TopBarButtonSize)
                                            .clip(CircleShape)
                                            .background(pillBgColor)
                                            .padding(horizontal = if (showHeaderCircles) 14.dp else 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Text(
                                            text = creatorChipLabel,
                                            color = headerFgColor,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.widthIn(max = 150.dp)
                                        )
                                        Icon(
                                            imageVector = appIcon(AppIconRole.CHEVRON_FORWARD),
                                            contentDescription = "Open Creator Details",
                                            tint = headerFgColor.copy(alpha = 0.8f),
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Right Action Section: Carousel Page Counter + Heart Save Button + 3-dot Menu
                        val lowerSavedPostKeys = remember(savedPostKeys) {
                            savedPostKeys.map { it.lowercase(Locale.US) }.toSet()
                        }
                        val isSaved = remember(lowerSavedPostKeys, post, currentAttachment, effectiveCreator.service) {
                            val pid = post.postId.ifEmpty { post.id }.trim().lowercase(Locale.US)
                            val curPid = currentAttachment.postId.ifEmpty { currentAttachment.id }.trim().lowercase(Locale.US)
                            val postIdRaw = post.id.trim().lowercase(Locale.US)
                            val curIdRaw = currentAttachment.id.trim().lowercase(Locale.US)
                            val service = effectiveCreator.service.trim().lowercase(Locale.US)
                            val candidates = buildSet {
                                if (service.isNotEmpty()) {
                                    if (pid.isNotEmpty()) add("${service}_$pid")
                                    if (curPid.isNotEmpty()) add("${service}_$curPid")
                                    if (postIdRaw.isNotEmpty()) add("${service}_$postIdRaw")
                                    if (curIdRaw.isNotEmpty()) add("${service}_$curIdRaw")
                                } else {
                                    if (pid.isNotEmpty()) add(pid)
                                    if (curPid.isNotEmpty()) add(curPid)
                                    if (postIdRaw.isNotEmpty()) add(postIdRaw)
                                    if (curIdRaw.isNotEmpty()) add(curIdRaw)
                                }
                            }

                            candidates.any { it in lowerSavedPostKeys } ||
                                viewModel.isPostSaved(post, service) ||
                                viewModel.isPostSaved(currentAttachment, service)
                        }

                        Row(
                            modifier = Modifier.align(Alignment.CenterEnd),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            if (postAttachments.size > 1) {
                                Box(
                                    modifier = Modifier
                                        .height(SettingsTokens.TopBarButtonSize)
                                        .clip(CircleShape)
                                        .background(pillBgColor)
                                        .padding(horizontal = if (showHeaderCircles) 12.dp else 8.dp)
                                        .semantics {
                                            contentDescription = "Item ${pagerState.currentPage + 1} of ${postAttachments.size}"
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "${pagerState.currentPage + 1} / ${postAttachments.size}",
                                        color = headerFgColor,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            OnlyhavenPreviewHeartButton(
                                isSaved = isSaved,
                                showHeaderCircles = showHeaderCircles,
                                colors = settingsColors,
                                onToggleSave = {
                                    viewModel.toggleSaveOnlyhavenPost(
                                        mediaItem = post.copy(postAttachments = postAttachments),
                                        creator = effectiveCreator
                                    )
                                }
                            )

                            if (!isCurrentPageVideo && currentImageUrl.isNotBlank()) {
                                HeaderActionIconButton(
                                    onClick = { showMoreSheet = true },
                                    colors = settingsColors,
                                    modifier = Modifier.testTag("preview_more_button")
                                ) { iconSize, _ ->
                                    Icon(
                                        imageVector = appIcon(AppIconRole.MORE_VERT),
                                        contentDescription = "Image Options",
                                        tint = headerFgColor,
                                        modifier = Modifier.size(iconSize)
                                    )
                                }
                            }
                        }
                    }
                }

                // 3. Layer-free, Shadowed Description & Date at Bottom (IMAGES ONLY; hidden on video playback)
                if (!isCurrentPageVideo) {
                    val caption = remember(currentAttachment.postCaption, post.postCaption) {
                        (currentAttachment.postCaption?.takeIf { it.isNotBlank() } ?: post.postCaption)
                            ?.replace("\r\n", "\n")
                            ?.replace("\r", "\n")
                            ?.trim()
                            .orEmpty()
                    }
                    val formattedDate = remember(currentAttachment.publishedAt, post.publishedAt) {
                        val ts = currentAttachment.publishedAt.takeIf { it > 0L } ?: post.publishedAt
                        formatOnlyhavenPostDate(ts)
                    }

                    if (caption.isNotEmpty() || formattedDate.isNotEmpty()) {
                        val textShadow = remember {
                            Shadow(
                                color = Color.Black.copy(alpha = 0.85f),
                                offset = Offset(0f, 1.5f),
                                blurRadius = 5f
                            )
                        }
                        val captionStyle = remember(textShadow) {
                            TextStyle(
                                color = Color.White,
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.Medium,
                                shadow = textShadow
                            )
                        }
                        val dateStyle = remember(textShadow) {
                            TextStyle(
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                fontWeight = FontWeight.Normal,
                                shadow = textShadow
                            )
                        }
                        val textMeasurer = rememberTextMeasurer()

                        AnimatedVisibility(
                            visible = showControlsOverlay && !isCurrentPageZoomed,
                            enter = AppMotion.horizontalOverlayControlEnter(),
                            exit = AppMotion.horizontalOverlayControlExit(),
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .zIndex(10f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                Color.Transparent,
                                                Color.Black.copy(alpha = 0.38f),
                                                Color.Black.copy(alpha = 0.72f)
                                            )
                                        )
                                    )
                                    .navigationBarsPadding()
                                    .padding(start = 20.dp, end = 20.dp, top = 32.dp, bottom = 22.dp)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .animateContentSize(
                                            animationSpec = AppMotion.DefaultIntSizeSpec
                                        ),
                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                if (caption.isNotEmpty()) {
                                    BoxWithConstraints(
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        val maxWidthPx = constraints.maxWidth.coerceAtLeast(1)

                                        val truncationState = remember(caption, maxWidthPx, captionStyle) {
                                            fun buildCollapsed(prefix: String): AnnotatedString = buildAnnotatedString {
                                                withStyle(
                                                    SpanStyle(
                                                        color = Color.White,
                                                        fontWeight = FontWeight.Medium,
                                                        shadow = textShadow
                                                    )
                                                ) {
                                                    append(prefix)
                                                    append("... ")
                                                }
                                                withStyle(
                                                    SpanStyle(
                                                        color = Color.White.copy(alpha = 0.78f),
                                                        fontWeight = FontWeight.Bold,
                                                        shadow = textShadow
                                                    )
                                                ) {
                                                    append("See More...")
                                                }
                                            }

                                            val fullLayout = textMeasurer.measure(
                                                text = AnnotatedString(caption),
                                                style = captionStyle,
                                                maxLines = 2,
                                                overflow = TextOverflow.Clip,
                                                constraints = Constraints(maxWidth = maxWidthPx)
                                            )

                                            val overflows = fullLayout.hasVisualOverflow ||
                                                (fullLayout.lineCount == 2 && fullLayout.getLineEnd(1, visibleEnd = true) < caption.length)

                                            if (!overflows) {
                                                Pair(false, AnnotatedString(caption))
                                            } else {
                                                // Flatten newlines only for the collapsed 2-line preview so blank lines never hide "See More..."
                                                val compactCaption = caption.replace(Regex("\\s*\\n+\\s*"), " ").trim()
                                                val boundaries = collectGraphemeBoundaries(compactCaption)

                                                var low = 1
                                                var high = (boundaries.size - 1).coerceAtLeast(1)
                                                var bestEndIndex = boundaries.getOrElse(1) { 1 }.coerceAtMost(compactCaption.length)

                                                while (low <= high) {
                                                    val mid = (low + high) ushr 1
                                                    val endIdx = boundaries[mid]
                                                    val candidatePrefix = compactCaption.substring(0, endIdx).trimEnd()
                                                    val candidate = buildCollapsed(candidatePrefix)
                                                    val candidateLayout = textMeasurer.measure(
                                                        text = candidate,
                                                        style = captionStyle,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Clip,
                                                        constraints = Constraints(maxWidth = maxWidthPx)
                                                    )
                                                    if (!candidateLayout.hasVisualOverflow && candidateLayout.lineCount <= 2) {
                                                        bestEndIndex = endIdx
                                                        low = mid + 1
                                                    } else {
                                                        high = mid - 1
                                                    }
                                                }

                                                val finalPrefix = compactCaption.substring(0, bestEndIndex).trimEnd()
                                                Pair(true, buildCollapsed(finalPrefix))
                                            }
                                        }

                                        val isTruncatable = truncationState.first
                                        val collapsedText = truncationState.second
                                        val expandedScrollState = rememberScrollState()

                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .then(
                                                    if (isCaptionExpanded) {
                                                        Modifier
                                                            .heightIn(max = 260.dp)
                                                            .verticalScroll(expandedScrollState)
                                                    } else {
                                                        Modifier
                                                    }
                                                )
                                                .clickable(
                                                    interactionSource = remember { MutableInteractionSource() },
                                                    indication = null,
                                                    enabled = isTruncatable || isCaptionExpanded
                                                ) {
                                                    isCaptionExpanded = !isCaptionExpanded
                                                }
                                                .testTag("preview_description_box")
                                        ) {
                                            androidx.compose.animation.AnimatedContent(
                                                targetState = isCaptionExpanded,
                                                transitionSpec = AppMotion.horizontalBoolStateTransitionSpec(),
                                                label = "preview_caption_expand_state"
                                            ) { expanded ->
                                                Text(
                                                    text = if (expanded) AnnotatedString(caption) else collapsedText,
                                                    style = captionStyle,
                                                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                                                    overflow = TextOverflow.Clip,
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                        }
                                    }
                                }

                                if (formattedDate.isNotEmpty()) {
                                    Text(
                                        text = formattedDate,
                                        style = dateStyle,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("preview_post_date_text")
                                    )
                                }
                                }
                            }
                        }
                    }
                }
                if (showMoreSheet && !isCurrentPageVideo && currentImageUrl.isNotBlank()) {
                    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                    val displayName = effectiveCreator.displayName.ifBlank { effectiveCreator.name }.ifBlank { "Creator" }
                    SettingsModalBottomSheet(
                        title = stringResource(R.string.preview_actions_title),
                        onDismissRequest = { showMoreSheet = false },
                        sheetState = sheetState,
                        colors = settingsColors,
                        modifier = Modifier.testTag("preview_actions_sheet")
                    ) {
                        val animatedDismiss = LocalBottomSheetDismiss.current ?: { showMoreSheet = false }
                        GroupedCard(
                            colors = settingsColors,
                            contentPadding = PaddingValues(vertical = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 60.dp)
                                    .clickable(role = Role.Button) {
                                        val targetUrl = currentImageUrl
                                        animatedDismiss()
                                        adjustPhotoTargetUrl = targetUrl
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp)
                                    .testTag("preview_use_as_profile_photo_option"),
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
                                        text = stringResource(R.string.preview_use_as_profile_photo),
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = settingsColors.textPrimary
                                    )
                                    Text(
                                        text = stringResource(R.string.preview_use_as_profile_photo_subtitle, displayName),
                                        fontSize = 12.5.sp,
                                        color = settingsColors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(
                                    imageVector = appIcon(AppIconRole.CHEVRON_FORWARD),
                                    contentDescription = null,
                                    tint = settingsColors.textSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }

                            PreviewUserProfileOptionRows(
                                viewModel = viewModel,
                                imageUrl = currentImageUrl,
                                colors = settingsColors,
                                onDismissSheet = { animatedDismiss() },
                                onLaunchEditor = { edit -> pendingUserMediaEdit = edit },
                                showLeadingDivider = true,
                                testTagPrefix = "onlyhaven_preview"
                            )
                        }
                    }
                }

                adjustPhotoTargetUrl?.let { targetUrl ->
                    CreatorPhotoAdjustSheet(
                        creator = effectiveCreator,
                        imageUrl = targetUrl,
                        onSave = { updated ->
                            viewModel.updateOnlyhavenCreator(updated, saveIfNotSaved = true)
                        },
                        onDismiss = { adjustPhotoTargetUrl = null }
                    )
                }

                pendingUserMediaEdit?.let { edit ->
                    UserProfileMediaAdjustSheet(
                        viewModel = viewModel,
                        edit = edit,
                        onDismiss = { pendingUserMediaEdit = null }
                    )
                }
            }
        }
    }
}

@Composable
private fun OnlyhavenPreviewHeartButton(
    isSaved: Boolean,
    showHeaderCircles: Boolean,
    colors: SettingsColors,
    onToggleSave: () -> Unit
) {
    var isPopAnimating by remember { mutableStateOf(false) }
    val heartScaleState = animateFloatAsState(
        targetValue = if (isPopAnimating) 1.14f else 1f,
        animationSpec = AppMotion.DefaultFloatSpec,
        label = "preview_heart_soft_pulse",
        finishedListener = { isPopAnimating = false }
    )
    val animatedHeartColor by animateColorAsState(
        targetValue = when {
            isSaved -> Color(0xFFFF3B5C)
            showHeaderCircles -> colors.textPrimary
            else -> Color.White
        },
        animationSpec = AppMotion.DefaultColorSpec,
        label = "preview_heart_color"
    )

    HeaderActionIconButton(
        onClick = {
            isPopAnimating = true
            onToggleSave()
        },
        colors = colors,
        modifier = Modifier
            .graphicsLayer {
                scaleX = heartScaleState.value
                scaleY = heartScaleState.value
            }
            .testTag("preview_save_button")
    ) { iconSize, _ ->
        Icon(
            imageVector = appIcon(AppIconRole.HEART, isActive = isSaved),
            contentDescription = if (isSaved) "Unsave Post" else "Save Post",
            tint = animatedHeartColor,
            modifier = Modifier.size(iconSize)
        )
    }
}
