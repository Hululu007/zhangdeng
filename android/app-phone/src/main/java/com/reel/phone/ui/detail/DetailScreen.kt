package com.reel.phone.ui.detail

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import coil3.compose.AsyncImage
import com.reel.core.designsystem.component.*
import com.reel.core.designsystem.theme.ReelColors
import com.reel.core.model.Episode
import com.reel.core.model.MediaKind
import com.reel.core.model.PlayRoute
import com.reel.core.model.RouteType
import com.reel.phone.ui.motion.LamplitMotion
import com.reel.phone.ui.motion.lamplitPressable

@Composable
fun DetailScreen(
    mediaId: String,
    onBack: () -> Unit,
    onOpenSources: () -> Unit,
    onPlay: (route: PlayRoute, episode: Episode, title: String, startPositionMs: Long) -> Unit,
    viewModel: DetailViewModel = hiltViewModel()
) {
    LaunchedEffect(mediaId) { viewModel.load(mediaId) }
    val state by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    var synopsisExpanded by remember { mutableStateOf(false) }
    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    val film = state.media
    Scaffold(
        containerColor = ReelColors.Ink,
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        if (film == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("未找到影片信息", color = ReelColors.Dim)
            }
            return@Scaffold
        }

        val isSeriesLike = film.isShortDrama || film.kind != MediaKind.MOVIE
        val ready = state.routeState as? RouteState.Ready
        val directIndices = ready?.routes?.indices?.filter { ready.routes[it].routeType == RouteType.DIRECT }.orEmpty()
        val listState = rememberLazyListState()
        val haptic = LocalHapticFeedback.current
        val bookmarkScale = remember { Animatable(1f) }
        LaunchedEffect(state.isInWatchlist) {
            bookmarkScale.snapTo(0.84f)
            bookmarkScale.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = 520f))
        }
        val topBarAlpha by remember {
            derivedStateOf {
                if (listState.firstVisibleItemIndex > 0) 1f
                else ((listState.firstVisibleItemScrollOffset - 220f) / 180f).coerceIn(0f, 1f)
            }
        }

        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth()
                .widthIn(max = 860.dp)
                .navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = 48.dp)
        ) {
            // Parallax Backdrop + Overlapping Poster & Title Header (zero dead offset gap)
            item {
                val parallaxY by remember {
                    derivedStateOf {
                        if (listState.firstVisibleItemIndex == 0) {
                            listState.firstVisibleItemScrollOffset * 0.42f
                        } else {
                            200f
                        }
                    }
                }
                Box(modifier = Modifier.fillMaxWidth()) {
                    Box(Modifier.fillMaxWidth().height(280.dp).background(ReelColors.Ink2)) {
                        AsyncImage(
                            model = film.backdropUrl ?: film.posterUrl,
                            contentDescription = film.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    translationY = parallaxY
                                    alpha = (1f - parallaxY / 360f).coerceIn(0.35f, 1f)
                                }
                        )
                        Box(
                            Modifier.fillMaxSize().background(
                                Brush.verticalGradient(listOf(Color(0x6616130F), Color.Transparent, ReelColors.Ink))
                            )
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, top = 204.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        PosterImage(
                            url = film.posterUrl,
                            contentDescription = film.title,
                            referer = film.posterReferer,
                            modifier = Modifier.width(106.dp)
                        )
                        Column(Modifier.weight(1f)) {
                            Text(film.title, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 26.sp, color = ReelColors.Paper)
                            if (film.originalTitle.isNotBlank()) {
                                Text(film.originalTitle, fontFamily = FontFamily.Serif, fontSize = 13.sp, color = ReelColors.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(Modifier.height(6.dp))
                            val meta = listOfNotNull(film.year?.toString(), film.region.takeIf(String::isNotBlank), film.formattedDuration().takeIf(String::isNotBlank)).joinToString(" · ")
                            if (meta.isNotBlank()) Text(meta, fontSize = 12.5.sp, color = ReelColors.Dim)
                            if (film.director.isNotBlank()) {
                                Text("导演 ${film.director}", fontSize = 12.5.sp, color = ReelColors.Paper, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                }
            }

            // Play CTA + Routes directly below Play CTA + Quick actions (Seen / Follow)
            item {
                Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 12.dp)) {
                    AnimatedContent(
                        targetState = state.routeState,
                        transitionSpec = {
                            fadeIn(tween(220, easing = LamplitMotion.CinemaEasing)) togetherWith
                                fadeOut(tween(140, easing = LamplitMotion.ExitEasing))
                        },
                        label = "detail_route_cta_state"
                    ) { rs ->
                        when (rs) {
                        RouteState.Loading -> {
                            Button(
                                onClick = {},
                                enabled = false,
                                shape = RoundedCornerShape(24.dp),
                                modifier = Modifier.fillMaxWidth().height(48.dp)
                            ) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = ReelColors.Lamp)
                                Spacer(Modifier.width(10.dp))
                                Text("正在搜寻可播线路…", fontSize = 14.sp)
                            }
                        }
                        RouteState.Empty -> {
                            Surface(
                                color = ReelColors.Ink2,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, ReelColors.Line),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(16.dp)) {
                                    Text("当前源暂无可播线路", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ReelColors.Paper)
                                    Spacer(Modifier.height(4.dp))
                                    Text("可以重试搜源，或前往「影视源设置」启用更多站点。", fontSize = 12.5.sp, color = ReelColors.Dim)
                                    Spacer(Modifier.height(12.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        OutlinedButton(onClick = { viewModel.resolveRoutes() }, shape = RoundedCornerShape(18.dp)) {
                                            Text("重新搜源", color = ReelColors.Paper)
                                        }
                                        Button(
                                            onClick = onOpenSources,
                                            shape = RoundedCornerShape(18.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = ReelColors.Lamp, contentColor = ReelColors.LampInk)
                                        ) {
                                            Text("管理源", fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                        is RouteState.Ready -> {
                            val activeRoute = rs.routes[rs.selectedIndex]
                            val hist = state.watchHistory
                            val resumeEp = if (hist != null && hist.positionMs > 0L) {
                                activeRoute.episodes.firstOrNull { it.index == hist.episodeIndex }
                                    ?: activeRoute.episodes.firstOrNull { it.name == hist.episodeName && hist.episodeName.isNotBlank() }
                                    ?: activeRoute.episodes.firstOrNull()
                            } else {
                                activeRoute.episodes.firstOrNull()
                            }
                            val resumePos = if (hist != null && hist.positionMs > 0L) hist.positionMs else 0L
                            Column {
                                Surface(
                                    color = ReelColors.Lamp,
                                    shape = RoundedCornerShape(24.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .lamplitPressable(scaleDown = 0.97f, hapticOnClick = true) {
                                            if (resumeEp != null) {
                                                onPlay(activeRoute, resumeEp, film.title, resumePos)
                                            }
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxSize(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = ReelColors.LampInk)
                                        Spacer(Modifier.width(6.dp))
                                        Text("播放", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = ReelColors.LampInk)
                                    }
                                }
                                if (hist != null && hist.positionMs > 0L) {
                                    val epText = hist.formattedEpisodeLabel().takeIf(String::isNotBlank)?.let { "$it · " }.orEmpty()
                                    val remText = hist.remainingText().ifBlank { "将从上次位置续播" }
                                    Text(
                                        text = "续播：$epText$remText",
                                        fontSize = 11.5.sp,
                                        color = ReelColors.Lamp,
                                        modifier = Modifier.padding(top = 6.dp)
                                    )
                                }
                            }
                        }
                        }
                    }

                    // Playback routes placed right below the Play button
                    if (ready != null && directIndices.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("播放线路", fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = ReelColors.Paper)
                            Text(
                                text = "${directIndices.size} 条直连 · 搜更多源 ›",
                                fontSize = 12.sp,
                                color = ReelColors.Lamp,
                                modifier = Modifier
                                    .clickable { viewModel.searchMoreRoutes() }
                                    .padding(vertical = 2.dp, horizontal = 4.dp)
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(directIndices) { idx ->
                                val route = ready.routes[idx]
                                SourceChip(
                                    label = route.siteName,
                                    detail = route.latencyMs?.let { "${it}ms" } ?: route.flag.takeIf(String::isNotBlank),
                                    selected = idx == ready.selectedIndex,
                                    onClick = { viewModel.selectRoute(idx) }
                                )
                            }
                        }
                    }

                    // Quick actions: Unified Follow (追剧/想看) + Offline m3u8 Cache (缓存)
                    Spacer(Modifier.height(14.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        TextButton(onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (!state.isInWatchlist && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            viewModel.toggleWatchlist()
                        }) {
                            Icon(
                                if (state.isInWatchlist) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                contentDescription = null,
                                tint = if (state.isInWatchlist) ReelColors.Lamp else ReelColors.Dim,
                                modifier = Modifier.graphicsLayer {
                                    scaleX = bookmarkScale.value
                                    scaleY = bookmarkScale.value
                                }
                            )
                            Spacer(Modifier.width(6.dp))
                            val followLabel = when {
                                state.isInWatchlist && isSeriesLike -> "已追剧"
                                isSeriesLike -> "追剧"
                                state.isInWatchlist -> "已想看"
                                else -> "想看"
                            }
                            Text(followLabel, color = if (state.isInWatchlist) ReelColors.Lamp else ReelColors.Dim)
                        }
                        TextButton(
                            onClick = { viewModel.cacheCurrentEpisode() },
                            enabled = ready != null && directIndices.isNotEmpty()
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, tint = ReelColors.Dim)
                            Spacer(Modifier.width(6.dp))
                            Text("离线缓存", color = ReelColors.Dim)
                        }
                    }
                }
            }

            // Episodes selector (when multi-episode)
            if (ready != null) {
                val activeRoute = ready.routes[ready.selectedIndex]
                if (activeRoute.episodes.size > 1) {
                    item {
                        SectionHeader("选集", "共 ${activeRoute.episodes.size} 集")
                        Spacer(Modifier.height(12.dp))
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(activeRoute.episodes, key = { it.index }) { ep ->
                                val isResumeEp = state.watchHistory?.episodeIndex == ep.index
                                Surface(
                                    color = if (isResumeEp) ReelColors.Lamp.copy(alpha = 0.16f) else ReelColors.Ink2,
                                    shape = RoundedCornerShape(4.dp),
                                    modifier = Modifier.lamplitPressable(scaleDown = 0.93f) {
                                        val pos = if (isResumeEp) state.watchHistory?.positionMs ?: 0L else 0L
                                        onPlay(activeRoute, ep, film.title, pos)
                                    }
                                ) {
                                    Text(
                                        text = ep.name,
                                        fontSize = 13.sp,
                                        color = if (isResumeEp) ReelColors.Lamp else ReelColors.Paper,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(20.dp))
                    }
                }
            }

            // External Ratings only (Douban / TMDB) — local 5-star rating removed
            if (film.primaryScore() != null || film.ratingDist != null) {
                item {
                    Column(Modifier.padding(horizontal = 20.dp)) {
                        HorizontalDivider(color = ReelColors.Line)
                        Spacer(Modifier.height(16.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            film.primaryScore()?.let { score ->
                                Column {
                                    Text("$score", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Black, fontSize = 40.sp, color = ReelColors.Paper)
                                    Text(if (film.externalRatings.douban != null) "豆瓣评分" else "TMDB 评分", fontSize = 11.5.sp, color = ReelColors.Dim)
                                }
                            }
                            film.ratingDist?.let { dist ->
                                RatingDistributionChart(dist, modifier = Modifier.weight(1f))
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        HorizontalDivider(color = ReelColors.Line)
                    }
                }
            }

            // Synopsis
            if (film.synopsis.isNotBlank()) {
                item {
                    Spacer(Modifier.height(20.dp))
                    SectionHeader("简介", film.genres.joinToString(" / "))
                    Spacer(Modifier.height(10.dp))
                    Column(
                        modifier = Modifier
                            .padding(horizontal = 20.dp)
                            .animateContentSize(animationSpec = spring(dampingRatio = 0.84f, stiffness = 380f))
                    ) {
                        Text(
                            text = film.synopsis,
                            fontSize = 14.5.sp,
                            lineHeight = 25.sp,
                            color = ReelColors.BodyText,
                            maxLines = if (synopsisExpanded) Int.MAX_VALUE else 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (synopsisExpanded) "收起" else "展开",
                            fontSize = 13.sp,
                            color = ReelColors.Lamp,
                            modifier = Modifier.padding(top = 6.dp).clickable { synopsisExpanded = !synopsisExpanded }
                        )
                    }
                }
            }
        }

        // Pinned translucent top bar that fades in smoothly as user scrolls past the backdrop
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .widthIn(max = 860.dp)
                .background(ReelColors.Ink.copy(alpha = topBarAlpha * 0.92f))
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.background(
                    Color(0x7316130F).copy(alpha = (1f - topBarAlpha) * 0.45f),
                    CircleShape
                )
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = ReelColors.Paper)
            }
            Text(
                text = film.title,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
                color = ReelColors.Paper,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(start = 6.dp, end = 16.dp)
                    .graphicsLayer { alpha = topBarAlpha }
            )
        }
        }
    }
}
