package com.reel.phone.ui.home

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import com.reel.core.data.MediaRepository
import com.reel.core.designsystem.component.*
import com.reel.core.designsystem.theme.ReelColors
import com.reel.core.model.HomeSectionDefaults
import com.reel.core.model.HomeSectionPref
import com.reel.core.model.HomeSections
import com.reel.core.model.MediaItem
import com.reel.core.model.WatchHistory
import com.reel.phone.BuildConfig
import com.reel.phone.ui.motion.LamplitMotion
import com.reel.phone.ui.motion.lamplitPressable
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class HomeUiState(
    val sectionsLoaded: Boolean = false,
    val refreshing: Boolean = false,
    val pendingRecheckCount: Int = 0,
    val cooldownSiteCount: Int = 0,
    val sections: HomeSections = HomeSections(),
    val sectionPrefs: List<HomeSectionPref> = HomeSectionDefaults.DEFAULT_SECTIONS,
    val continueWatching: List<WatchHistory> = emptyList(),
    val globalTrending: List<MediaItem> = emptyList(),
    val globalTrendingSource: String = "TMDB"
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repository: MediaRepository
) : ViewModel() {
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()
    private var refreshRunning = false
    private var lastRefreshAtMs = 0L

    init {
        viewModelScope.launch {
            repository.observeContinueWatching().collect { list ->
                _state.update { it.copy(continueWatching = list) }
            }
        }
        viewModelScope.launch {
            repository.observeHomeSectionPrefs().collect { prefs ->
                _state.update { it.copy(sectionPrefs = prefs) }
            }
        }
        viewModelScope.launch {
            repository.observeGlobalTrending().collect { (list, src) ->
                if (list.isNotEmpty()) {
                    _state.update { it.copy(globalTrending = list, globalTrendingSource = src) }
                }
            }
        }
        // Cache-first: renders local Room aggregated cache immediately (Appendix §2)
        viewModelScope.launch {
            repository.observeHomeSections().collect { sections ->
                val prevConfigId = _state.value.sections.activeConfigId
                _state.update { it.copy(sectionsLoaded = true, sections = sections) }
                if (sections.hasSource && sections.activeConfigId != null && sections.activeConfigId != prevConfigId) {
                    refreshInBackground(manualRefresh = prevConfigId != null)
                }
            }
        }
    }

    fun removeContinueWatching(mediaId: String) {
        viewModelScope.launch {
            repository.removeContinueWatching(mediaId)
        }
    }

    fun refreshIfStale() {
        val now = System.currentTimeMillis()
        if (_state.value.sections.hasSource && lastRefreshAtMs > 0L && now - lastRefreshAtMs >= 30 * 60_000L) {
            refreshInBackground(manualRefresh = false, silent = true)
        }
    }

    fun refreshInBackground(manualRefresh: Boolean = false, silent: Boolean = false) {
        if (refreshRunning && !manualRefresh) return
        refreshRunning = true
        lastRefreshAtMs = System.currentTimeMillis()
        viewModelScope.launch {
            if (!silent) {
                _state.update { it.copy(refreshing = true) }
            }
            val result = runCatching {
                repository.refreshHomeInBackground(
                    defaultTmdbApiKey = BuildConfig.TMDB_API_KEY,
                    manualRefresh = manualRefresh,
                    onFirstBatchReady = {
                        // Stop spinner immediately as soon as first batch of playable results streams into Room
                        _state.update { it.copy(refreshing = false) }
                    }
                )
            }.getOrDefault(MediaRepository.HomeRefreshResult())
            refreshRunning = false
            _state.update {
                it.copy(
                    refreshing = false,
                    pendingRecheckCount = result.pendingRecheckCount,
                    cooldownSiteCount = repository.getCooldownSiteKeys().size,
                    globalTrending = result.globalTrending,
                    globalTrendingSource = result.globalTrendingSource
                )
            }
        }
    }
}

@Composable
fun HomeScreen(
    onOpenFilm: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenSection: (sectionKey: String, title: String) -> Unit,
    onResumeHistory: (WatchHistory) -> Unit,
    viewModel: HomeViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsState()
    val sections = state.sections
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshIfStale()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Avoid 1-frame flash of empty Import Guide before Room emits initial state
    if (!state.sectionsLoaded) {
        Box(modifier = Modifier.fillMaxSize().background(ReelColors.Ink))
        return
    }

    // Cold start with no sources imported: show Import Guide ONLY, never fill with TMDB (Appendix §5)
    if (!sections.hasSource) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(ReelColors.Ink)
                .statusBarsPadding()
                .padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.Start
        ) {
            Spacer(Modifier.height(96.dp))
            Text(
                "掌灯",
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Black,
                fontSize = 38.sp,
                letterSpacing = 5.sp,
                color = ReelColors.Paper
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "静候好片，为你掌一盏放映灯。",
                fontFamily = FontFamily.Serif,
                fontSize = 15.5.sp,
                letterSpacing = 0.5.sp,
                color = ReelColors.Lamp
            )
            Spacer(Modifier.weight(1f))
            Text(
                "本应用不内置任何影视或直播资源，导入自定义影视源配置即可开始看片。",
                fontSize = 13.5.sp,
                lineHeight = 22.sp,
                color = ReelColors.Dim
            )
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = onOpenSources,
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(containerColor = ReelColors.Lamp, contentColor = ReelColors.LampInk),
                contentPadding = PaddingValues(horizontal = 28.dp, vertical = 13.dp)
            ) {
                Text("导入影视源", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
            Spacer(Modifier.height(136.dp))
        }
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Ink),
        contentPadding = PaddingValues(bottom = 104.dp)
    ) {
        // Top AppBar + Section 1: 继续观看 wrapped in full-bleed atmospheric backdrop wall reaching top of screen
        item(key = "top_and_continue_watching") {
            val cwListState = rememberLazyListState()
            val activeCwIndex by remember(state.continueWatching.size) {
                derivedStateOf {
                    val idx = cwListState.firstVisibleItemIndex
                    if (cwListState.firstVisibleItemScrollOffset > 140 && idx + 1 < state.continueWatching.size) {
                        idx + 1
                    } else {
                        idx.coerceIn(0, (state.continueWatching.lastIndex).coerceAtLeast(0))
                    }
                }
            }
            val activeCw = state.continueWatching.getOrNull(activeCwIndex)
            val isWideScreen = LocalConfiguration.current.screenWidthDp >= 600
            val context = LocalContext.current
            val hasWideBackdrop = !activeCw?.backdropUrl.isNullOrBlank()
            val rawHeroUrl = if (hasWideBackdrop) activeCw?.backdropUrl else activeCw?.posterUrl
            val heroImageRequest = remember(rawHeroUrl, hasWideBackdrop, isWideScreen) {
                if (rawHeroUrl.isNullOrBlank()) {
                    null
                } else {
                    val upgraded = upgradeHomeHeroUrl(rawHeroUrl)
                    val headers = NetworkHeaders.Builder().apply {
                        add("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                        if (upgraded.contains("doubanio.com", ignoreCase = true)) {
                            add("Referer", "https://movie.douban.com/")
                        }
                    }.build()
                    val (reqW, reqH) = if (hasWideBackdrop) 1600 to 900 else 720 to 1080
                    ImageRequest.Builder(context)
                        .data(upgraded)
                        .size(reqW, reqH)
                        .crossfade(true)
                        .httpHeaders(headers)
                        .memoryCachePolicy(CachePolicy.ENABLED)
                        .diskCachePolicy(CachePolicy.ENABLED)
                        .build()
                }
            }

            Box(modifier = Modifier.fillMaxWidth()) {
                Crossfade(
                    targetState = Triple(heroImageRequest, hasWideBackdrop, isWideScreen),
                    animationSpec = tween(LamplitMotion.HERO_CROSSFADE_MS, easing = LamplitMotion.CinemaEasing),
                    modifier = Modifier.matchParentSize(),
                    label = "home_hero_backdrop_crossfade"
                ) { (req, wide, wideScreen) ->
                    if (req != null) {
                        if (wide || !wideScreen) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                AsyncImage(
                                    model = req,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    alignment = if (wide) Alignment.Center else Alignment.TopCenter,
                                    alpha = if (wide) 0.56f else 0.52f,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.verticalGradient(
                                                colorStops = arrayOf(
                                                    0.0f to Color(0x6616130F),
                                                    0.35f to Color(0x5516130F),
                                                    0.78f to Color(0xCC16130F),
                                                    1.0f to ReelColors.Ink
                                                )
                                            )
                                        )
                                )
                            }
                        } else {
                            // Wide Pad / foldable with only a vertical 2:3 poster:
                            // Use a seamless warm obsidian ambient stage with zero hard vertical seams
                            // so every Continue Watching card and its title stays crisp and readable.
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            colorStops = arrayOf(
                                                0.0f to Color(0xFF231C14),
                                                0.55f to Color(0xFF1B1611),
                                                1.0f to ReelColors.Ink
                                            )
                                        )
                                    )
                            )
                        }
                    }
                }

                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .statusBarsPadding()
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "掌灯",
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Black,
                            fontSize = 24.sp,
                            letterSpacing = 2.sp,
                            color = ReelColors.Paper
                        )
                        Spacer(Modifier.weight(1f))
                        if (!state.refreshing && state.pendingRecheckCount > 0) {
                            Text(
                                text = "待复检 ${state.pendingRecheckCount} 部",
                                fontSize = 11.sp,
                                color = ReelColors.Dim,
                                modifier = Modifier
                                    .clickable { viewModel.refreshInBackground(manualRefresh = true) }
                                    .padding(end = 8.dp)
                            )
                        }
                        val refreshSpin = if (state.refreshing) {
                            val infinite = rememberInfiniteTransition(label = "home_refresh_spin")
                            infinite.animateFloat(
                                initialValue = 0f,
                                targetValue = 360f,
                                animationSpec = infiniteRepeatable(
                                    animation = tween(durationMillis = 850, easing = LinearEasing),
                                    repeatMode = RepeatMode.Restart
                                ),
                                label = "home_refresh_angle"
                            ).value
                        } else {
                            0f
                        }
                        IconButton(onClick = { viewModel.refreshInBackground(manualRefresh = true) }) {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = "刷新与体检",
                                tint = if (state.refreshing) ReelColors.Lamp else ReelColors.Paper,
                                modifier = Modifier.graphicsLayer { rotationZ = refreshSpin }
                            )
                        }
                        IconButton(onClick = onOpenSearch) {
                            Icon(Icons.Default.Search, contentDescription = "搜索", tint = ReelColors.Paper)
                        }
                    }

                    if (state.continueWatching.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        SectionHeader("继续观看", "${state.continueWatching.size} 部")
                        Spacer(Modifier.height(14.dp))
                        LazyRow(
                            state = cwListState,
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(state.continueWatching, key = { "cw:${it.mediaId}" }) { h ->
                                Column(
                                    modifier = Modifier
                                        .animateItem()
                                        .width(236.dp)
                                        .lamplitPressable(scaleDown = 0.96f) { onResumeHistory(h) }
                                ) {
                                    Box {
                                        StillImage(
                                            url = h.backdropUrl ?: h.posterUrl,
                                            contentDescription = h.title,
                                            progress = h.progressFraction()
                                        )
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(6.dp)
                                                .size(24.dp)
                                                .background(Color(0x9916130F), CircleShape)
                                                .clickable { viewModel.removeContinueWatching(h.mediaId) },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "移除继续观看",
                                                tint = ReelColors.Paper,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Text(h.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ReelColors.Paper, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val epLabel = h.formattedEpisodeLabel()
                                    val sub = buildString {
                                        if (epLabel.isNotBlank()) append("${epLabel}，")
                                        append(h.remainingText())
                                    }
                                    Text(sub, fontSize = 12.sp, color = ReelColors.Dim, maxLines = 1)
                                }
                            }
                        }
                        Spacer(Modifier.height(28.dp))
                    }
                }
            }
        }

        val enabledSections = state.sectionPrefs.filter { it.enabled }
        val hasTrendingShelves = sections.hotDramas.isNotEmpty() || sections.hotMovies.isNotEmpty()
        val catShelfMap = sections.categoryChannels.associateBy { "cat_${it.id}" }
        var localFallbackShown = false

        enabledSections.forEach { sec ->
            when (sec.id) {
                "hot_dramas" -> {
                    if (sections.hotDramas.isNotEmpty()) {
                        item(key = "trending_dramas") {
                            Spacer(Modifier.height(10.dp))
                            SectionHeader(
                                title = "热播剧集",
                                subtitle = "爱优腾热播 · ${sections.hotDramas.size} 部",
                                onSubtitleClick = { onOpenSection("trending_tv", "热播剧集") }
                            )
                            Spacer(Modifier.height(14.dp))
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(sections.hotDramas, key = { "trend_tv:${it.media.id}" }) { card ->
                                    val f = card.media
                                    PosterCard(
                                        title = f.title,
                                        subtitle = listOfNotNull(f.year?.toString(), f.remarks.takeIf(String::isNotBlank)).joinToString(" · "),
                                        posterUrl = f.posterUrl,
                                        badge = card.badgeText,
                                        cloudBadge = false,
                                        referer = f.posterReferer,
                                        onClick = { onOpenFilm(f.id) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(22.dp))
                        }
                    } else if (!hasTrendingShelves && !localFallbackShown) {
                        localFallbackShown = true
                        item(key = "hot_local_fallback") {
                            val noUsableSource = sections.supportedSiteCount == 0
                            SectionHeader(
                                title = "热播榜",
                                subtitle = when {
                                    sections.hotList.isNotEmpty() -> "已通过可播性体检 · ${sections.hotList.size} 部"
                                    noUsableSource -> "当前配置没有可用源"
                                    state.refreshing -> "正在后台聚合与体检…"
                                    else -> "源体检暂未通过"
                                },
                                onSubtitleClick = if (sections.hotList.isNotEmpty()) {
                                    { onOpenSection("hot_local", "热播榜") }
                                } else null
                            )
                            if (sections.hotListFallbackReason.isNotBlank()) {
                                Text(
                                    text = sections.hotListFallbackReason,
                                    fontSize = 11.sp,
                                    color = ReelColors.Dim,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)
                                )
                            }
                            Spacer(Modifier.height(14.dp))
                            if (sections.hotList.isNotEmpty()) {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 20.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    items(sections.hotList, key = { "hot:${it.id}" }) { f ->
                                        PosterCard(
                                            title = f.title,
                                            subtitle = listOfNotNull(f.year?.toString(), f.rawCategory.takeIf(String::isNotBlank)).joinToString(" · "),
                                            posterUrl = f.posterUrl,
                                            badge = f.remarks.takeIf(String::isNotBlank),
                                            cloudBadge = false,
                                            referer = f.posterReferer,
                                            onClick = { onOpenFilm(f.id) }
                                        )
                                    }
                                }
                            } else if (state.refreshing) {
                                Text(
                                    text = "正在拉取可用源并同步爱优腾热播榜…",
                                    fontSize = 13.5.sp,
                                    color = ReelColors.Dim,
                                    modifier = Modifier.padding(horizontal = 20.dp)
                                )
                            } else {
                                OutlinedButton(
                                    onClick = { viewModel.refreshInBackground(manualRefresh = true) },
                                    shape = RoundedCornerShape(18.dp),
                                    modifier = Modifier.padding(horizontal = 20.dp)
                                ) {
                                    Text("重新刷新", color = ReelColors.Paper)
                                }
                            }
                            Spacer(Modifier.height(22.dp))
                        }
                    }
                }

                "hot_movies" -> {
                    if (sections.hotMovies.isNotEmpty()) {
                        item(key = "trending_movies") {
                            Spacer(Modifier.height(10.dp))
                            SectionHeader(
                                title = "热播电影",
                                subtitle = "爱优腾热播 · ${sections.hotMovies.size} 部",
                                onSubtitleClick = { onOpenSection("trending_movie", "热播电影") }
                            )
                            Spacer(Modifier.height(14.dp))
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(sections.hotMovies, key = { "trend_mv:${it.media.id}" }) { card ->
                                    val f = card.media
                                    PosterCard(
                                        title = f.title,
                                        subtitle = listOfNotNull(f.year?.toString(), f.remarks.takeIf(String::isNotBlank)).joinToString(" · "),
                                        posterUrl = f.posterUrl,
                                        badge = card.badgeText,
                                        cloudBadge = false,
                                        referer = f.posterReferer,
                                        onClick = { onOpenFilm(f.id) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(22.dp))
                        }
                    }
                }

                "anime" -> {
                    if (sections.hotAnimes.isNotEmpty()) {
                        item(key = "trending_animes") {
                            Spacer(Modifier.height(14.dp))
                            SectionHeader(
                                title = "动漫专区",
                                subtitle = "爱优腾热播 · ${sections.hotAnimes.size} 部",
                                onSubtitleClick = { onOpenSection("trending_anime", "动漫专区") }
                            )
                            Spacer(Modifier.height(14.dp))
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(sections.hotAnimes, key = { "trend_an:${it.media.id}" }) { card ->
                                    val f = card.media
                                    PosterCard(
                                        title = f.title,
                                        subtitle = listOfNotNull(f.year?.toString(), f.remarks.takeIf(String::isNotBlank)).joinToString(" · "),
                                        posterUrl = f.posterUrl,
                                        badge = card.badgeText,
                                        cloudBadge = false,
                                        referer = f.posterReferer,
                                        onClick = { onOpenFilm(f.id) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(18.dp))
                        }
                    } else if (sections.animeShelf.isNotEmpty()) {
                        item(key = "anime_shelf") {
                            Spacer(Modifier.height(14.dp))
                            SectionHeader(
                                title = "动漫专区",
                                subtitle = "${sections.animeShelf.size} 部",
                                onSubtitleClick = { onOpenSection("anime", "动漫专区") }
                            )
                            Spacer(Modifier.height(14.dp))
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(sections.animeShelf, key = { "anime:${it.id}" }) { f ->
                                    PosterCard(
                                        title = f.title,
                                        subtitle = f.remarks.ifBlank { "动漫" },
                                        posterUrl = f.posterUrl,
                                        badge = f.remarks.takeIf(String::isNotBlank),
                                        cloudBadge = false,
                                        referer = f.posterReferer,
                                        onClick = { onOpenFilm(f.id) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(18.dp))
                        }
                    }
                }

                "kids" -> {
                    if (sections.hotKids.isNotEmpty()) {
                        item(key = "trending_kids") {
                            Spacer(Modifier.height(14.dp))
                            SectionHeader(
                                title = "少儿专区",
                                subtitle = "爱优腾热播 · ${sections.hotKids.size} 部",
                                onSubtitleClick = { onOpenSection("trending_kids", "少儿专区") }
                            )
                            Spacer(Modifier.height(14.dp))
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(sections.hotKids, key = { "trend_kd:${it.media.id}" }) { card ->
                                    val f = card.media
                                    PosterCard(
                                        title = f.title,
                                        subtitle = listOfNotNull(f.year?.toString(), f.remarks.takeIf(String::isNotBlank)).joinToString(" · "),
                                        posterUrl = f.posterUrl,
                                        badge = card.badgeText,
                                        cloudBadge = false,
                                        referer = f.posterReferer,
                                        onClick = { onOpenFilm(f.id) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(18.dp))
                        }
                    }
                }

                "global_trending" -> {
                    if (state.globalTrending.isNotEmpty()) {
                        item(key = "global_trending") {
                            Spacer(Modifier.height(18.dp))
                            HorizontalDivider(color = ReelColors.Line)
                            Spacer(Modifier.height(22.dp))
                            SectionHeader(
                                title = "全球热门",
                                subtitle = "${state.globalTrendingSource} · ${state.globalTrending.size} 部",
                                onSubtitleClick = { onOpenSection("global_trending", "全球热门") }
                            )
                            Spacer(Modifier.height(14.dp))
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(state.globalTrending.take(15), key = { "tmdb:${it.id}" }) { f ->
                                    PosterCard(
                                        title = f.title,
                                        subtitle = listOfNotNull(f.year?.toString(), f.primaryScore()?.let { "评分 $it" }).joinToString("  "),
                                        posterUrl = f.posterUrl,
                                        referer = f.posterReferer,
                                        onClick = { onOpenFilm(f.id) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(18.dp))
                        }
                    }
                }

                else -> {
                    val shelf = catShelfMap[sec.id]
                    if (shelf != null) {
                        item(key = "cat:${shelf.id}") {
                            Spacer(Modifier.height(14.dp))
                            SectionHeader(
                                title = shelf.title,
                                subtitle = "${shelf.items.size} 部",
                                onSubtitleClick = { onOpenSection("category:${shelf.id}", shelf.title) }
                            )
                            Spacer(Modifier.height(14.dp))
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(shelf.items, key = { "${shelf.id}:${it.id}" }) { f ->
                                    PosterCard(
                                        title = f.title,
                                        subtitle = f.year?.toString().orEmpty(),
                                        posterUrl = f.posterUrl,
                                        badge = f.remarks.takeIf(String::isNotBlank),
                                        cloudBadge = false,
                                        referer = f.posterReferer,
                                        onClick = { onOpenFilm(f.id) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(18.dp))
                        }
                    }
                }
            }
        }
    }
}

private fun upgradeHomeHeroUrl(raw: String): String {
    val lower = raw.lowercase()
    return when {
        lower.contains("doubanio.com") -> raw
            .replace("/view/photo/s_ratio_poster/", "/view/photo/l_ratio_poster/")
            .replace("/view/photo/m_ratio_poster/", "/view/photo/l_ratio_poster/")
        lower.contains("image.tmdb.org") -> raw
            .replace("/w185/", "/w1280/")
            .replace("/w300/", "/w1280/")
            .replace("/w342/", "/w1280/")
            .replace("/w500/", "/w1280/")
            .replace("/w780/", "/w1280/")
        lower.contains("iqiyipic.com") || lower.contains("qiyipic.com") -> raw
            .replace("_195_260.", "_480_640.")
            .replace("_220_308.", "_480_640.")
            .replace("_260_360.", "_480_640.")
        else -> raw
    }
}
