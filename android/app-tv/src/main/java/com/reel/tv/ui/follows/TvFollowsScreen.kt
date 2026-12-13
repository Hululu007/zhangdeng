package com.reel.tv.ui.follows

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.delay
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import com.reel.core.designsystem.theme.ReelColors
import com.reel.core.model.FollowedShow
import com.reel.core.model.WatchHistory
import com.reel.tv.ui.components.TvActionButton
import com.reel.tv.ui.components.TvFilmPosterImage
import com.reel.tv.ui.components.TvFocusCard
import com.reel.tv.ui.components.TvFontFamily
import com.reel.tv.ui.components.TvOverscanPadding
import com.reel.tv.ui.components.TvSectionTitle
import com.reel.tv.ui.components.TvSerifFontFamily

@Composable
fun TvFollowsScreen(
    enterContentTick: Int = 0,
    onOpenDetail: (String) -> Unit,
    onResumePlay: (WatchHistory) -> Unit,
    viewModel: TvFollowsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsState()
    var longPressedFollow by remember { mutableStateOf<FollowedShow?>(null) }
    val firstItemFocusRequester = remember { FocusRequester() }

    LaunchedEffect(enterContentTick) {
        if (enterContentTick > 0) {
            repeat(5) {
                delay(45L)
                if (runCatching { firstItemFocusRequester.requestFocus() }.isSuccess) return@LaunchedEffect
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Ink)
            .padding(
                start = 28.dp,
                end = TvOverscanPadding.Horizontal,
                top = TvOverscanPadding.Vertical
            ),
        verticalArrangement = Arrangement.spacedBy(22.dp)
    ) {
        TvSectionTitle(title = "追剧与记录", subtitle = "按菜单键可取消追剧")

        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            TvFollowsTab.entries.forEach { tab ->
                TvActionButton(
                    text = tab.label,
                    primary = tab == state.selectedTab,
                    modifier = if (tab == TvFollowsTab.FOLLOWED) Modifier.focusRequester(firstItemFocusRequester) else Modifier,
                    onClick = { viewModel.selectTab(tab) }
                )
            }
        }

        when (state.selectedTab) {
            TvFollowsTab.FOLLOWED -> {
                if (state.followed.isEmpty()) {
                    Text("还没有追剧记录，在影片详情页点击「追剧」即可收藏", color = ReelColors.Dim, fontFamily = TvFontFamily, fontSize = 24.sp)
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(5),
                        contentPadding = PaddingValues(top = 12.dp, bottom = TvOverscanPadding.BottomSafe, start = 6.dp, end = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(22.dp),
                        verticalArrangement = Arrangement.spacedBy(28.dp)
                    ) {
                        items(state.followed, key = { it.mediaId }) { show ->
                            Column(modifier = Modifier.width(192.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                TvFocusCard(
                                    onClick = { onOpenDetail(show.mediaId) },
                                    onMenuClick = { longPressedFollow = show },
                                    modifier = Modifier.width(192.dp).height(288.dp)
                                ) {
                                    Box(Modifier.fillMaxSize()) {
                                        TvFilmPosterImage(
                                            url = show.posterUrl,
                                            title = show.title,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                        if (show.hasUpdate) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .padding(8.dp)
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(ReelColors.LiveRed)
                                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                                            ) {
                                                Text("更新", color = ReelColors.Paper, fontFamily = TvFontFamily, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                                Text(show.title, color = ReelColors.Paper, fontFamily = TvFontFamily, fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            TvFollowsTab.HISTORY -> {
                if (state.history.isEmpty()) {
                    Text("暂无观看历史", color = ReelColors.Dim, fontFamily = TvFontFamily, fontSize = 24.sp)
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        contentPadding = PaddingValues(top = 12.dp, bottom = TvOverscanPadding.BottomSafe, start = 6.dp, end = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                        verticalArrangement = Arrangement.spacedBy(24.dp)
                    ) {
                        items(state.history, key = { it.mediaId }) { h ->
                            TvFocusCard(
                                onClick = { onResumePlay(h) },
                                modifier = Modifier.width(340.dp).height(192.dp)
                            ) {
                                Box(Modifier.fillMaxSize()) {
                                    TvFilmPosterImage(
                                        url = h.backdropUrl ?: h.posterUrl,
                                        title = h.title,
                                        targetWidth = 640,
                                        targetHeight = 360,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    Column(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .fillMaxWidth()
                                            .background(ReelColors.Ink.copy(alpha = 0.88f))
                                            .padding(14.dp)
                                    ) {
                                        Text(h.title, color = ReelColors.Paper, fontFamily = TvFontFamily, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${h.formattedEpisodeLabel()} · ${h.remainingText()}".trim(' ', '·'), color = ReelColors.Dim, fontFamily = TvFontFamily, fontSize = 18.sp, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            TvFollowsTab.WATCHED -> {
                if (state.diary.isEmpty()) {
                    Text("还没有标记看过的影片", color = ReelColors.Dim, fontFamily = TvFontFamily, fontSize = 24.sp)
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(5),
                        contentPadding = PaddingValues(top = 12.dp, bottom = TvOverscanPadding.BottomSafe, start = 6.dp, end = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(22.dp),
                        verticalArrangement = Arrangement.spacedBy(28.dp)
                    ) {
                        items(state.diary, key = { it.id }) { entry ->
                            Column(modifier = Modifier.width(192.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                TvFocusCard(
                                    onClick = { onOpenDetail(entry.mediaId) },
                                    modifier = Modifier.width(192.dp).height(288.dp)
                                ) {
                                    TvFilmPosterImage(
                                        url = entry.posterUrl,
                                        title = entry.title,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                Text(entry.title, color = ReelColors.Paper, fontFamily = TvFontFamily, fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(entry.watchedDate, color = ReelColors.Dim, fontFamily = TvFontFamily, fontSize = 18.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    longPressedFollow?.let { show ->
        Dialog(onDismissRequest = { longPressedFollow = null }) {
            Column(
                modifier = Modifier
                    .width(420.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(ReelColors.Ink2)
                    .border(2.dp, ReelColors.Lamp.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                    .padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(show.title, color = ReelColors.Paper, fontFamily = TvSerifFontFamily, fontWeight = FontWeight.Bold, fontSize = 28.sp, maxLines = 1)
                TvActionButton(
                    text = "进入详情",
                    primary = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        longPressedFollow = null
                        onOpenDetail(show.mediaId)
                    }
                )
                TvActionButton(
                    text = "取消追剧",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        viewModel.removeFollowed(show.mediaId)
                        longPressedFollow = null
                        runCatching { firstItemFocusRequester.requestFocus() }
                    }
                )
            }
        }
    }
}
