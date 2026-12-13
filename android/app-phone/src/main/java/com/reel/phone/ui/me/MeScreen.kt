package com.reel.phone.ui.me

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reel.core.data.MediaRepository
import com.reel.core.data.offline.DownloadStatus
import com.reel.core.data.offline.OfflineCacheManager
import com.reel.core.data.offline.OfflineDownloadItem
import com.reel.core.designsystem.component.PosterImage
import com.reel.core.designsystem.theme.ReelColors
import com.reel.core.model.FollowedShow
import com.reel.core.model.WatchHistory
import com.reel.phone.player.PlayerActivity
import com.reel.phone.ui.motion.lamplitPressable
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MeUiState(
    val followed: List<FollowedShow> = emptyList(),
    val history: List<WatchHistory> = emptyList(),
    val downloads: List<OfflineDownloadItem> = emptyList()
)

@HiltViewModel
class MeViewModel @Inject constructor(
    private val repository: MediaRepository,
    private val offlineCacheManager: OfflineCacheManager
) : ViewModel() {
    val state: StateFlow<MeUiState> = combine(
        repository.observeFollowedShows(),
        repository.observeContinueWatching(),
        offlineCacheManager.downloads
    ) { followed, history, downloads ->
        MeUiState(
            followed = followed,
            history = history,
            downloads = downloads
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), MeUiState())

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

    fun deleteDownload(id: String) {
        offlineCacheManager.deleteDownload(id)
    }
}

@Composable
fun MeScreen(
    onOpenSettings: () -> Unit,
    onOpenCollection: (mode: String) -> Unit,
    onOpenFilm: (String) -> Unit,
    viewModel: MeViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val progressByMediaId = remember(state.history) { state.history.associateBy { it.mediaId } }
    val updateCount = remember(state.followed) { state.followed.count { it.hasUpdate } }
    var confirmClearFollowed by remember { mutableStateOf(false) }
    var confirmClearHistory by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Ink)
            .statusBarsPadding()
    ) {
        // Top header aligned identically with Home, Library, and ShortDrama
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "我的",
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontSize = 24.sp,
                letterSpacing = 2.sp,
                color = ReelColors.Paper,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Default.Settings, contentDescription = "设置", tint = ReelColors.Paper)
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 104.dp)
        ) {
            // Section: 我追的剧
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.clickable { onOpenCollection("followed") }
                    ) {
                        Text("我追的剧", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 19.sp, color = ReelColors.Paper)
                        if (updateCount > 0) {
                            Text("$updateCount 部有更新", fontSize = 12.sp, color = ReelColors.Lamp)
                        } else if (state.followed.isNotEmpty()) {
                            Text("${state.followed.size} 部", fontSize = 12.sp, color = ReelColors.Dim)
                        }
                    }
                    if (state.followed.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "清空",
                                fontSize = 12.sp,
                                color = ReelColors.Dim,
                                modifier = Modifier
                                    .clickable { confirmClearFollowed = true }
                                    .padding(vertical = 2.dp, horizontal = 4.dp)
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clickable { onOpenCollection("followed") }
                                    .padding(vertical = 2.dp)
                            ) {
                                Text("全部", fontSize = 12.sp, color = ReelColors.Lamp)
                                Icon(Icons.Default.ChevronRight, contentDescription = "查看全部", tint = ReelColors.Lamp, modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (state.followed.isEmpty()) {
                    Text(
                        "还没有追剧或收藏。在影片详情页点击「追剧 / 想看」，更新后将优先提醒。",
                        fontSize = 13.sp,
                        color = ReelColors.Dim,
                        lineHeight = 20.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                    )
                } else {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(state.followed, key = { it.mediaId }) { show ->
                            val prog = progressByMediaId[show.mediaId]
                            Column(
                                modifier = Modifier
                                    .animateItem()
                                    .width(108.dp)
                                    .lamplitPressable(scaleDown = 0.955f) { onOpenFilm(show.mediaId) }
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
                                            .size(24.dp)
                                            .background(Color(0xB316130F), CircleShape)
                                            .clickable {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                viewModel.unfollow(show.mediaId)
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "取消追剧", tint = ReelColors.Paper, modifier = Modifier.size(13.dp))
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(show.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ReelColors.Paper, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                    }
                }
                Spacer(Modifier.height(28.dp))
            }

            // Section: 观看历史
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.clickable { onOpenCollection("history") }
                    ) {
                        Text("观看历史", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 19.sp, color = ReelColors.Paper)
                        if (state.history.isNotEmpty()) {
                            Text("${state.history.size} 部", fontSize = 12.sp, color = ReelColors.Dim)
                        }
                    }
                    if (state.history.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "清空",
                                fontSize = 12.sp,
                                color = ReelColors.Dim,
                                modifier = Modifier
                                    .clickable { confirmClearHistory = true }
                                    .padding(vertical = 2.dp, horizontal = 4.dp)
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clickable { onOpenCollection("history") }
                                    .padding(vertical = 2.dp)
                            ) {
                                Text("全部", fontSize = 12.sp, color = ReelColors.Lamp)
                                Icon(Icons.Default.ChevronRight, contentDescription = "查看全部", tint = ReelColors.Lamp, modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (state.history.isEmpty()) {
                    Text(
                        "还没有观看历史，快去刷剧吧！",
                        fontSize = 13.sp,
                        color = ReelColors.Dim,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                    )
                } else {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(state.history, key = { it.mediaId }) { h ->
                            Column(
                                modifier = Modifier
                                    .animateItem()
                                    .width(108.dp)
                                    .lamplitPressable(scaleDown = 0.955f) { onOpenFilm(h.mediaId) }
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
                                            .size(24.dp)
                                            .background(Color(0xB316130F), CircleShape)
                                            .clickable {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                viewModel.removeHistory(h.mediaId)
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "移除观看历史", tint = ReelColors.Paper, modifier = Modifier.size(13.dp))
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(h.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ReelColors.Paper, maxLines = 1, overflow = TextOverflow.Ellipsis)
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

            // Section: 离线缓存 (shown only when user has cached episodes)
            if (state.downloads.isNotEmpty()) {
                item {
                    Spacer(Modifier.height(28.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.DownloadDone, contentDescription = null, tint = ReelColors.Lamp, modifier = Modifier.size(18.dp))
                        Text("离线缓存", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 19.sp, color = ReelColors.Paper)
                        Text("${state.downloads.size} 集", fontSize = 12.sp, color = ReelColors.Dim)
                    }
                    Spacer(Modifier.height(12.dp))
                    Column(
                        modifier = Modifier.padding(horizontal = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        state.downloads.forEach { dl ->
                            Surface(
                                onClick = {
                                    if (dl.status == DownloadStatus.COMPLETED) {
                                        PlayerActivity.launch(
                                            context = context,
                                            mediaId = dl.mediaId,
                                            title = dl.title,
                                            playUrl = "file://${dl.localM3u8Path}",
                                            episodeName = dl.episodeName,
                                            isShortDrama = dl.isShortDrama
                                        )
                                    }
                                },
                                color = ReelColors.Ink2,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, ReelColors.Line),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text("${dl.title} · ${dl.episodeName}", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ReelColors.Paper, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val statusText = when (dl.status) {
                                            DownloadStatus.DOWNLOADING -> "缓存中 ${(dl.progress * 100).toInt()}%"
                                            DownloadStatus.COMPLETED -> "已完成 · ${String.format("%.1f MB", dl.sizeBytes / (1024.0 * 1024.0))} · 点击离线播放"
                                            DownloadStatus.FAILED -> "缓存失败"
                                        }
                                        Text(statusText, fontSize = 11.5.sp, color = if (dl.status == DownloadStatus.COMPLETED) ReelColors.Lamp else ReelColors.Dim)
                                    }
                                    IconButton(onClick = { viewModel.deleteDownload(dl.id) }, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Default.Close, contentDescription = "删除缓存", tint = ReelColors.Faint, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmClearFollowed) {
        AlertDialog(
            onDismissRequest = { confirmClearFollowed = false },
            containerColor = ReelColors.Ink2,
            title = { Text("清空「我追的剧」？", fontFamily = FontFamily.Serif, color = ReelColors.Paper) },
            text = { Text("将移除全部 ${state.followed.size} 部追剧与想看记录，此操作不可撤销。", color = ReelColors.BodyText, fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.clearAllFollowed()
                    confirmClearFollowed = false
                }) { Text("确认清空", color = ReelColors.Lamp, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearFollowed = false }) { Text("取消", color = ReelColors.Dim) }
            }
        )
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            containerColor = ReelColors.Ink2,
            title = { Text("清空「观看历史」？", fontFamily = FontFamily.Serif, color = ReelColors.Paper) },
            text = { Text("将移除全部 ${state.history.size} 条观看历史记录，此操作不可撤销。", color = ReelColors.BodyText, fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.clearAllHistory()
                    confirmClearHistory = false
                }) { Text("确认清空", color = ReelColors.Lamp, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) { Text("取消", color = ReelColors.Dim) }
            }
        )
    }
}
