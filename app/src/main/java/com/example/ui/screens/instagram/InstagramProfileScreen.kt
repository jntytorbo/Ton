package com.example.ui.screens.instagram

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.components.appElasticOverscroll
import com.example.network.InstagramClient
import com.example.network.InstagramPost
import com.example.ui.MainViewModel
import com.example.ui.components.AppMotion
import com.example.ui.components.ElasticTabHorizontalPager
import com.example.ui.components.GroupedCard
import com.example.ui.components.SafeScreenBackHandler
import com.example.ui.components.SettingsCircleIconButton
import com.example.ui.components.SettingsColors
import com.example.ui.components.SettingsTokens
import com.example.ui.components.rememberSettingsColors
import com.example.ui.components.rememberSyncedTabPagerState
import com.example.ui.theme.LocalAccentColor
import com.example.ui.theme.LocalBetaTestPrivacy
import com.example.ui.theme.appHeaderBackground
import com.example.ui.theme.appScaffoldContainerColor
import com.example.ui.theme.appScreenBackground
import com.example.ui.theme.icons.AppIconRole
import com.example.ui.theme.icons.appIcon
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InstagramProfileScreen(
    username: String,
    mainViewModel: MainViewModel,
    onOpenProfile: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val igViewModel = rememberInstagramViewModel()
    val hubState by igViewModel.hubState.collectAsStateWithLifecycle()
    val profileMap by igViewModel.profileStates.collectAsStateWithLifecycle()
    val appSettings by mainViewModel.settings.collectAsStateWithLifecycle()
    val colors = rememberSettingsColors()
    val accent = LocalAccentColor.current
    val isBetaPrivacy = LocalBetaTestPrivacy.current

    val rawKey = remember(username) { username.trim().removePrefix("@").lowercase(Locale.US) }
    val profileKey = remember(rawKey, hubState.session.dsUserId, hubState.session.username) {
        igViewModel.resolveProfileStateKey(rawKey).ifBlank { rawKey }
    }
    val profileState = profileMap[profileKey] ?: profileMap[rawKey] ?: InstagramProfileUiState(username = profileKey)

    var selectedTabIndex by rememberSaveable(profileKey) { mutableIntStateOf(0) }
    val (pagerState, selectProfileTab) = rememberSyncedTabPagerState(
        selectedTab = selectedTabIndex,
        pageCount = 2,
        onTabSelected = { selectedTabIndex = it }
    )
    val displayTabIndex = if (pagerState.isScrollInProgress) pagerState.targetPage else selectedTabIndex

    var activePostViewerId by rememberSaveable(profileKey) { mutableStateOf<String?>(null) }
    var showLoginSheet by rememberSaveable { mutableStateOf(false) }

    val displayedPosts = remember(profileState.posts, profileState.reels, displayTabIndex) {
        if (displayTabIndex == 1) profileState.reels else profileState.posts
    }

    SafeScreenBackHandler(
        enabled = activePostViewerId == null && hubState.activeStoryReel == null && !showLoginSheet,
        onBack = onBack
    )

    LaunchedEffect(profileKey, hubState.session.isLoggedIn) {
        igViewModel.loadProfile(profileKey, force = false)
    }

    LaunchedEffect(profileKey, displayTabIndex, profileState.user?.id, hubState.session.isLoggedIn) {
        if (displayTabIndex == 1 && profileState.user != null && hubState.session.isLoggedIn) {
            igViewModel.loadProfileReels(profileKey, force = false)
        }
    }

    val postsGridState = rememberLazyGridState()
    val reelsGridState = rememberLazyGridState()
    val activeGridState = if (displayTabIndex == 1) reelsGridState else postsGridState

    var isProfileHeaderVisible by remember(profileKey) { mutableStateOf(true) }
    val isAtTop by remember(activeGridState) {
        derivedStateOf {
            activeGridState.firstVisibleItemIndex == 0 && activeGridState.firstVisibleItemScrollOffset <= 4
        }
    }
    LaunchedEffect(isAtTop) {
        if (isAtTop) {
            isProfileHeaderVisible = true
        }
    }
    LaunchedEffect(displayTabIndex) {
        isProfileHeaderVisible = true
    }

    val shouldLoadMore by remember(activeGridState) {
        derivedStateOf {
            val lastVisible = activeGridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = activeGridState.layoutInfo.totalItemsCount
            total > 0 && lastVisible >= total - 6
        }
    }
    LaunchedEffect(
        shouldLoadMore,
        displayTabIndex,
        profileState.moreAvailable,
        profileState.isLoadingMore,
        profileState.isLoading,
        profileState.posts.size,
        profileState.nextMaxId,
        profileState.reelsMoreAvailable,
        profileState.isReelsLoadingMore,
        profileState.isReelsLoading,
        profileState.reels.size,
        profileState.reelsNextMaxId,
        profileState.issue.kind,
        profileState.reelsError
    ) {
        if (!shouldLoadMore) return@LaunchedEffect
        if (displayTabIndex == 0 &&
            profileState.moreAvailable &&
            !profileState.isLoadingMore &&
            !profileState.isLoading &&
            profileState.issue.kind == InstagramIssueKind.NONE
        ) {
            igViewModel.loadMoreProfilePosts(profileKey)
        } else if (displayTabIndex == 1 &&
            profileState.reelsMoreAvailable &&
            !profileState.isReelsLoadingMore &&
            !profileState.isReelsLoading &&
            profileState.reelsError.isNullOrBlank()
        ) {
            igViewModel.loadMoreProfileReels(profileKey)
        }
    }

    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val isRadialNavEnabled = com.example.ui.screens.LocalIsRadialNavEnabled.current

    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize().appScreenBackground(colors.background),
            containerColor = appScaffoldContainerColor(colors.background),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .appHeaderBackground(colors.background)
                        .padding(top = statusTop)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                            .height(SettingsTokens.TopBarHeight)
                            .align(Alignment.Center)
                            .padding(horizontal = 10.dp)
                    ) {
                        if (!isRadialNavEnabled) {
                            SettingsCircleIconButton(
                                icon = appIcon(AppIconRole.BACK),
                                contentDescription = stringResource(R.string.instagram_common_back),
                                onClick = onBack,
                                colors = colors,
                                modifier = Modifier.testTag("instagram_profile_back_button")
                            )
                        }
                        Text(
                            text = stringResource(R.string.instagram_profile_title),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp
                            ),
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(
                                    start = if (isRadialNavEnabled) 8.dp else 10.dp,
                                    end = 10.dp
                                )
                        )
                    }
                }
            }
        ) { paddingValues ->
            val rootState = when {
                profileState.issue.kind != InstagramIssueKind.NONE && profileState.user == null -> 0
                profileState.isLoading && profileState.user == null -> 1
                else -> 2
            }

            AnimatedContent(
                targetState = rootState,
                transitionSpec = {
                    (fadeIn(AppMotion.DefaultFloatSpec) +
                        slideInVertically(AppMotion.DefaultIntOffsetSpec) { 24 }) togetherWith
                        fadeOut(AppMotion.DefaultFloatSpec)
                },
                label = "instagram_profile_root_state",
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = paddingValues.calculateTopPadding())
                    .navigationBarsPadding()
                    .clipToBounds()
            ) { slot ->
                when (slot) {
                    0 -> {
                        val needsAuth = profileState.issue.kind == InstagramIssueKind.AUTH_REQUIRED ||
                            profileState.issue.kind == InstagramIssueKind.CHALLENGE_REQUIRED
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = SettingsTokens.PageGutter, vertical = 14.dp)
                        ) {
                            InstagramNoticeCard(
                                title = when (profileState.issue.kind) {
                                    InstagramIssueKind.AUTH_REQUIRED -> stringResource(R.string.instagram_sign_in_required_title)
                                    InstagramIssueKind.CHALLENGE_REQUIRED -> stringResource(R.string.instagram_verification_required_title)
                                    InstagramIssueKind.RATE_LIMITED -> stringResource(R.string.instagram_rate_limited_title)
                                    else -> stringResource(R.string.instagram_profile_unavailable_title)
                                },
                                subtitle = profileState.issue.message,
                                actionLabel = if (needsAuth) stringResource(R.string.instagram_sign_in_web) else stringResource(R.string.instagram_retry),
                                onAction = if (needsAuth) {
                                    { showLoginSheet = true }
                                } else {
                                    { igViewModel.loadProfile(profileKey, force = true) }
                                },
                                colors = colors
                            )
                        }
                    }

                    1 -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                        ) {
                            InstagramProfileSkeleton()
                        }
                    }

                    else -> {
                        val user = profileState.user
                        Column(modifier = Modifier.fillMaxSize()) {
                            if (user != null) {
                                AnimatedVisibility(
                                    visible = isProfileHeaderVisible,
                                    enter = AppMotion.DefaultExpandVertically + AppMotion.DefaultFadeIn,
                                    exit = AppMotion.DefaultShrinkVertically + AppMotion.DefaultFadeOut
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .animateContentSize(animationSpec = AppMotion.DefaultIntSizeSpec)
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                                        ) {
                                            val trayStoryReel = remember(hubState.storyReels, user.id) {
                                                hubState.storyReels.firstOrNull { it.user.id == user.id }
                                            }
                                            val profileStoryReel = profileState.storyReel ?: trayStoryReel
                                            val hasStory = user.hasActiveStory ||
                                                (profileStoryReel != null &&
                                                    (profileStoryReel.items.isNotEmpty() || profileStoryReel.latestReelMedia > 0L))
                                            val hasUnseenStory = trayStoryReel?.hasUnseen
                                                ?: profileStoryReel?.hasUnseen
                                                ?: hasStory
                                            val storyLabel = stringResource(R.string.instagram_profile_story_cd)
                                            Box(
                                                modifier = if (hasStory) {
                                                    Modifier
                                                        .testTag("instagram_profile_story_avatar")
                                                        .clickable(
                                                            onClickLabel = storyLabel,
                                                            onClick = {
                                                                igViewModel.openStoryForUser(
                                                                    user = user.copy(hasActiveStory = true),
                                                                    existingReel = profileStoryReel
                                                                )
                                                            }
                                                        )
                                                } else {
                                                    Modifier
                                                }
                                            ) {
                                                InstagramAvatarWithRing(
                                                    imageUrl = user.profilePicUrl,
                                                    fallbackText = user.username,
                                                    size = 76.dp,
                                                    hasActiveStory = hasStory,
                                                    hasUnseenStory = hasUnseenStory,
                                                    colors = colors,
                                                    blurImages = appSettings.blurCovers || isBetaPrivacy
                                                )
                                            }
                                            Row(
                                                modifier = Modifier.weight(1f),
                                                horizontalArrangement = Arrangement.SpaceEvenly
                                            ) {
                                                ProfileStatColumn(
                                                    if (user.countsKnown) formatCompactCount(user.postCount.toLong()) else "—",
                                                    stringResource(R.string.instagram_posts_label),
                                                    colors
                                                )
                                                ProfileStatColumn(
                                                    if (user.countsKnown) formatCompactCount(user.followerCount) else "—",
                                                    stringResource(R.string.instagram_followers_label),
                                                    colors
                                                )
                                                ProfileStatColumn(
                                                    if (user.countsKnown) formatCompactCount(user.followingCount) else "—",
                                                    stringResource(R.string.instagram_following_label),
                                                    colors
                                                )
                                            }
                                        }

                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .animateContentSize(animationSpec = AppMotion.DefaultIntSizeSpec),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                Text(
                                                    text = user.fullName.ifBlank { user.username },
                                                    color = colors.textPrimary,
                                                    fontSize = 15.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (user.isVerified) {
                                                    Icon(
                                                        imageVector = appIcon(AppIconRole.VERIFIED),
                                                        contentDescription = stringResource(R.string.instagram_verified_cd),
                                                        tint = accent,
                                                        modifier = Modifier.size(15.dp)
                                                    )
                                                }
                                            }
                                            if (user.username.isNotBlank()) {
                                                Text(
                                                    text = "@${user.username}",
                                                    color = colors.textSecondary,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            if (user.biography.isNotBlank()) {
                                                Text(
                                                    text = user.biography,
                                                    color = colors.textPrimary,
                                                    fontSize = 13.sp,
                                                    lineHeight = 18.sp,
                                                    modifier = Modifier.padding(top = 4.dp)
                                                )
                                            }
                                            val safeExternalUrl = remember(user.externalUrl) {
                                                val raw = user.externalUrl.trim()
                                                if (raw.startsWith("https://", true) || raw.startsWith("http://", true)) raw else ""
                                            }
                                            if (safeExternalUrl.isNotBlank()) {
                                                Box(
                                                    modifier = Modifier
                                                        .minimumInteractiveComponentSize()
                                                        .clickable {
                                                            runCatching {
                                                                context.startActivity(
                                                                    Intent(Intent.ACTION_VIEW, Uri.parse(safeExternalUrl))
                                                                )
                                                            }.onFailure {
                                                                Toast.makeText(
                                                                    context,
                                                                    context.getString(R.string.instagram_cannot_open_link),
                                                                    Toast.LENGTH_SHORT
                                                                ).show()
                                                            }
                                                        },
                                                    contentAlignment = Alignment.CenterStart
                                                ) {
                                                    Text(
                                                        text = safeExternalUrl.removePrefix("https://").removePrefix("http://"),
                                                        color = accent,
                                                        fontSize = 12.5.sp,
                                                        fontWeight = FontWeight.Medium,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                // Posts / Reels underline switcher synced 1:1 with ElasticTabHorizontalPager
                                val indicatorBias = ((pagerState.currentPage + pagerState.currentPageOffsetFraction)
                                    .coerceIn(0f, 1f) * 2f) - 1f
                                val postsTabColor by animateColorAsState(
                                    targetValue = if (displayTabIndex == 0) accent else colors.textSecondary,
                                    animationSpec = AppMotion.DefaultColorSpec,
                                    label = "ig_posts_tab_color"
                                )
                                val reelsTabColor by animateColorAsState(
                                    targetValue = if (displayTabIndex == 1) accent else colors.textSecondary,
                                    animationSpec = AppMotion.DefaultColorSpec,
                                    label = "ig_reels_tab_color"
                                )

                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(48.dp)
                                    ) {
                                        Row(modifier = Modifier.fillMaxSize()) {
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxHeight()
                                                    .clickable(
                                                        interactionSource = remember { MutableInteractionSource() },
                                                        indication = null,
                                                        onClick = { selectProfileTab(0) }
                                                    )
                                                    .testTag("instagram_profile_tab_0"),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.instagram_tab_posts),
                                                    fontWeight = if (displayTabIndex == 0) FontWeight.Bold else FontWeight.SemiBold,
                                                    color = postsTabColor,
                                                    fontSize = 14.sp
                                                )
                                            }

                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .fillMaxHeight()
                                                    .clickable(
                                                        interactionSource = remember { MutableInteractionSource() },
                                                        indication = null,
                                                        onClick = { selectProfileTab(1) }
                                                    )
                                                    .testTag("instagram_profile_tab_1"),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.instagram_tab_reels),
                                                    fontWeight = if (displayTabIndex == 1) FontWeight.Bold else FontWeight.SemiBold,
                                                    color = reelsTabColor,
                                                    fontSize = 14.sp
                                                )
                                            }
                                        }

                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(3.dp)
                                                .align(Alignment.BottomCenter)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth(0.5f)
                                                    .fillMaxHeight()
                                                    .align(BiasAlignment(indicatorBias, 0f))
                                                    .background(accent)
                                            )
                                        }
                                    }
                                    HorizontalDivider(color = colors.divider)
                                }
                            }

                            val cannotViewPrivate = user != null &&
                                user.isPrivate &&
                                user.id != hubState.session.dsUserId &&
                                !user.isFollowedByViewer

                            ElasticTabHorizontalPager(
                                state = pagerState,
                                pageCount = 2,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .weight(1f)
                                    .testTag("instagram_profile_pager")
                            ) { page ->
                                val pagePosts = if (page == 1) profileState.reels else profileState.posts
                                val pageGridState = if (page == 1) reelsGridState else postsGridState
                                val pagePullState = rememberPullToRefreshState()
                                val pageNestedScroll = remember(pageGridState) {
                                    object : NestedScrollConnection {
                                        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                                            val delta = available.y
                                            val canCollapse = pageGridState.layoutInfo.totalItemsCount > 6 && (
                                                pageGridState.canScrollForward ||
                                                    pageGridState.firstVisibleItemIndex > 0 ||
                                                    pageGridState.firstVisibleItemScrollOffset > 0
                                                )
                                            if (delta < -18f && isProfileHeaderVisible && canCollapse) {
                                                isProfileHeaderVisible = false
                                            } else if (delta > 18f && !isProfileHeaderVisible) {
                                                isProfileHeaderVisible = true
                                            }
                                            return Offset.Zero
                                        }
                                    }
                                }

                                val pageState = when {
                                    cannotViewPrivate && pagePosts.isEmpty() -> 0
                                    page == 1 && profileState.isReelsLoading && pagePosts.isEmpty() -> 1
                                    page == 1 && !profileState.reelsError.isNullOrBlank() && pagePosts.isEmpty() -> 2
                                    page == 0 && !profileState.postsError.isNullOrBlank() && pagePosts.isEmpty() -> 3
                                    user != null && pagePosts.isEmpty() -> 4
                                    else -> 5
                                }

                                val isPageRefreshing = if (page == 1) {
                                    profileState.isReelsLoading && pagePosts.isNotEmpty()
                                } else {
                                    profileState.isLoading && profileState.user != null
                                }
                                PullToRefreshBox(
                                    state = pagePullState,
                                    isRefreshing = isPageRefreshing,
                                    onRefresh = {
                                        if (page == 1 && user != null) {
                                            igViewModel.loadProfileReels(profileKey, force = true)
                                        } else {
                                            igViewModel.loadProfile(profileKey, force = true)
                                        }
                                    },
                                    indicator = {
                                        PullToRefreshDefaults.Indicator(
                                            state = pagePullState,
                                            isRefreshing = isPageRefreshing,
                                            containerColor = colors.cardContainer,
                                            color = colors.textPrimary,
                                            modifier = Modifier.align(Alignment.TopCenter)
                                        )
                                    },
                                    modifier = Modifier.fillMaxSize()
                                ) {
                                    AnimatedContent(
                                        targetState = pageState,
                                        transitionSpec = {
                                            (fadeIn(AppMotion.DefaultFloatSpec) +
                                                slideInVertically(AppMotion.DefaultIntOffsetSpec) { 24 }) togetherWith
                                                fadeOut(AppMotion.DefaultFloatSpec)
                                        },
                                        label = "instagram_profile_tab_state_$page",
                                        modifier = Modifier.fillMaxSize()
                                    ) { tabSlot ->
                                        when (tabSlot) {
                                            0 -> {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .verticalScroll(rememberScrollState())
                                                        .padding(horizontal = SettingsTokens.PageGutter, vertical = 12.dp)
                                                ) {
                                                    InstagramNoticeCard(
                                                        title = stringResource(R.string.instagram_private_account),
                                                        subtitle = stringResource(R.string.instagram_private_account_hint),
                                                        actionLabel = stringResource(R.string.instagram_common_refresh),
                                                        onAction = { igViewModel.loadProfile(profileKey, force = true) },
                                                        colors = colors,
                                                        useInstagramIcon = true,
                                                        modifier = Modifier.testTag("instagram_profile_private_refresh_button")
                                                    )
                                                }
                                            }
                                            1 -> {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .verticalScroll(rememberScrollState())
                                                ) {
                                                    InstagramGridSkeleton(tileCount = 12)
                                                }
                                            }
                                            2 -> {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .verticalScroll(rememberScrollState())
                                                        .padding(horizontal = SettingsTokens.PageGutter, vertical = 12.dp)
                                                ) {
                                                    InstagramNoticeCard(
                                                        title = stringResource(R.string.instagram_reels_load_failed),
                                                        subtitle = profileState.reelsError.orEmpty(),
                                                        actionLabel = stringResource(R.string.instagram_retry),
                                                        onAction = { igViewModel.loadProfileReels(profileKey, force = true) },
                                                        colors = colors,
                                                        modifier = Modifier.testTag("instagram_profile_reels_retry_button")
                                                    )
                                                }
                                            }
                                            3 -> {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .verticalScroll(rememberScrollState())
                                                        .padding(horizontal = SettingsTokens.PageGutter, vertical = 12.dp)
                                                ) {
                                                    InstagramNoticeCard(
                                                        title = stringResource(R.string.instagram_posts_load_failed),
                                                        subtitle = profileState.postsError.orEmpty(),
                                                        actionLabel = stringResource(R.string.instagram_retry),
                                                        onAction = { igViewModel.loadProfile(profileKey, force = true) },
                                                        colors = colors,
                                                        modifier = Modifier.testTag("instagram_profile_posts_retry_button")
                                                    )
                                                }
                                            }
                                            4 -> {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .verticalScroll(rememberScrollState())
                                                        .padding(horizontal = SettingsTokens.PageGutter, vertical = 12.dp)
                                                ) {
                                                    InstagramNoticeCard(
                                                        title = if (page == 1) stringResource(R.string.instagram_no_reels_yet) else stringResource(R.string.instagram_no_posts_yet),
                                                        subtitle = if (page == 1) {
                                                            "No reels were returned for @${user?.username.orEmpty().ifBlank { profileKey }}."
                                                        } else {
                                                            "No posts were returned for @${user?.username.orEmpty().ifBlank { profileKey }}."
                                                        },
                                                        actionLabel = stringResource(R.string.instagram_common_refresh),
                                                        onAction = {
                                                            if (page == 1) igViewModel.loadProfileReels(profileKey, force = true)
                                                            else igViewModel.loadProfile(profileKey, force = true)
                                                        },
                                                        colors = colors,
                                                        useInstagramIcon = true,
                                                        modifier = Modifier.testTag("instagram_profile_empty_refresh_button_$page")
                                                    )
                                                }
                                            }
                                            else -> {
                                                LazyVerticalGrid(
                                                    state = pageGridState,
                                                    columns = GridCells.Fixed(3),
                                                    contentPadding = PaddingValues(
                                                        start = 2.dp,
                                                        end = 2.dp,
                                                        top = 0.dp,
                                                        bottom = if (isRadialNavEnabled) 84.dp else 28.dp
                                                    ),
                                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .appElasticOverscroll(
                                                            scrollableState = pageGridState,
                                                            allowStartStretch = false,
                                                            allowEndStretch = true
                                                        )
                                                        .nestedScroll(pageNestedScroll)
                                                        .testTag("instagram_profile_list")
                                                ) {
                                                    items(
                                                        items = pagePosts,
                                                        key = { it.id },
                                                        contentType = { "profile_tile" }
                                                    ) { post ->
                                                        InstagramGridTile(
                                                            post = post,
                                                            colors = colors,
                                                            blurCovers = appSettings.blurCovers,
                                                            onClick = { activePostViewerId = post.id },
                                                            modifier = Modifier.animateItem(
                                                                fadeInSpec = AppMotion.DefaultFloatSpec,
                                                                placementSpec = AppMotion.DefaultIntOffsetSpec,
                                                                fadeOutSpec = AppMotion.DefaultFloatSpec
                                                            )
                                                        )
                                                    }

                                                    val activeLoadingMore = if (page == 1) profileState.isReelsLoadingMore else profileState.isLoadingMore
                                                    val activeMoreAvailable = if (page == 1) profileState.reelsMoreAvailable else profileState.moreAvailable
                                                    if (activeLoadingMore) {
                                                        item(key = "profile_loading_more_$page", span = { GridItemSpan(maxLineSpan) }) {
                                                            InstagramGridLoadMoreSkeleton(tileCount = 3)
                                                        }
                                                    } else if (page == 0 && user != null && profileState.issue.kind != InstagramIssueKind.NONE) {
                                                        item(key = "profile_pagination_error", span = { GridItemSpan(maxLineSpan) }) {
                                                            val needsAuth = profileState.issue.kind == InstagramIssueKind.AUTH_REQUIRED ||
                                                                profileState.issue.kind == InstagramIssueKind.CHALLENGE_REQUIRED
                                                            Box(modifier = Modifier.padding(horizontal = SettingsTokens.PageGutter, vertical = 8.dp)) {
                                                                GroupedCard(
                                                                    colors = colors,
                                                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                                                                ) {
                                                                    Row(
                                                                        modifier = Modifier.fillMaxWidth(),
                                                                        verticalAlignment = Alignment.CenterVertically,
                                                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                                                    ) {
                                                                        Text(
                                                                            text = profileState.issue.message.ifBlank { stringResource(R.string.instagram_load_more_error) },
                                                                            color = colors.textSecondary,
                                                                            fontSize = 12.5.sp,
                                                                            modifier = Modifier.weight(1f)
                                                                        )
                                                                        Button(
                                                                            onClick = if (needsAuth) {
                                                                                { showLoginSheet = true }
                                                                            } else {
                                                                                { igViewModel.loadMoreProfilePosts(profileKey) }
                                                                            },
                                                                            shape = CircleShape,
                                                                            colors = ButtonDefaults.buttonColors(
                                                                                containerColor = colors.buttonContainer,
                                                                                contentColor = colors.textPrimary
                                                                            ),
                                                                            modifier = Modifier
                                                                                .height(48.dp)
                                                                                .testTag("instagram_profile_retry_more_button")
                                                                        ) {
                                                                            Text(
                                                                                text = if (needsAuth) stringResource(R.string.instagram_sign_in_web) else stringResource(R.string.instagram_retry),
                                                                                fontSize = 12.5.sp,
                                                                                fontWeight = FontWeight.SemiBold
                                                                            )
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    } else if (page == 1 && user != null && !profileState.reelsError.isNullOrBlank() && pagePosts.isNotEmpty()) {
                                                        item(key = "profile_reels_pagination_error", span = { GridItemSpan(maxLineSpan) }) {
                                                            Box(modifier = Modifier.padding(horizontal = SettingsTokens.PageGutter, vertical = 8.dp)) {
                                                                GroupedCard(
                                                                    colors = colors,
                                                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                                                                ) {
                                                                    Row(
                                                                        modifier = Modifier.fillMaxWidth(),
                                                                        verticalAlignment = Alignment.CenterVertically,
                                                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                                                    ) {
                                                                        Text(
                                                                            text = profileState.reelsError.orEmpty(),
                                                                            color = colors.textSecondary,
                                                                            fontSize = 12.5.sp,
                                                                            modifier = Modifier.weight(1f)
                                                                        )
                                                                        Button(
                                                                            onClick = { igViewModel.loadMoreProfileReels(profileKey) },
                                                                            shape = CircleShape,
                                                                            colors = ButtonDefaults.buttonColors(
                                                                                containerColor = colors.buttonContainer,
                                                                                contentColor = colors.textPrimary
                                                                            ),
                                                                            modifier = Modifier
                                                                                .height(48.dp)
                                                                                .testTag("instagram_profile_reels_retry_more_button")
                                                                        ) {
                                                                            Text(
                                                                                text = stringResource(R.string.instagram_retry),
                                                                                fontSize = 12.5.sp,
                                                                                fontWeight = FontWeight.SemiBold
                                                                            )
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    } else if (user != null && activeMoreAvailable) {
                                                        item(key = "profile_load_more_footer_$page", span = { GridItemSpan(maxLineSpan) }) {
                                                            Box(
                                                                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                                                contentAlignment = Alignment.Center
                                                            ) {
                                                                Button(
                                                                    onClick = {
                                                                        if (page == 1) igViewModel.loadMoreProfileReels(profileKey)
                                                                        else igViewModel.loadMoreProfilePosts(profileKey)
                                                                    },
                                                                    shape = CircleShape,
                                                                    colors = ButtonDefaults.buttonColors(
                                                                        containerColor = colors.buttonContainer,
                                                                        contentColor = colors.textPrimary
                                                                    ),
                                                                    modifier = Modifier
                                                                        .height(48.dp)
                                                                        .testTag("instagram_profile_load_more_button")
                                                                ) {
                                                                    Text(
                                                                        text = stringResource(R.string.instagram_load_more),
                                                                        fontSize = 13.sp,
                                                                        fontWeight = FontWeight.SemiBold
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val viewerId = activePostViewerId
        var retainedViewerId by remember { mutableStateOf<String?>(null) }
        var retainedViewerPosts by remember { mutableStateOf<List<InstagramPost>>(emptyList()) }
        var retainedViewerTitle by remember { mutableStateOf("") }
        val activeViewerTitle = if (displayTabIndex == 1) {
            stringResource(R.string.instagram_tab_reels)
        } else {
            stringResource(R.string.instagram_tab_posts)
        }
        LaunchedEffect(viewerId, displayedPosts, activeViewerTitle) {
            if (viewerId != null && displayedPosts.isNotEmpty()) {
                retainedViewerId = viewerId
                retainedViewerPosts = displayedPosts
                retainedViewerTitle = activeViewerTitle
            }
        }
        AnimatedVisibility(
            visible = viewerId != null && displayedPosts.isNotEmpty(),
            enter = AppMotion.secondaryOverlaySlideIn(),
            exit = AppMotion.secondaryOverlaySlideOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            val activeId = viewerId ?: retainedViewerId
            val activePosts = if (displayedPosts.isNotEmpty()) displayedPosts else retainedViewerPosts
            val activeTitle = if (displayedPosts.isNotEmpty()) activeViewerTitle else retainedViewerTitle
            val storyReelByUserId = remember(hubState.storyReels) {
                hubState.storyReels.associateBy { it.user.id }
            }
            if (activeId != null && activePosts.isNotEmpty()) {
                InstagramFeedPostBrowser(
                    posts = activePosts,
                    initialPostId = activeId,
                    title = activeTitle,
                    session = hubState.session,
                    colors = colors,
                    accent = accent,
                    blurCovers = appSettings.blurCovers,
                    togglingSaveIds = hubState.togglingSaveIds,
                    storyReelByUserId = storyReelByUserId,
                    onOpenProfile = { nextUsername ->
                        activePostViewerId = null
                        if (!nextUsername.equals(profileKey, ignoreCase = true)) {
                            onOpenProfile(nextUsername)
                        }
                    },
                    onToggleBookmark = { igViewModel.toggleBookmark(it) },
                    onUpgradeMedia = { igViewModel.upgradePostMediaIfNeeded(it) },
                    onDismiss = { activePostViewerId = null }
                )
            }
        }

        var retainedStoryReel by remember { mutableStateOf<com.example.network.InstagramStoryReel?>(null) }
        var retainedStoryItems by remember { mutableStateOf<List<com.example.network.InstagramStoryItem>>(emptyList()) }
        LaunchedEffect(hubState.activeStoryReel, hubState.activeStoryItems) {
            val liveReel = hubState.activeStoryReel
            if (liveReel != null) {
                retainedStoryReel = liveReel
                retainedStoryItems = hubState.activeStoryItems
            }
        }
        AnimatedVisibility(
            visible = hubState.activeStoryReel != null,
            enter = AppMotion.secondaryOverlaySlideIn(),
            exit = AppMotion.secondaryOverlaySlideOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            val viewerReel = hubState.activeStoryReel ?: retainedStoryReel
            val viewerItems = if (hubState.activeStoryReel != null) hubState.activeStoryItems else retainedStoryItems
            if (viewerReel != null) {
                InstagramStoryViewer(
                    reel = viewerReel,
                    items = viewerItems,
                    isLoading = hubState.isLoadingStoryItems,
                    errorMessage = hubState.storyError,
                    session = hubState.session,
                    colors = colors,
                    blurCovers = appSettings.blurCovers,
                    onRetry = { igViewModel.retryActiveStory() },
                    onNextReel = { igViewModel.openNextStoryReel() },
                    onUpgradeStoryMedia = { userId, item -> igViewModel.upgradeStoryMediaIfNeeded(userId, item) },
                    onOpenProfile = { nextUsername ->
                        igViewModel.dismissStoryViewer()
                        if (!nextUsername.equals(profileKey, ignoreCase = true)) {
                            onOpenProfile(nextUsername)
                        }
                    },
                    onDismiss = { igViewModel.dismissStoryViewer() }
                )
            }
        }

        AnimatedVisibility(
            visible = showLoginSheet,
            enter = AppMotion.secondaryOverlaySlideIn(),
            exit = AppMotion.secondaryOverlaySlideOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            InstagramLoginSheet(
                colors = colors,
                initialUrl = profileState.issue.challengeUrl.ifBlank { InstagramClient.LOGIN_URL },
                onSessionCaptured = { captured ->
                    showLoginSheet = false
                    igViewModel.onWebSessionCaptured(captured, refreshFeed = false)
                    igViewModel.loadProfile(profileKey, force = true)
                },
                onDismiss = { showLoginSheet = false }
            )
        }
    }
}

@Composable
private fun ProfileStatColumn(
    value: String,
    label: String,
    colors: SettingsColors
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            color = colors.textPrimary,
            fontSize = 15.5.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = label,
            color = colors.textSecondary,
            fontSize = 11.5.sp
        )
    }
}
