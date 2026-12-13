package com.reel.phone.ui.me

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reel.core.data.MediaRepository
import com.reel.core.designsystem.component.PosterImage
import com.reel.core.designsystem.theme.ReelColors
import com.reel.core.model.FollowedShow
import com.reel.core.model.WatchHistory
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MeCollectionUiState(
    val followed: List<FollowedShow> = emptyList(),
    val history: List<WatchHistory> = emptyList()
)

@HiltViewModel
class MeCollectionViewModel @Inject constructor(
    private val repository: MediaRepository
) : ViewModel() {
    val state: StateFlow<MeCollectionUiState> = combine(
        repository.observeFollowedShows(),
        repository.observeContinueWatching(limit = 500)
    ) { followed, history ->
        MeCollectionUiState(followed = followed, history = history)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), MeCollectionUiState())

    fun unfollow(mediaId: String) {
        viewModelScope.launch { repository.unfollowShow(mediaId) }
    }

    fun clearAllFollowed() {
        viewModelScope.launch { repository.clearFollowedShows() }
    }

    fun removeHistory(mediaId: String) {
        viewModelScope.launch { repository.removeContinueWatching(mediaId) }
    }

    fun clearAllHistory() {
        viewModelScope.launch { repository.clearWatchHistory() }
    }
}

@Composable
fun MeCollectionScreen(
    mode: String, // "followed" | "history"
    onBack: () -> Unit,
    onOpenFilm: (String) -> Unit,
    viewModel: MeCollectionViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsState()
    val isFollowed = mode == "followed"
    val title = if (isFollowed) "我追的剧" else "观看历史"
    val count = if (isFollowed) state.followed.size else state.history.size
    val progressByMediaId = remember(state.history) { state.history.associateBy { it.mediaId } }
    var confirmClear by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Ink)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = ReelColors.Paper)
            }
            Text(
                text = title,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 19.sp,
                color = ReelColors.Paper,
                modifier = Modifier.weight(1f)
            )
            if (count > 0) {
                Text(
                    text = "$count 部",
                    fontSize = 12.sp,
                    color = ReelColors.Dim,
                    modifier = Modifier.padding(end = 8.dp)
                )
                TextButton(onClick = { confirmClear = true }) {
                    Text("清空", color = ReelColors.Dim, fontSize = 13.sp)
                }
            }
        }

        if (count == 0) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 28.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isFollowed) {
                        "还没有追剧或收藏，在影片详情页点击「追剧 / 想看」即可加入。"
                    } else {
                        "还没有观看历史，快去刷剧吧！"
                    },
                    fontSize = 14.sp,
                    color = ReelColors.Dim,
                    lineHeight = 22.sp
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 104.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 40.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                if (isFollowed) {
                    items(state.followed, key = { "col:followed:${it.mediaId}" }) { show ->
                        val prog = progressByMediaId[show.mediaId]
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenFilm(show.mediaId) }
                        ) {
                            Box {
                                PosterImage(
                                    url = show.posterUrl,
                                    contentDescription = show.title,
                                    badge = if (show.hasUpdate) "有更新" else show.latestRemarks.takeIf(String::isNotBlank),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(4.dp)
                                        .size(20.dp)
                                        .background(Color(0xB316130F), CircleShape)
                                        .clickable { viewModel.unfollow(show.mediaId) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "取消追剧", tint = ReelColors.Paper, modifier = Modifier.size(12.dp))
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = show.title,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = ReelColors.Paper,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val sub = when {
                                prog != null && prog.formattedEpisodeLabel().isNotBlank() -> "看到 ${prog.formattedEpisodeLabel()}"
                                prog != null && prog.positionMs > 0L -> prog.remainingText().ifBlank { "可续播" }
                                else -> show.latestRemarks.ifBlank { show.lastKnownRemarks }.ifBlank { show.year?.toString().orEmpty() }
                            }
                            if (sub.isNotBlank()) {
                                Text(
                                    text = sub,
                                    fontSize = 11.sp,
                                    color = if (show.hasUpdate || prog != null) ReelColors.Lamp else ReelColors.Dim,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                } else {
                    items(state.history, key = { "col:history:${it.mediaId}" }) { h ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenFilm(h.mediaId) }
                        ) {
                            Box {
                                PosterImage(
                                    url = h.posterUrl ?: h.backdropUrl,
                                    contentDescription = h.title,
                                    badge = h.formattedEpisodeLabel().takeIf(String::isNotBlank),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(4.dp)
                                        .size(20.dp)
                                        .background(Color(0xB316130F), CircleShape)
                                        .clickable { viewModel.removeHistory(h.mediaId) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "移除观看历史", tint = ReelColors.Paper, modifier = Modifier.size(12.dp))
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = h.title,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = ReelColors.Paper,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = h.remainingText().ifBlank { "已观看" },
                                fontSize = 11.sp,
                                color = ReelColors.Dim,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = ReelColors.Ink2,
            title = { Text("清空「$title」？", fontFamily = FontFamily.Serif, color = ReelColors.Paper) },
            text = {
                Text(
                    if (isFollowed) "将移除全部 $count 部追剧与想看记录，此操作不可撤销。"
                    else "将移除全部 $count 条观看历史记录，此操作不可撤销。",
                    color = ReelColors.BodyText,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (isFollowed) viewModel.clearAllFollowed() else viewModel.clearAllHistory()
                    confirmClear = false
                }) { Text("确认清空", color = ReelColors.Lamp, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消", color = ReelColors.Dim) }
            }
        )
    }
}
