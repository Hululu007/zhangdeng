package com.reel.tv.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.reel.core.data.MediaRepository
import com.reel.core.data.sync.LanSyncEngine
import com.reel.core.database.dao.HistoryDao
import com.reel.core.database.entity.SkipConfigEntity
import com.reel.core.database.prefs.ReelPreferences
import com.reel.core.designsystem.theme.ReelColors
import com.reel.core.designsystem.theme.ReelTheme
import com.reel.core.model.MediaItem
import com.reel.core.model.PlayRoute
import com.reel.core.model.WatchHistory
import com.reel.core.player.AudioTrackInfo
import com.reel.core.player.MediaRequest
import com.reel.core.player.PlayerAudioOptions
import com.reel.core.player.ReelPlayerController
import com.reel.core.player.RouteCooldownRegistry
import com.reel.core.player.VodPlaybackOptions
import com.reel.tv.ui.components.TvActionButton
import com.reel.tv.ui.components.TvOverscanPadding
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

private enum class VodOverlayPanel { NONE, BOTTOM_EPISODES, TOP_SETTINGS }

@AndroidEntryPoint
class TvVodPlayerActivity : ComponentActivity() {

    @Inject lateinit var repo: MediaRepository
    @Inject lateinit var prefs: ReelPreferences
    @Inject lateinit var historyDao: HistoryDao
    @Inject lateinit var okHttpClient: OkHttpClient
    @Inject lateinit var lanSyncEngine: LanSyncEngine

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            lanSyncEngine.requestSilentSync()
        }
    }

    private var onKeyHandler: ((KeyEvent) -> Boolean)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val mediaId = intent.getStringExtra(EXTRA_MEDIA_ID).orEmpty()
        val initialRoute = intent.getIntExtra(EXTRA_ROUTE_INDEX, 0)
        val initialEpisode = intent.getIntExtra(EXTRA_EPISODE_INDEX, 0)

        val targetDensity = (resources.displayMetrics.heightPixels / 720f).coerceAtLeast(1.0f)
        val tvNormalizedDensity = Density(density = targetDensity, fontScale = 1.0f)

        setContent {
            ReelTheme {
                CompositionLocalProvider(LocalDensity provides tvNormalizedDensity) {
                    TvVodPlayerContent(
                        mediaId = mediaId,
                        initialRouteIndex = initialRoute,
                        initialEpisodeIndex = initialEpisode,
                        repo = repo,
                        prefs = prefs,
                        historyDao = historyDao,
                        okHttpClient = okHttpClient,
                        registerKeyHandler = { onKeyHandler = it },
                        onExit = { finish() }
                    )
                }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (onKeyHandler?.invoke(event) == true) return true
        return super.dispatchKeyEvent(event)
    }

    companion object {
        private const val EXTRA_MEDIA_ID = "media_id"
        private const val EXTRA_ROUTE_INDEX = "route_index"
        private const val EXTRA_EPISODE_INDEX = "episode_index"

        fun createIntent(context: Context, mediaId: String, routeIndex: Int = 0, episodeIndex: Int = 0): Intent =
            Intent(context, TvVodPlayerActivity::class.java).apply {
                putExtra(EXTRA_MEDIA_ID, mediaId)
                putExtra(EXTRA_ROUTE_INDEX, routeIndex)
                putExtra(EXTRA_EPISODE_INDEX, episodeIndex)
            }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun TvVodPlayerContent(
    mediaId: String,
    initialRouteIndex: Int,
    initialEpisodeIndex: Int,
    repo: MediaRepository,
    prefs: ReelPreferences,
    historyDao: HistoryDao,
    okHttpClient: OkHttpClient,
    registerKeyHandler: ((KeyEvent) -> Boolean) -> Unit,
    onExit: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember { ReelPlayerController(context, okHttpClient) }

    var media by remember { mutableStateOf<MediaItem?>(null) }
    var routes by remember { mutableStateOf<List<PlayRoute>>(emptyList()) }
    var routeIndex by remember { mutableIntStateOf(initialRouteIndex) }
    var episodeIndex by remember { mutableIntStateOf(initialEpisodeIndex) }
    var panel by remember { mutableStateOf(VodOverlayPanel.NONE) }
    var showHud by remember { mutableStateOf(true) }
    var isPaused by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(1.0f) }
    var resizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var passthroughEnabled by remember { mutableStateOf(true) }
    var voiceEnhanceEnabled by remember { mutableStateOf(false) }
    var vodPrefetchEnabled by remember { mutableStateOf(true) }
    var audioBadge by remember { mutableStateOf("") }
    var videoSpecBadge by remember { mutableStateOf("") }
    var audioTracks by remember { mutableStateOf<List<AudioTrackInfo>>(emptyList()) }
    var toastMsg by remember { mutableStateOf("正在解析播放地址...") }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var introSkipSec by remember { mutableIntStateOf(0) }
    var outroSkipSec by remember { mutableIntStateOf(0) }
    var pausedSinceMs by remember { mutableLongStateOf(0L) }
    var showBurnInDimmer by remember { mutableStateOf(false) }
    var nextEpCountdownSec by remember { mutableIntStateOf(-1) }
    var nextEpDismissedForIndex by remember { mutableIntStateOf(-1) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    var failoverState by remember { mutableStateOf(VodRouteFailoverState(0)) }
    var crossSourceSearched by remember { mutableStateOf(false) }
    var timeoutJob by remember { mutableStateOf<Job?>(null) }
    var lastBackMs by remember { mutableLongStateOf(0L) }
    var lastInteractionMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // Auto-hide playback progress HUD after 4.5 seconds of remote inactivity while playing
    LaunchedEffect(showHud, isPaused, panel, lastInteractionMs) {
        if (showHud && !isPaused && panel == VodOverlayPanel.NONE) {
            delay(4_500L)
            showHud = false
        }
    }

    fun saveProgressNow() {
        val m = media ?: return
        val r = routes.getOrNull(routeIndex) ?: return
        val ep = r.episodes.getOrNull(episodeIndex) ?: return
        val pos = controller.currentPositionMs()
        val dur = controller.durationMs()
        if (pos <= 0L) return
        scope.launch {
            repo.saveWatchProgress(
                WatchHistory(
                    mediaId = m.id,
                    title = m.title,
                    posterUrl = m.posterUrl,
                    backdropUrl = m.backdropUrl,
                    siteKey = r.siteKey,
                    siteName = r.siteName,
                    vodId = r.vodId,
                    episodeIndex = episodeIndex,
                    episodeName = ep.name,
                    positionMs = pos,
                    durationMs = dur
                )
            )
        }
    }

    fun startPlayback(rIdx: Int, eIdx: Int, resumeMs: Long = 0L) {
        val r = routes.getOrNull(rIdx) ?: return
        val ep = r.episodes.getOrNull(eIdx) ?: return
        routeIndex = rIdx
        episodeIndex = eIdx
        toastMsg = "正在起播：${r.siteName} · ${ep.name}"
        showHud = true
        timeoutJob?.cancel()

        scope.launch {
            val resolved = runCatching {
                repo.resolvePlayUrl(r.siteKey, r.flag, ep.playUrl)
            }.getOrNull()
            val playUrl = resolved?.url?.takeIf(String::isNotBlank) ?: ep.playUrl
            val headers = (r.headers + ep.headers + (resolved?.headers.orEmpty()))

            controller.configureAudioOptions(
                PlayerAudioOptions(
                    passthroughEnabled = passthroughEnabled,
                    voiceEnhanceEnabled = voiceEnhanceEnabled
                )
            )
            controller.configureVodOptions(VodPlaybackOptions(prefetchEnabled = vodPrefetchEnabled))

            fun triggerAutoSwitch(rIdxCur: Int, eIdxCur: Int, isRebuffer: Boolean, errDetail: String?) {
                timeoutJob?.cancel()
                if (isRebuffer) {
                    RouteCooldownRegistry.markCongested(r.siteKey)
                }
                val nextRoute = failoverState.nextUntriedAfter(rIdxCur) { idx ->
                    val candidate = routes.getOrNull(idx)
                    candidate != null &&
                        candidate.routeType != com.reel.core.model.RouteType.CLOUD_DRIVE &&
                        !RouteCooldownRegistry.isCooledDown(candidate.siteKey)
                }
                if (nextRoute != null) {
                    val nextEpIdx = eIdxCur.coerceIn(0, (routes[nextRoute].episodes.size - 1).coerceAtLeast(0))
                    toastMsg = if (isRebuffer) {
                        "${r.siteName} 卡顿严重，已自动切至 ${routes[nextRoute].siteName}"
                    } else {
                        "${r.siteName} 播放失败，已自动切至 ${routes[nextRoute].siteName}"
                    }
                    startPlayback(nextRoute, nextEpIdx, positionMs)
                } else if (!crossSourceSearched && media != null) {
                    crossSourceSearched = true
                    toastMsg = if (isRebuffer) {
                        "当前线路卡顿严重，正在自动搜索更流畅的影视源..."
                    } else {
                        "当前源线路不可用，正在自动搜索其他可用影视源..."
                    }
                    scope.launch {
                        val expanded = runCatching { repo.searchMoreRoutesForMedia(media!!, routes) }.getOrDefault(routes)
                        val existingKeys = routes.map { "${it.siteKey}|${it.flag}|${it.vodId}" }.toSet()
                        val added = expanded.filter { nr ->
                            "${nr.siteKey}|${nr.flag}|${nr.vodId}" !in existingKeys &&
                                nr.routeType != com.reel.core.model.RouteType.CLOUD_DRIVE &&
                                nr.episodes.isNotEmpty()
                        }.sortedBy { RouteCooldownRegistry.isCooledDown(it.siteKey) }
                        if (added.isNotEmpty()) {
                            val newStartIdx = routes.size
                            routes = routes + added
                            failoverState = VodRouteFailoverState(routes.size)
                            val nextEpIdx = eIdxCur.coerceIn(0, (added.first().episodes.size - 1).coerceAtLeast(0))
                            toastMsg = "已自动切换至新源：${added.first().siteName}"
                            startPlayback(newStartIdx, nextEpIdx, positionMs)
                        } else if (!isRebuffer) {
                            toastMsg = "播放失败（${errDetail.orEmpty()}），按「下键」手动切换线路"
                            panel = VodOverlayPanel.BOTTOM_EPISODES
                        } else {
                            toastMsg = ""
                        }
                    }
                } else if (!isRebuffer) {
                    toastMsg = "播放失败（${errDetail.orEmpty()}），按「下键」手动切换线路"
                    panel = VodOverlayPanel.BOTTOM_EPISODES
                }
            }

            val startPos = if (resumeMs > 0L) resumeMs else (introSkipSec * 1000L)
            val exo = controller.play(
                request = MediaRequest(cleanUrl = playUrl, headers = headers),
                startPositionMs = startPos,
                onReady = {
                    timeoutJob?.cancel()
                    isPaused = false
                    pausedSinceMs = 0L
                    showBurnInDimmer = false
                    audioTracks = controller.getAudioTracks()
                    audioBadge = controller.currentAudioBadge()
                    videoSpecBadge = controller.currentVideoSpecBadge()
                    toastMsg = ""
                    lastInteractionMs = System.currentTimeMillis()
                },
                onError = { err ->
                    triggerAutoSwitch(rIdx, eIdx, isRebuffer = false, errDetail = ReelPlayerController.formatPlaybackError(err))
                },
                onSevereRebuffer = {
                    if (!isPaused) {
                        triggerAutoSwitch(rIdx, eIdx, isRebuffer = true, errDetail = null)
                    }
                }
            )
            exo.setPlaybackSpeed(speed)
            playerViewRef?.player = exo
            exo.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) {
                        val nextEp = episodeIndex + 1
                        if (nextEp < r.episodes.size) {
                            failoverState.reset()
                            startPlayback(routeIndex, nextEp, 0L)
                        }
                    }
                }
            })

            // 8-second first-frame timeout auto-failover
            timeoutJob = scope.launch {
                delay(8_000L)
                if (controller.currentPositionMs() <= 0L && !isPaused) {
                    val nextRoute = failoverState.nextUntriedAfter(rIdx)
                    if (nextRoute != null) {
                        val nextEpIdx = eIdx.coerceIn(0, (routes[nextRoute].episodes.size - 1).coerceAtLeast(0))
                        toastMsg = "${r.siteName} 起播超时，已自动切至 ${routes[nextRoute].siteName}"
                        startPlayback(nextRoute, nextEpIdx, positionMs)
                    } else if (!crossSourceSearched && media != null) {
                        crossSourceSearched = true
                        toastMsg = "当前源起播超时，正在自动搜索其他可用影视源..."
                        val expanded = runCatching { repo.searchMoreRoutesForMedia(media!!, routes) }.getOrDefault(routes)
                        val existingKeys = routes.map { "${it.siteKey}|${it.flag}|${it.vodId}" }.toSet()
                        val added = expanded.filter { nr ->
                            "${nr.siteKey}|${nr.flag}|${nr.vodId}" !in existingKeys &&
                                nr.routeType != com.reel.core.model.RouteType.CLOUD_DRIVE &&
                                nr.episodes.isNotEmpty()
                        }
                        if (added.isNotEmpty()) {
                            val newStartIdx = routes.size
                            routes = routes + added
                            failoverState = VodRouteFailoverState(routes.size)
                            val nextEpIdx = eIdx.coerceIn(0, (added.first().episodes.size - 1).coerceAtLeast(0))
                            toastMsg = "已自动切换至新源：${added.first().siteName}"
                            startPlayback(newStartIdx, nextEpIdx, positionMs)
                        } else {
                            toastMsg = "全部线路均超时，按「下键」手动换源"
                            panel = VodOverlayPanel.BOTTOM_EPISODES
                        }
                    } else {
                        toastMsg = "全部线路均超时，按「下键」手动换源"
                        panel = VodOverlayPanel.BOTTOM_EPISODES
                    }
                }
            }
        }
    }

    LaunchedEffect(mediaId) {
        passthroughEnabled = prefs.audioPassthroughEnabled.first()
        voiceEnhanceEnabled = prefs.voiceEnhanceEnabled.first()
        vodPrefetchEnabled = prefs.vodPrefetchEnabled.first()
        val item = repo.getMediaById(mediaId) ?: return@LaunchedEffect
        media = item
        val resolvedRoutes = item.routes.ifEmpty { repo.resolveRoutesForMedia(item) }
        routes = resolvedRoutes
        failoverState = VodRouteFailoverState(resolvedRoutes.size)
        val skip = historyDao.getSkipConfig(item.id)
        introSkipSec = skip?.introSeconds ?: 0
        outroSkipSec = skip?.outroSeconds ?: 0
        val hist = repo.getWatchHistory(item.id)
        val safeRoute = initialRouteIndex.coerceIn(0, (resolvedRoutes.size - 1).coerceAtLeast(0))
        val safeEp = initialEpisodeIndex.coerceIn(0, ((resolvedRoutes.getOrNull(safeRoute)?.episodes?.size ?: 1) - 1).coerceAtLeast(0))
        val resumeMs = if (hist != null && hist.episodeIndex == safeEp && hist.positionMs > 5_000L) hist.positionMs else 0L
        startPlayback(safeRoute, safeEp, resumeMs)
    }

    // Progress poller + reliable HUD auto-hide (Android 5 TV fallback) + outro skip + next-episode countdown + burn-in dimmer
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            positionMs = controller.currentPositionMs()
            durationMs = controller.durationMs()
            if (showHud && !isPaused && panel == VodOverlayPanel.NONE &&
                System.currentTimeMillis() - lastInteractionMs >= 4_500L
            ) {
                showHud = false
            }
            if (isPaused && pausedSinceMs > 0L && System.currentTimeMillis() - pausedSinceMs >= 5 * 60 * 1000L) {
                showBurnInDimmer = true
            }
            val r = routes.getOrNull(routeIndex)
            val hasNext = r != null && episodeIndex + 1 < r.episodes.size
            val remainSec = if (durationMs > 0L) ((durationMs - positionMs).coerceAtLeast(0L) / 1000L).toInt() else Int.MAX_VALUE

            if (!isPaused && hasNext && outroSkipSec > 0 && remainSec <= outroSkipSec) {
                nextEpCountdownSec = -1
                failoverState.reset()
                startPlayback(routeIndex, episodeIndex + 1, 0L)
            } else if (!isPaused && hasNext && durationMs > 60_000L && remainSec in 1..15 && nextEpDismissedForIndex != episodeIndex) {
                nextEpCountdownSec = remainSec.coerceAtMost(8)
            } else {
                nextEpCountdownSec = -1
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            timeoutJob?.cancel()
            saveProgressNow()
            controller.release()
        }
    }

    // D-pad shortcut contract
    LaunchedEffect(panel, isPaused, showBurnInDimmer, routeIndex, episodeIndex) {
        registerKeyHandler { event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@registerKeyHandler false
            val isPlaybackControlKey = when (event.keyCode) {
                KeyEvent.KEYCODE_BACK,
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_MENU,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> true
                else -> false
            }
            if (!isPlaybackControlKey) return@registerKeyHandler false
            lastInteractionMs = System.currentTimeMillis()
            if (showBurnInDimmer) {
                showBurnInDimmer = false
                pausedSinceMs = System.currentTimeMillis()
                return@registerKeyHandler true
            }
            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK -> {
                    if (panel != VodOverlayPanel.NONE) {
                        panel = VodOverlayPanel.NONE
                        true
                    } else {
                        val now = System.currentTimeMillis()
                        if (now - lastBackMs < 2_000L) {
                            saveProgressNow()
                            onExit()
                        } else {
                            lastBackMs = now
                            toastMsg = "再按一次返回退出播放"
                            showHud = true
                        }
                        true
                    }
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (panel == VodOverlayPanel.NONE) {
                        val playing = controller.togglePlayPause()
                        isPaused = !playing
                        pausedSinceMs = if (isPaused) System.currentTimeMillis() else 0L
                        showHud = true
                        true
                    } else false
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (panel == VodOverlayPanel.NONE) {
                        val step = if (event.repeatCount > 2) 30_000L else 10_000L
                        controller.seekTo(controller.currentPositionMs() - step)
                        positionMs = controller.currentPositionMs()
                        showHud = true
                        true
                    } else false
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (panel == VodOverlayPanel.NONE) {
                        val step = if (event.repeatCount > 2) 30_000L else 10_000L
                        controller.seekTo(controller.currentPositionMs() + step)
                        positionMs = controller.currentPositionMs()
                        showHud = true
                        true
                    } else false
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (panel == VodOverlayPanel.NONE) {
                        panel = VodOverlayPanel.BOTTOM_EPISODES
                        true
                    } else false
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MENU -> {
                    if (panel == VodOverlayPanel.NONE) {
                        audioTracks = controller.getAudioTracks()
                        audioBadge = controller.currentAudioBadge()
                        panel = VodOverlayPanel.TOP_SETTINGS
                        true
                    } else false
                }
                else -> false
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    controllerAutoShow = false
                    hideController()
                    this.resizeMode = resizeMode
                    playerViewRef = this
                }
            },
            update = { view ->
                view.useController = false
                view.resizeMode = resizeMode
            },
            modifier = Modifier.fillMaxSize()
        )

        if (toastMsg.isNotBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = TvOverscanPadding.Vertical)
                    .clip(RoundedCornerShape(8.dp))
                    .background(ReelColors.Ink.copy(alpha = 0.88f))
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Text(text = toastMsg, color = ReelColors.Lamp, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }
        }

        // Minimal HUD when paused or seeking
        if (showHud && panel == VodOverlayPanel.NONE) {
            val curRoute = routes.getOrNull(routeIndex)
            val curEp = curRoute?.episodes?.getOrNull(episodeIndex)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(ReelColors.Ink.copy(alpha = 0.82f))
                    .padding(horizontal = TvOverscanPadding.Horizontal, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${media?.title.orEmpty()}  ${curEp?.name.orEmpty()}".trim(),
                        color = ReelColors.Paper,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp
                    )
                    Text(
                        text = listOfNotNull(
                            videoSpecBadge.takeIf(String::isNotBlank),
                            audioBadge.takeIf(String::isNotBlank),
                            "${speed}x",
                            "下键选集换源 · 上键音效倍速"
                        ).joinToString("  |  "),
                        color = ReelColors.Dim,
                        fontSize = 13.sp
                    )
                }
                val fraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(ReelColors.Line)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .height(4.dp)
                            .background(ReelColors.Lamp)
                    )
                }
                Text(
                    text = "${formatClockMs(positionMs)} / ${formatClockMs(durationMs)}",
                    color = ReelColors.BodyText,
                    fontSize = 13.sp
                )
            }
        }

        // Down-key drawer: Episodes + Routes
        if (panel == VodOverlayPanel.BOTTOM_EPISODES) {
            val curRoute = routes.getOrNull(routeIndex)
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(ReelColors.Ink.copy(alpha = 0.94f))
                    .padding(horizontal = TvOverscanPadding.Horizontal, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("切换线路", color = ReelColors.Lamp, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(routes) { idx, r ->
                        TvActionButton(
                            text = "${r.siteName} ${r.flag}".trim(),
                            primary = idx == routeIndex,
                            onClick = {
                                failoverState.reset()
                                val targetEp = episodeIndex.coerceIn(0, (r.episodes.size - 1).coerceAtLeast(0))
                                panel = VodOverlayPanel.NONE
                                startPlayback(idx, targetEp, positionMs)
                            }
                        )
                    }
                }
                Text("选集", color = ReelColors.Lamp, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(curRoute?.episodes.orEmpty()) { idx, ep ->
                        TvActionButton(
                            text = ep.name.ifBlank { "第 ${idx + 1} 集" },
                            primary = idx == episodeIndex,
                            onClick = {
                                failoverState.reset()
                                panel = VodOverlayPanel.NONE
                                startPlayback(routeIndex, idx, 0L)
                            }
                        )
                    }
                }
            }
        }

        // Up/Menu-key bar: Audio Passthrough / Voice Boost / Speed / Aspect / Skip Intro-Outro
        if (panel == VodOverlayPanel.TOP_SETTINGS) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(ReelColors.Ink.copy(alpha = 0.94f))
                    .padding(horizontal = TvOverscanPadding.Horizontal, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("音效、倍速与画面设置", color = ReelColors.Paper, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        text = if (passthroughEnabled) "杜比/DTS 源码直通：开" else "杜比/DTS 源码直通：关",
                        primary = passthroughEnabled,
                        onClick = {
                            passthroughEnabled = !passthroughEnabled
                            scope.launch { prefs.setAudioPassthroughEnabled(passthroughEnabled) }
                            startPlayback(routeIndex, episodeIndex, positionMs)
                        }
                    )
                    TvActionButton(
                        text = if (voiceEnhanceEnabled) "人声增强：开" else "人声增强：关",
                        primary = voiceEnhanceEnabled,
                        onClick = {
                            voiceEnhanceEnabled = !voiceEnhanceEnabled
                            scope.launch { prefs.setVoiceEnhanceEnabled(voiceEnhanceEnabled) }
                            controller.setVoiceEnhance(voiceEnhanceEnabled)
                        }
                    )
                    TvActionButton(
                        text = when (resizeMode) {
                            AspectRatioFrameLayout.RESIZE_MODE_FILL -> "画面：铺满"
                            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "画面：裁剪"
                            else -> "画面：原始"
                        },
                        onClick = {
                            resizeMode = when (resizeMode) {
                                AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                                AspectRatioFrameLayout.RESIZE_MODE_FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                            }
                        }
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(1.0f, 1.25f, 1.5f, 2.0f).forEach { sp ->
                        TvActionButton(
                            text = "${sp}x",
                            primary = speed == sp,
                            onClick = {
                                speed = sp
                                controller.setSpeed(sp)
                            }
                        )
                    }
                    TvActionButton(
                        text = "设为片头结束 (${introSkipSec}s)",
                        onClick = {
                            val sec = (positionMs / 1000L).toInt().coerceIn(0, 600)
                            introSkipSec = sec
                            val id = media?.id ?: return@TvActionButton
                            scope.launch { historyDao.saveSkipConfig(SkipConfigEntity(id, introSkipSec, outroSkipSec)) }
                            toastMsg = "已记住本剧跳过片头 ${sec} 秒"
                        }
                    )
                    TvActionButton(
                        text = "设为片尾开始 (${outroSkipSec}s)",
                        onClick = {
                            val remain = ((durationMs - positionMs).coerceAtLeast(0L) / 1000L).toInt().coerceIn(0, 600)
                            outroSkipSec = remain
                            val id = media?.id ?: return@TvActionButton
                            scope.launch { historyDao.saveSkipConfig(SkipConfigEntity(id, introSkipSec, outroSkipSec)) }
                            toastMsg = "已记住本剧提前 ${remain} 秒跳片尾"
                        }
                    )
                }
                if (audioTracks.size > 1) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        itemsIndexed(audioTracks) { _, tr ->
                            TvActionButton(
                                text = "${tr.label} (${tr.codecBadge})",
                                primary = tr.isSelected,
                                onClick = {
                                    controller.selectAudioTrack(tr.groupIndex, tr.trackIndex)
                                    audioTracks = controller.getAudioTracks()
                                    audioBadge = controller.currentAudioBadge()
                                }
                            )
                        }
                    }
                }
            }
        }

        // Netflix-style Next Episode countdown card in bottom-right corner
        if (nextEpCountdownSec > 0 && panel == VodOverlayPanel.NONE) {
            val nextEp = routes.getOrNull(routeIndex)?.episodes?.getOrNull(episodeIndex + 1)
            if (nextEp != null) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(TvOverscanPadding.Content)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xEE1A1612))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "${nextEpCountdownSec} 秒后自动连播下一集",
                        color = ReelColors.Lamp,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = nextEp.name.ifBlank { "第 ${episodeIndex + 2} 集" },
                        color = ReelColors.Paper,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvActionButton(
                            text = "立即播放",
                            primary = true,
                            onClick = {
                                nextEpCountdownSec = -1
                                failoverState.reset()
                                startPlayback(routeIndex, episodeIndex + 1, 0L)
                            }
                        )
                        TvActionButton(
                            text = "取消",
                            onClick = {
                                nextEpDismissedForIndex = episodeIndex
                                nextEpCountdownSec = -1
                            }
                        )
                    }
                }
            }
        }

        // OLED burn-in dimmer after 5 minutes paused
        if (showBurnInDimmer) {
            val clock = remember { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()) }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.88f)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(text = clock, color = ReelColors.Dim, fontSize = 56.sp, fontWeight = FontWeight.Light)
                    Spacer(Modifier.height(8.dp))
                    Text(text = "已暂停，按任意键恢复观影", color = ReelColors.Faint, fontSize = 15.sp)
                }
            }
        }
    }
}

private fun formatClockMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
