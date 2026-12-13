package com.reel.phone.ui.shortdrama

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reel.core.data.MediaRepository
import com.reel.core.designsystem.component.CinemaEmptyState
import com.reel.core.designsystem.component.PosterCard
import com.reel.core.designsystem.theme.ReelColors
import com.reel.core.model.MediaItem
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ShortDramaViewModel @Inject constructor(
    private val repository: MediaRepository
) : ViewModel() {
    val allItems: StateFlow<List<MediaItem>> = repository.observeAllShortDramas(2000)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()
    private var autoRefreshed = false
    private var refreshRound = 0

    fun refreshIfNeeded() {
        if (autoRefreshed) return
        autoRefreshed = true
        if (allItems.value.size < 15) {
            refreshShortDramas()
        }
    }

    fun refreshShortDramas() {
        if (_refreshing.value) return
        refreshRound++
        val pages = (5 + (refreshRound - 1) * 3).coerceAtMost(14)
        val maxItems = (150 + (refreshRound - 1) * 90).coerceAtMost(420)
        viewModelScope.launch {
            _refreshing.value = true
            runCatching { repository.refreshShortDramasFromSources(pagesPerSite = pages, maxItemsPerSite = maxItems) }
            _refreshing.value = false
        }
    }
}

@Composable
fun ShortDramaScreen(
    onOpenFilm: (String) -> Unit,
    onOpenSearch: () -> Unit,
    viewModel: ShortDramaViewModel = hiltViewModel()
) {
    val displayed by viewModel.allItems.collectAsState()
    val refreshing by viewModel.refreshing.collectAsState()

    LaunchedEffect(Unit) { viewModel.refreshIfNeeded() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Ink)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "短剧",
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontSize = 24.sp,
                letterSpacing = 2.sp,
                color = ReelColors.Paper,
                modifier = Modifier.weight(1f)
            )
            if (displayed.isNotEmpty()) {
                Text(
                    text = "${displayed.size} 部",
                    fontSize = 12.sp,
                    color = ReelColors.Dim,
                    modifier = Modifier.padding(end = 4.dp)
                )
                val refreshSpin = if (refreshing) {
                    val infinite = rememberInfiniteTransition(label = "sd_refresh_spin")
                    infinite.animateFloat(
                        initialValue = 0f,
                        targetValue = 360f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(durationMillis = 850, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart
                        ),
                        label = "sd_refresh_angle"
                    ).value
                } else {
                    0f
                }
                IconButton(onClick = { viewModel.refreshShortDramas() }) {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = "刷新短剧",
                        tint = if (refreshing) ReelColors.Lamp else ReelColors.Paper,
                        modifier = Modifier.graphicsLayer { rotationZ = refreshSpin }
                    )
                }
                IconButton(onClick = onOpenSearch) {
                    Icon(Icons.Default.Search, contentDescription = "搜索短剧", tint = ReelColors.Paper)
                }
            }
        }

        if (displayed.isEmpty()) {
            CinemaEmptyState(
                icon = Icons.Default.PlayCircle,
                title = if (refreshing) "正在拉取短剧…" else "短剧空空如也",
                subtitle = if (refreshing) "请稍候，正在从已启用的影视源拉取短剧" else "前往「我的 → 影视源设置」导入配置源后，短剧内容会自动呈现于此"
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 104.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 104.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(displayed, key = { "sd:${it.id}" }) { f ->
                    PosterCard(
                        title = f.title,
                        subtitle = f.remarks.ifBlank { "短剧" },
                        posterUrl = f.posterUrl,
                        badge = f.remarks.takeIf(String::isNotBlank),
                        cloudBadge = false,
                        referer = f.posterReferer,
                        width = 112.dp,
                        onClick = { onOpenFilm(f.id) },
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
    }
}
