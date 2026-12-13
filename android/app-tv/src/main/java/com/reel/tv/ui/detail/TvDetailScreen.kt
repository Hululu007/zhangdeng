package com.reel.tv.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import coil3.compose.AsyncImage
import com.reel.core.designsystem.theme.ReelColors
import com.reel.tv.ui.components.TvActionButton
import com.reel.tv.ui.components.TvFilmPosterImage
import com.reel.tv.ui.components.TvFocusCard
import com.reel.tv.ui.components.TvFontFamily
import com.reel.tv.ui.components.TvMetaPill
import com.reel.tv.ui.components.TvOverscanPadding
import com.reel.tv.ui.components.TvSectionTitle
import com.reel.tv.ui.components.TvSerifFontFamily
import com.reel.tv.ui.components.rememberTvImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Infuse-inspired TV Detail screen:
 * - Full-bleed cinema backdrop + sharp 2:3 poster + frosted metadata pills + 24sp+ body
 * - Auto-focus on Play button
 * - 2-step Route Switcher dialog right next to Play
 * - 1-step Down to crisp horizontal episode strip (with 20-ep chunk tabs) — zero bottom clipping
 */
@Composable
fun TvDetailScreen(
    mediaId: String,
    onPlayEpisode: (mediaId: String, routeIndex: Int, episodeIndex: Int) -> Unit,
    onBack: () -> Unit,
    viewModel: TvDetailViewModel = hiltViewModel()
) {
    LaunchedEffect(mediaId) { viewModel.load(mediaId) }
    val state by viewModel.uiState.collectAsState()
    val media = state.media
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val playButtonFocusRequester = remember { FocusRequester() }
    var showRoutePicker by remember { mutableStateOf(false) }

    LaunchedEffect(media?.id) {
        if (media != null) {
            delay(80L)
            runCatching { playButtonFocusRequester.requestFocus() }
        }
    }

    fun scrollToTop() {
        scope.launch { listState.animateScrollToItem(0) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Ink)
    ) {
        val hdBackdropReq = rememberTvImageRequest(media?.backdropUrl, media?.posterReferer, 1280, 720, upgradeToHd = true)
        val fallbackPosterBgReq = rememberTvImageRequest(media?.posterUrl, media?.posterReferer, 720, 1080, upgradeToHd = true)

        if (hdBackdropReq != null) {
            AsyncImage(
                model = hdBackdropReq,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.72f,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            0.0f to ReelColors.Ink.copy(alpha = 0.96f),
                            0.48f to ReelColors.Ink.copy(alpha = 0.78f),
                            1.0f to ReelColors.Ink.copy(alpha = 0.32f)
                        )
                    )
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0x4416130F),
                            0.62f to Color(0xCC16130F),
                            1.0f to ReelColors.Ink
                        )
                    )
            )
        } else if (fallbackPosterBgReq != null) {
            AsyncImage(
                model = fallbackPosterBgReq,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.56f,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            0.0f to Color(0xAA16130F),
                            0.42f to Color(0x6616130F),
                            0.78f to Color(0x2216130F),
                            1.0f to Color(0x1816130F)
                        )
                    )
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0x3316130F),
                            0.60f to Color(0xBB16130F),
                            1.0f to ReelColors.Ink
                        )
                    )
            )
        }

        if (media == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = if (state.loading) "正在加载详情..." else state.statusNote.ifBlank { "未找到影片" },
                    color = ReelColors.Dim,
                    fontFamily = TvFontFamily,
                    fontSize = 26.sp
                )
            }
            return@Box
        }

        val currentRoute = state.routes.getOrNull(state.selectedRouteIndex)
        val episodes = currentRoute?.episodes.orEmpty()
        val chunks = EpisodeRangeChunker.chunk(episodes.size, pageSize = 20)
        val activeChunk = chunks.getOrNull(state.selectedChunkIndex) ?: (0 until episodes.size)
        val resumeIdx = state.watchHistory?.episodeIndex?.coerceIn(0, (episodes.size - 1).coerceAtLeast(0)) ?: 0

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = TvOverscanPadding.Horizontal,
                end = TvOverscanPadding.Horizontal,
                top = TvOverscanPadding.Vertical + 10.dp,
                bottom = TvOverscanPadding.BottomSafe
            ),
            verticalArrangement = Arrangement.spacedBy(28.dp)
        ) {
            // Infuse Hero Metadata Row
            item(key = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(36.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    TvFilmPosterImage(
                        url = media.posterUrl ?: media.backdropUrl,
                        title = media.title,
                        referer = media.posterReferer,
                        targetWidth = 440,
                        targetHeight = 660,
                        modifier = Modifier
                            .width(220.dp)
                            .height(330.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.5.dp, ReelColors.Line, RoundedCornerShape(12.dp))
                    )

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text(
                            text = media.title,
                            color = ReelColors.Paper,
                            fontFamily = TvSerifFontFamily,
                            fontWeight = FontWeight.Black,
                            fontSize = 44.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )

                        // Frosted glass metadata pills
                        val pills = listOfNotNull(
                            media.externalRatings.douban?.let { "豆瓣 %.1f".format(it) }
                                ?: media.externalRatings.tmdb?.let { "TMDB %.1f".format(it) },
                            media.year?.toString(),
                            media.region.takeIf(String::isNotBlank),
                            media.formattedDuration().takeIf(String::isNotBlank),
                            if (state.routes.isNotEmpty()) "${state.routes.size} 条线路" else null
                        )
                        if (pills.isNotEmpty()) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                pills.take(5).forEachIndexed { idx, pill ->
                                    TvMetaPill(text = pill, highlighted = idx == 0)
                                }
                            }
                        }

                        if (media.synopsis.isNotBlank()) {
                            Text(
                                text = media.synopsis,
                                color = ReelColors.BodyText,
                                fontFamily = TvFontFamily,
                                fontSize = 22.sp,
                                lineHeight = 32.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (media.cast.isNotEmpty()) {
                            Text(
                                text = "主演：${media.cast.take(5).joinToString(" · ")}",
                                color = ReelColors.Dim,
                                fontFamily = TvFontFamily,
                                fontSize = 20.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Spacer(Modifier.height(4.dp))
                        // Primary action bar: Play -> 2-step Route Picker -> Follow -> Watched
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            val playLabel = if (state.watchHistory != null) {
                                "▶ 继续 ${state.watchHistory!!.formattedEpisodeLabel()}".trim()
                            } else {
                                "▶ 立即播放"
                            }
                            TvActionButton(
                                text = playLabel,
                                primary = true,
                                modifier = Modifier.focusRequester(playButtonFocusRequester),
                                onFocused = ::scrollToTop,
                                onClick = {
                                    if (episodes.isNotEmpty()) {
                                        onPlayEpisode(media.id, state.selectedRouteIndex, resumeIdx)
                                    }
                                }
                            )
                            if (state.routes.isNotEmpty()) {
                                val routeName = currentRoute?.siteName?.ifBlank { "线路 ${state.selectedRouteIndex + 1}" } ?: "切换线路"
                                TvActionButton(
                                    text = "⇄ $routeName",
                                    onFocused = ::scrollToTop,
                                    onClick = { showRoutePicker = true }
                                )
                            }
                            TvActionButton(
                                text = if (state.isInWatchlist) "★ 已追剧" else "☆ 追剧",
                                onFocused = ::scrollToTop,
                                onClick = viewModel::toggleWatchlist
                            )
                            TvActionButton(
                                text = if (state.isWatched) "✓ 已看过" else "看过",
                                onFocused = ::scrollToTop,
                                onClick = viewModel::toggleWatched
                            )
                        }
                    }
                }
            }

            if (state.statusNote.isNotBlank()) {
                item(key = "status") {
                    Text(text = state.statusNote, color = ReelColors.Lamp, fontFamily = TvFontFamily, fontSize = 22.sp)
                }
            }

            // Single-row crisp horizontal episode strip (1-step down from Play, zero bottom cutoff)
            if (episodes.isNotEmpty()) {
                item(key = "episodes") {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            TvSectionTitle(title = "选集", subtitle = "共 ${episodes.size} 集")
                            if (chunks.size > 1) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    itemsIndexed(chunks) { idx, range ->
                                        TvActionButton(
                                            text = EpisodeRangeChunker.formatLabel(range),
                                            primary = idx == state.selectedChunkIndex,
                                            onClick = { viewModel.selectChunk(idx) }
                                        )
                                    }
                                }
                            }
                        }

                        val slice = episodes.slice(activeChunk)
                        LazyRow(
                            contentPadding = PaddingValues(vertical = 12.dp, horizontal = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            itemsIndexed(slice) { offset, ep ->
                                val globalIdx = activeChunk.first + offset
                                val isResumeEp = state.watchHistory?.episodeIndex == globalIdx
                                TvFocusCard(
                                    onClick = { onPlayEpisode(media.id, state.selectedRouteIndex, globalIdx) },
                                    containerColor = if (isResumeEp) Color(0xFF2E2417) else ReelColors.Ink2,
                                    focusedScale = 1.08f,
                                    dimUnfocusedAlpha = 0.88f,
                                    modifier = Modifier
                                        .width(186.dp)
                                        .height(74.dp)
                                ) { isFocused ->
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text(
                                            text = (if (isResumeEp) "▶ " else "") + ep.name.ifBlank { "第 ${globalIdx + 1} 集" },
                                            color = when {
                                                isFocused -> ReelColors.Lamp
                                                isResumeEp -> ReelColors.Lamp
                                                else -> ReelColors.Paper
                                            },
                                            fontFamily = TvFontFamily,
                                            fontSize = 24.sp,
                                            fontWeight = if (isFocused || isResumeEp) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(horizontal = 14.dp)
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

    // 2-step Route Picker Dialog (clean vertical list, instant switch)
    if (showRoutePicker) {
        Dialog(onDismissRequest = { showRoutePicker = false }) {
            Column(
                modifier = Modifier
                    .width(560.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(ReelColors.Ink2)
                    .border(2.dp, ReelColors.Lamp.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                    .padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                TvSectionTitle(title = "选择播放线路", subtitle = "${state.routes.size} 条可用")
                LazyColumn(
                    modifier = Modifier.height(360.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    itemsIndexed(state.routes) { idx, route ->
                        val label = listOf(route.siteName, route.flag)
                            .filter(String::isNotBlank)
                            .distinct()
                            .joinToString(" · ")
                            .ifBlank { "线路 ${idx + 1}" }
                        TvActionButton(
                            text = "$label  (${route.episodes.size} 集)",
                            primary = idx == state.selectedRouteIndex,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                viewModel.selectRoute(idx)
                                showRoutePicker = false
                            }
                        )
                    }
                }
            }
        }
    }
}
