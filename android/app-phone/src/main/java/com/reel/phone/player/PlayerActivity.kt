package com.reel.phone.player

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.ui.PlayerView
import com.reel.core.data.MediaRepository
import com.reel.core.designsystem.theme.ReelColors
import com.reel.core.designsystem.theme.ReelTheme
import com.reel.core.model.Episode
import com.reel.core.model.PlayRoute
import com.reel.core.model.WatchHistory
import com.reel.core.player.HeaderExtractor
import com.reel.core.player.ReelPlayerController
import com.reel.core.player.RouteCooldownRegistry
import com.reel.core.player.SkipIntroOutroPolicy
import com.reel.core.player.VodPlaybackOptions
import com.reel.phone.ui.motion.LamplitMotion
import com.reel.phone.ui.motion.lamplitPressable
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import javax.inject.Inject

@AndroidEntryPoint
class PlayerActivity : ComponentActivity() {

    @Inject lateinit var repository: MediaRepository
    @Inject lateinit var okHttpClient: OkHttpClient
    @Inject lateinit var feedbackRecorder: com.reel.core.player.PlaybackFeedbackRecorder
    @Inject lateinit var dlnaCaster: com.reel.core.player.dlna.DlnaCaster
    @Inject lateinit var offlineCacheManager: com.reel.core.data.offline.OfflineCacheManager
    @Inject lateinit var lanSyncEngine: com.reel.core.data.sync.LanSyncEngine
    @Inject lateinit var prefs: com.reel.core.database.prefs.ReelPreferences

    private lateinit var controller: ReelPlayerController
    private var isPortraitMode: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hideSystemBars()
        controller = ReelPlayerController(this, okHttpClient)

        val mediaId = intent.getStringExtra(EXTRA_MEDIA_ID).orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val playUrl = intent.getStringExtra(EXTRA_PLAY_URL).orEmpty()
        val episodeName = intent.getStringExtra(EXTRA_EPISODE_NAME).orEmpty()
        val episodeIndex = intent.getIntExtra(EXTRA_EPISODE_INDEX, 1)
        val siteKey = intent.getStringExtra(EXTRA_SITE_KEY).orEmpty()
        val siteName = intent.getStringExtra(EXTRA_SITE_NAME).orEmpty()
        val routeFlag = intent.getStringExtra(EXTRA_ROUTE_FLAG).orEmpty()
        val vodId = intent.getStringExtra(EXTRA_VOD_ID).orEmpty()
        val startPos = intent.getLongExtra(EXTRA_START_POS, 0L)

        val cachedMedia = repository.getCachedMedia(mediaId)
        val isShortDrama = intent.getBooleanExtra(EXTRA_IS_SHORT_DRAMA, false) ||
            (cachedMedia?.isShortDrama == true) ||
            com.reel.core.data.home.CategoryMapper.isLikelyShortDrama(
                rawCategory = cachedMedia?.rawCategory.orEmpty(),
                title = title.ifBlank { cachedMedia?.title.orEmpty() },
                remarks = cachedMedia?.remarks.orEmpty()
            )
        val isTablet = resources.configuration.smallestScreenWidthDp >= 600
        isPortraitMode = if (isTablet) {
            resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        } else {
            isShortDrama
        }
        if (!isTablet) {
            requestedOrientation = if (isPortraitMode) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }
        val routes = cachedMedia?.routes.orEmpty()

        setContent {
            ReelTheme {
                PlayerScreen(
                    mediaId = mediaId,
                    title = title.ifBlank { cachedMedia?.title ?: "播放" },
                    initialUrl = playUrl,
                    initialSiteKey = siteKey,
                    initialFlag = routeFlag,
                    initialEpName = episodeName,
                    initialEpIndex = episodeIndex,
                    routes = routes,
                    controller = controller,
                    startPositionMs = startPos,
                    dlnaCaster = dlnaCaster,
                    offlineCacheManager = offlineCacheManager,
                    lanSyncEngine = lanSyncEngine,
                    prefs = prefs,
                    siteName = siteName,
                    vodId = vodId,
                    posterUrl = cachedMedia?.posterUrl,
                    backdropUrl = cachedMedia?.backdropUrl,
                    onResolvePlayUrl = { sk, flg, raw -> repository.resolvePlayUrl(sk, flg, raw) },
                    onSearchMoreRoutes = { existing ->
                        val m = cachedMedia ?: repository.getMediaById(mediaId) ?: com.reel.core.model.MediaItem(
                            id = mediaId,
                            title = title.ifBlank { "未知影片" }
                        )
                        repository.searchMoreRoutesForMedia(m, existing)
                    },
                    onToggleOrientation = {
                        isPortraitMode = !isPortraitMode
                        requestedOrientation = if (isPortraitMode) {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        }
                    },
                    onPlaybackSucceeded = { sk, ms ->
                        if (mediaId.isNotBlank()) feedbackRecorder.onPlaybackSucceeded(mediaId, sk, ms)
                    },
                    onPlaybackFailed = { sk, reason ->
                        if (mediaId.isNotBlank()) feedbackRecorder.onPlaybackFailed(mediaId, sk, reason)
                    },
                    onBack = { finish() },
                    onEnterPip = { enterPip() },
                    onSaveProgress = { pos, dur, epIdx, epNm ->
                        if (mediaId.isNotBlank()) {
                            repository.saveWatchProgress(
                                WatchHistory(
                                    mediaId = mediaId,
                                    title = title.ifBlank { cachedMedia?.title.orEmpty() },
                                    posterUrl = cachedMedia?.posterUrl,
                                    backdropUrl = cachedMedia?.backdropUrl,
                                    siteKey = siteKey,
                                    siteName = siteName,
                                    vodId = vodId,
                                    episodeIndex = epIdx,
                                    episodeName = epNm,
                                    positionMs = pos,
                                    durationMs = dur
                                )
                            )
                        }
                    }
                )
            }
        }
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (!isInPictureInPictureMode && lifecycle.currentState == Lifecycle.State.CREATED) {
            // User dismissed the PiP floating window -> stop playback and exit PlayerActivity
            controller.exoPlayer?.pause()
            finish()
        }
    }

    override fun onStop() {
        super.onStop()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode) {
            return
        }
        if (!isChangingConfigurations) {
            controller.exoPlayer?.pause()
            lanSyncEngine.requestSilentSync()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        controller.release()
    }

    companion object {
        private const val EXTRA_MEDIA_ID = "media_id"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_PLAY_URL = "play_url"
        private const val EXTRA_EPISODE_NAME = "ep_name"
        private const val EXTRA_EPISODE_INDEX = "ep_index"
        private const val EXTRA_SITE_KEY = "site_key"
        private const val EXTRA_SITE_NAME = "site_name"
        private const val EXTRA_ROUTE_FLAG = "route_flag"
        private const val EXTRA_VOD_ID = "vod_id"
        private const val EXTRA_START_POS = "start_pos"
        private const val EXTRA_IS_SHORT_DRAMA = "is_short_drama"

        fun launch(
            context: Context,
            mediaId: String,
            title: String,
            playUrl: String,
            episodeName: String = "",
            episodeIndex: Int = 1,
            siteKey: String = "",
            siteName: String = "",
            routeFlag: String = "",
            vodId: String = "",
            startPositionMs: Long = 0L,
            isShortDrama: Boolean = false
        ) {
            val intent = Intent(context, PlayerActivity::class.java).apply {
                putExtra(EXTRA_MEDIA_ID, mediaId)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_PLAY_URL, playUrl)
                putExtra(EXTRA_EPISODE_NAME, episodeName)
                putExtra(EXTRA_EPISODE_INDEX, episodeIndex)
                putExtra(EXTRA_SITE_KEY, siteKey)
                putExtra(EXTRA_SITE_NAME, siteName)
                putExtra(EXTRA_ROUTE_FLAG, routeFlag)
                putExtra(EXTRA_VOD_ID, vodId)
                putExtra(EXTRA_START_POS, startPositionMs)
                putExtra(EXTRA_IS_SHORT_DRAMA, isShortDrama)
            }
            context.startActivity(intent)
        }
    }
}

@Composable
private fun PlayerScreen(
    mediaId: String,
    title: String,
    initialUrl: String,
    initialSiteKey: String,
    initialFlag: String,
    initialEpName: String,
    initialEpIndex: Int,
    routes: List<PlayRoute>,
    controller: ReelPlayerController,
    startPositionMs: Long,
    dlnaCaster: com.reel.core.player.dlna.DlnaCaster,
    offlineCacheManager: com.reel.core.data.offline.OfflineCacheManager,
    lanSyncEngine: com.reel.core.data.sync.LanSyncEngine,
    prefs: com.reel.core.database.prefs.ReelPreferences,
    siteName: String,
    vodId: String,
    posterUrl: String?,
    backdropUrl: String?,
    onResolvePlayUrl: suspend (String, String, String) -> com.reel.core.source.adapter.ResolvedPlayUrl,
    onSearchMoreRoutes: suspend (List<PlayRoute>) -> List<PlayRoute>,
    onToggleOrientation: () -> Unit,
    onPlaybackSucceeded: suspend (siteKey: String, firstFrameMs: Long) -> Unit,
    onPlaybackFailed: suspend (siteKey: String, reason: String) -> Unit,
    onBack: () -> Unit,
    onEnterPip: () -> Unit,
    onSaveProgress: suspend (Long, Long, Int, String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var currentRoutes by remember(routes) { mutableStateOf(routes) }
    var crossSourceSearched by remember { mutableStateOf(false) }
    var activeUrl by remember { mutableStateOf(initialUrl) }
    var activeSiteKey by remember { mutableStateOf(initialSiteKey) }
    var activeFlag by remember { mutableStateOf(initialFlag) }
    var activeEpName by remember { mutableStateOf(initialEpName) }
    var activeEpIndex by remember { mutableIntStateOf(initialEpIndex) }
    val initialIdx = remember(routes, initialSiteKey, initialFlag) {
        routes.indexOfFirst { it.siteKey == initialSiteKey && (initialFlag.isBlank() || it.flag == initialFlag) }.coerceAtLeast(0)
    }
    var activeRouteIdx by remember { mutableIntStateOf(initialIdx) }
    val failedIndices = remember { mutableStateListOf<Int>() }
    var controlsVisible by remember { mutableStateOf(true) }
    var isPlaying by remember { mutableStateOf(true) }
    var speedIdx by remember { mutableIntStateOf(1) }
    var drawerMode by remember { mutableStateOf<String?>(null) } // "route" | "eps" | null
    var positionMs by remember { mutableLongStateOf(startPositionMs) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isLiveStream by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var resolvedStreamUrl by remember { mutableStateOf(initialUrl) }
    var dlnaDevices by remember { mutableStateOf<List<com.reel.core.player.dlna.DlnaDevice>>(emptyList()) }
    var dlnaSearching by remember { mutableStateOf(false) }
    var dlnaStatus by remember { mutableStateOf<String?>(null) }

    // Mobile-data guard: prompt before cellular playback with traffic estimate, and auto-pause on Wi-Fi -> Cellular switch
    var cellularAllowed by remember { mutableStateOf(false) }
    var cellularPromptMode by remember { mutableStateOf<String?>(null) } // "initial" | "switched" | null
    var activeNetworkLabel by remember { mutableStateOf(describeCurrentNetwork(context)) }
    var wasOnWifi by remember { mutableStateOf(isWifiConnected(context)) }
    var failoverTimeoutJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    DisposableEffect(context) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val onWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                val onCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                val label = when {
                    onWifi -> "Wi-Fi"
                    onCellular -> "移动数据（流量）"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "有线网络"
                    else -> "其他网络"
                }
                scope.launch {
                    activeNetworkLabel = label
                    if (wasOnWifi && !onWifi && onCellular && !resolvedStreamUrl.startsWith("file://")) {
                        controller.exoPlayer?.pause()
                        isPlaying = false
                        cellularAllowed = false
                        cellularPromptMode = "switched"
                    }
                    if (onWifi) {
                        wasOnWifi = true
                        if (cellularPromptMode == "switched") {
                            cellularPromptMode = null
                        }
                    } else if (onCellular) {
                        wasOnWifi = false
                    }
                }
            }
        }
        runCatching { cm?.registerDefaultNetworkCallback(callback) }
        onDispose {
            failoverTimeoutJob?.cancel()
            runCatching { cm?.unregisterNetworkCallback(callback) }
        }
    }

    val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
    val skipPolicy = remember { SkipIntroOutroPolicy(introSeconds = 0) }
    var playerInstance by remember { mutableStateOf(controller.exoPlayer) }

    fun handleFailureAndAutoSwitch(reason: String, fallbackMsg: String, isRebuffer: Boolean = false) {
        failoverTimeoutJob?.cancel()
        val currentSite = activeSiteKey
        if (activeRouteIdx !in failedIndices) failedIndices.add(activeRouteIdx)
        if (isRebuffer) {
            RouteCooldownRegistry.markCongested(currentSite)
        }
        scope.launch { onPlaybackFailed(currentSite, reason) }

        val candidateIndices = currentRoutes.indices.filter { idx ->
            idx !in failedIndices && currentRoutes[idx].routeType != com.reel.core.model.RouteType.CLOUD_DRIVE
        }
        val nextIdx = candidateIndices.firstOrNull { !RouteCooldownRegistry.isCooledDown(currentRoutes[it].siteKey) }
            ?: candidateIndices.firstOrNull()
        if (nextIdx != null) {
            val nextRoute = currentRoutes[nextIdx]
            val nextEp = nextRoute.episodes.firstOrNull { it.index == activeEpIndex } ?: nextRoute.episodes.firstOrNull()
            if (nextEp != null) {
                errorMsg = if (isRebuffer) {
                    "当前线路卡顿严重，已自动切换至 ${nextRoute.siteName}…"
                } else {
                    "当前线路不可用，已自动切换至 ${nextRoute.siteName}…"
                }
                activeRouteIdx = nextIdx
                activeSiteKey = nextRoute.siteKey
                activeFlag = nextRoute.flag
                activeEpIndex = nextEp.index
                activeEpName = nextEp.name
                activeUrl = nextEp.playUrl
                return
            }
        }
        if (!crossSourceSearched && title.isNotBlank()) {
            crossSourceSearched = true
            errorMsg = if (isRebuffer) {
                "当前线路卡顿严重，正在自动搜索更流畅的影视源…"
            } else {
                "当前源线路不可用，正在自动搜索其他可用影视源…"
            }
            scope.launch {
                val expanded = runCatching { onSearchMoreRoutes(currentRoutes) }.getOrDefault(currentRoutes)
                val existingKeys = currentRoutes.map { "${it.siteKey}|${it.flag}|${it.vodId}" }.toSet()
                val newlyFound = expanded.filter { r ->
                    "${r.siteKey}|${r.flag}|${r.vodId}" !in existingKeys &&
                        r.routeType != com.reel.core.model.RouteType.CLOUD_DRIVE &&
                        r.episodes.isNotEmpty()
                }.sortedBy { RouteCooldownRegistry.isCooledDown(it.siteKey) }
                if (newlyFound.isNotEmpty()) {
                    val startNewIdx = currentRoutes.size
                    currentRoutes = currentRoutes + newlyFound
                    val chosen = newlyFound.first()
                    val ep = chosen.episodes.firstOrNull { it.index == activeEpIndex } ?: chosen.episodes.firstOrNull()
                    if (ep != null) {
                        errorMsg = "已自动切换至新源：${chosen.siteName}…"
                        activeRouteIdx = startNewIdx
                        activeSiteKey = chosen.siteKey
                        activeFlag = chosen.flag
                        activeEpIndex = ep.index
                        activeEpName = ep.name
                        activeUrl = ep.playUrl
                        return@launch
                    }
                }
                if (!isRebuffer) {
                    errorMsg = fallbackMsg
                } else {
                    errorMsg = null
                }
            }
            return
        }
        if (!isRebuffer) {
            errorMsg = fallbackMsg
        }
    }

    LaunchedEffect(activeUrl, activeSiteKey, activeFlag, cellularAllowed) {
        if (activeUrl.isNotBlank()) {
            // Check local offline cached m3u8 first (works without network!)
            val offlinePath = if (activeUrl.startsWith("file://")) {
                activeUrl
            } else {
                offlineCacheManager.findCompletedLocalPath(mediaId, activeEpName)?.let { "file://$it" }
            }
            if (offlinePath != null) {
                errorMsg = null
                resolvedStreamUrl = offlinePath
                val req = HeaderExtractor.extract(offlinePath, emptyMap())
                playerInstance = controller.play(
                    request = req,
                    startPositionMs = positionMs.takeIf { it > 3_000L } ?: if (activeUrl == initialUrl) startPositionMs else 0L,
                    onReady = {},
                    onError = { err ->
                        errorMsg = "本地缓存播放失败 (${ReelPlayerController.formatPlaybackError(err)})"
                    }
                )
                isPlaying = true
                return@LaunchedEffect
            }
            // Check cellular network before streaming online video
            if (!cellularAllowed && isCellularOnlyConnected(context)) {
                activeNetworkLabel = describeCurrentNetwork(context)
                cellularPromptMode = "initial"
                isPlaying = false
                controller.exoPlayer?.pause()
                return@LaunchedEffect
            }
            // Appendix §4: never pass cloud-drive share link to ExoPlayer
            val curRoute = currentRoutes.getOrNull(activeRouteIdx)
            if (curRoute?.routeType == com.reel.core.model.RouteType.CLOUD_DRIVE) {
                errorMsg = "该线路为${curRoute.cloudDisplayName ?: "网盘"}资源，需在网盘 App 或官网登录后使用"
                return@LaunchedEffect
            }
            errorMsg = "正在解析播放地址…"
            isLiveStream = false
            val resolved = onResolvePlayUrl(activeSiteKey, activeFlag, activeUrl)
            val targetUrl = resolved.url.trim()
            if (!targetUrl.startsWith("http://", ignoreCase = true) && !targetUrl.startsWith("https://", ignoreCase = true)) {
                val isCloudPayload = targetUrl.startsWith("eyJ") || targetUrl.contains("quark", true) || targetUrl.contains("ali", true)
                val msg = when {
                    isCloudPayload -> "当前线路为网盘资源，需在网盘 App/官网登录后使用"
                    targetUrl.startsWith("proxy://", ignoreCase = true) -> "当前线路依赖本地代理 (proxy://)，请切换其他线路"
                    else -> "未能解析出直链播放地址，请切换其他线路\n(${targetUrl.take(48)})"
                }
                handleFailureAndAutoSwitch("unresolvable_url", msg)
                return@LaunchedEffect
            }
            if (resolved.needParse) {
                handleFailureAndAutoSwitch("need_parse", "当前线路需要网页嗅探解析 (parse=1)，请切换其他直连线路")
                return@LaunchedEffect
            }
            errorMsg = null
            resolvedStreamUrl = targetUrl
            val routeHeaders = currentRoutes.getOrNull(activeRouteIdx)?.headers.orEmpty() + resolved.headers
            val req = HeaderExtractor.extract(targetUrl, routeHeaders)
            val siteAtLaunch = activeSiteKey
            val prefetchEnabled = runCatching { prefs.vodPrefetchEnabled.first() }.getOrDefault(true)
            controller.configureVodOptions(VodPlaybackOptions(prefetchEnabled = prefetchEnabled))
            val launchResumePos = positionMs.takeIf { it > 3_000L } ?: if (activeUrl == initialUrl) startPositionMs else 0L
            playerInstance = controller.play(
                request = req,
                startPositionMs = launchResumePos,
                onReady = { firstFrameMs ->
                    failoverTimeoutJob?.cancel()
                    scope.launch { onPlaybackSucceeded(siteAtLaunch, firstFrameMs) }
                },
                onError = { err ->
                    val detail = ReelPlayerController.formatPlaybackError(err)
                    handleFailureAndAutoSwitch(err.errorCodeName, "当前线路播放失败，请切换其他线路\n($detail)")
                },
                onSevereRebuffer = { reason ->
                    if (isPlaying && cellularPromptMode == null && !isLiveStream) {
                        handleFailureAndAutoSwitch(reason, "当前线路卡顿严重，请切换其他线路", isRebuffer = true)
                    }
                }
            )
            isPlaying = true
            // 10-second first-frame timeout auto-failover if stream hangs in buffering
            failoverTimeoutJob?.cancel()
            failoverTimeoutJob = scope.launch {
                delay(10_000L)
                if (controller.currentPositionMs() <= launchResumePos + 500L && isPlaying && cellularPromptMode == null) {
                    handleFailureAndAutoSwitch("timeout_10s", "当前线路加载超时，请切换其他线路")
                }
            }
        }
    }

    // Periodic progress update & persistence
    LaunchedEffect(playerInstance) {
        var tick = 0
        while (true) {
            delay(1000L)
            val live = if (errorMsg != null) false else controller.isCurrentStreamLive()
            isLiveStream = live
            if (!live) {
                positionMs = controller.currentPositionMs()
                durationMs = controller.durationMs()
                skipPolicy.checkIntroSkip(positionMs)?.let { controller.seekTo(it) }
                tick++
                if (tick % 5 == 0 && durationMs > 0L) {
                    onSaveProgress(positionMs, durationMs, activeEpIndex, activeEpName)
                }
            }
        }
    }

    // Auto-hide controls after 3.5s
    LaunchedEffect(controlsVisible, drawerMode) {
        if (controlsVisible && drawerMode == null) {
            delay(3500L)
            controlsVisible = false
        }
    }

    var longPressMode by remember { mutableStateOf<String?>(null) } // "ff" | "rw" | null
    var isDraggingSeek by remember { mutableStateOf(false) }
    var dragBasePosMs by remember { mutableLongStateOf(0L) }
    var dragDeltaMs by remember { mutableLongStateOf(0L) }
    var dragTargetPosMs by remember { mutableLongStateOf(0L) }
    var doubleTapHint by remember { mutableStateOf<String?>(null) } // "rw" | "ff" | null
    var doubleTapJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(drawerMode, isLiveStream, durationMs) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        if (drawerMode != null || isLiveStream || durationMs <= 0L) return@detectHorizontalDragGestures
                        if (longPressMode != null) {
                            controller.setSpeed(speeds[speedIdx])
                            longPressMode = null
                        }
                        dragBasePosMs = controller.currentPositionMs().coerceAtLeast(0L)
                        dragDeltaMs = 0L
                        dragTargetPosMs = dragBasePosMs
                        isDraggingSeek = true
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        if (!isDraggingSeek || durationMs <= 0L) return@detectHorizontalDragGestures
                        change.consume()
                        val fullWidthSpanMs = (durationMs * 0.15).toLong().coerceIn(60_000L, 180_000L)
                        val deltaThisStep = ((dragAmount / size.width.coerceAtLeast(1)) * fullWidthSpanMs).toLong()
                        dragDeltaMs += deltaThisStep
                        dragTargetPosMs = (dragBasePosMs + dragDeltaMs).coerceIn(0L, durationMs)
                    },
                    onDragEnd = {
                        if (isDraggingSeek) {
                            controller.seekTo(dragTargetPosMs)
                            positionMs = dragTargetPosMs
                            isDraggingSeek = false
                        }
                    },
                    onDragCancel = {
                        isDraggingSeek = false
                    }
                )
            }
            .pointerInput(speeds, speedIdx, drawerMode, isLiveStream, durationMs) {
                detectTapGestures(
                    onTap = {
                        if (drawerMode != null) drawerMode = null else controlsVisible = !controlsVisible
                    },
                    onDoubleTap = { offset ->
                        if (drawerMode != null || isLiveStream || durationMs <= 0L) return@detectTapGestures
                        val isRightHalf = offset.x >= size.width / 2f
                        val delta = if (isRightHalf) 10_000L else -10_000L
                        val target = (controller.currentPositionMs() + delta).coerceIn(0L, durationMs)
                        controller.seekTo(target)
                        positionMs = target
                        doubleTapHint = if (isRightHalf) "ff" else "rw"
                        doubleTapJob?.cancel()
                        doubleTapJob = scope.launch {
                            delay(650L)
                            doubleTapHint = null
                        }
                    },
                    onPress = { offset ->
                        val isRightHalf = offset.x >= size.width / 2f
                        val holdJob = scope.launch {
                            delay(280L)
                            if (isLiveStream) return@launch
                            if (isRightHalf) {
                                longPressMode = "ff"
                                controller.setSpeed(2.0f)
                            } else {
                                longPressMode = "rw"
                                while (true) {
                                    val target = (controller.currentPositionMs() - 800L).coerceAtLeast(0L)
                                    controller.seekTo(target)
                                    positionMs = target
                                    delay(400L)
                                }
                            }
                        }
                        tryAwaitRelease()
                        holdJob.cancel()
                        if (longPressMode != null) {
                            controller.setSpeed(speeds[speedIdx])
                            longPressMode = null
                        }
                    }
                )
            }
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    player = playerInstance
                }
            },
            update = { it.player = playerInstance },
            modifier = Modifier.fillMaxSize()
        )

        AnimatedVisibility(
            visible = longPressMode != null,
            enter = fadeIn(tween(140)) + scaleIn(initialScale = 0.90f, animationSpec = tween(160, easing = LamplitMotion.CinemaEasing)),
            exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.92f, animationSpec = tween(120)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 24.dp)
        ) {
            Surface(
                color = Color(0xCC16130F),
                shape = RoundedCornerShape(18.dp)
            ) {
                Text(
                    text = if (longPressMode == "ff") "2.0× 快进中 ››" else "‹‹ 2.0× 快退中",
                    color = ReelColors.Lamp,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = doubleTapHint != null,
            enter = fadeIn(tween(120)) + scaleIn(initialScale = 0.86f, animationSpec = tween(160, easing = LamplitMotion.CinemaEasing)),
            exit = fadeOut(tween(180)) + scaleOut(targetScale = 0.92f, animationSpec = tween(160)),
            modifier = Modifier
                .align(if (doubleTapHint == "ff") Alignment.CenterEnd else Alignment.CenterStart)
                .padding(horizontal = 56.dp)
        ) {
            Surface(
                color = Color(0xCC16130F),
                shape = RoundedCornerShape(22.dp)
            ) {
                Text(
                    text = if (doubleTapHint == "ff") "+10s ››" else "‹‹ -10s",
                    color = ReelColors.Lamp,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = isDraggingSeek,
            enter = fadeIn(tween(120)) + scaleIn(initialScale = 0.92f, animationSpec = tween(150, easing = LamplitMotion.CinemaEasing)),
            exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.94f, animationSpec = tween(120)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            val deltaSec = ((dragTargetPosMs - dragBasePosMs) / 1000L)
            val deltaLabel = when {
                deltaSec > 0 -> "+${deltaSec}s"
                deltaSec < 0 -> "${deltaSec}s"
                else -> "0s"
            }
            Surface(
                color = Color(0xD916130F),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = "${formatTime(dragTargetPosMs)} / ${formatTime(durationMs)}",
                        color = ReelColors.Paper,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = deltaLabel,
                        color = ReelColors.Lamp,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = errorMsg != null,
            enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.95f, animationSpec = tween(180, easing = LamplitMotion.CinemaEasing)),
            exit = fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            val msg = errorMsg.orEmpty()
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .background(ReelColors.Ink2.copy(alpha = 0.92f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 22.dp, vertical = 14.dp)
            ) {
                Text(text = msg, color = ReelColors.Paper, fontSize = 13.5.sp)
                if (routes.size > 1 && !msg.startsWith("正在解析")) {
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { drawerMode = "route" },
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = ReelColors.Lamp, contentColor = ReelColors.LampInk),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
                    ) { Text("切换线路", fontWeight = FontWeight.Bold, fontSize = 13.sp) }
                }
            }
        }

        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(tween(200, easing = LamplitMotion.CinemaEasing)),
            exit = fadeOut(tween(220, easing = LamplitMotion.ExitEasing)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color(0x99000000),
                                Color.Transparent,
                                Color.Transparent,
                                Color(0xBF000000)
                            )
                        )
                    )
                    .padding(horizontal = 22.dp, vertical = 14.dp)
            ) {
                // Top bar
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = ReelColors.Paper)
                    }
                    Text(
                        text = title,
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = ReelColors.Paper
                    )
                    if (activeEpName.isNotBlank()) {
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = activeEpName,
                            fontSize = 13.sp,
                            color = ReelColors.Dim,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    IconButton(onClick = onToggleOrientation) {
                        Icon(Icons.Default.ScreenRotation, contentDescription = "横竖屏切换", tint = ReelColors.Paper)
                    }
                    IconButton(onClick = {
                        drawerMode = "cast"
                        dlnaStatus = null
                        dlnaSearching = true
                        scope.launch {
                            dlnaDevices = runCatching { dlnaCaster.discoverDevices() }.getOrDefault(emptyList())
                            dlnaSearching = false
                        }
                    }) {
                        Icon(Icons.Default.Cast, contentDescription = "DLNA 投屏", tint = ReelColors.Paper)
                    }
                    IconButton(onClick = onEnterPip) {
                        Icon(Icons.Default.PictureInPictureAlt, contentDescription = "画中画", tint = ReelColors.Paper)
                    }
                }

                // Center Play/Pause with tactile spring + icon crossfade
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(64.dp)
                        .background(ReelColors.Ink.copy(alpha = 0.56f), CircleShape)
                        .lamplitPressable(scaleDown = 0.88f, hapticOnClick = true) {
                            isPlaying = controller.togglePlayPause()
                        }
                ) {
                    AnimatedContent(
                        targetState = isPlaying,
                        transitionSpec = {
                            (fadeIn(tween(130)) + scaleIn(initialScale = 0.82f, animationSpec = tween(150))) togetherWith
                                (fadeOut(tween(110)) + scaleOut(targetScale = 0.85f, animationSpec = tween(110)))
                        },
                        label = "player_center_play_pause"
                    ) { playing ->
                        Icon(
                            if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "播放/暂停",
                            tint = ReelColors.Paper,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }

                // Bottom bar
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                ) {
                    if (isLiveStream) {
                        Row(
                            modifier = Modifier.padding(bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(ReelColors.LiveRed, CircleShape)
                            )
                            Text(
                                text = "直播中",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = ReelColors.Paper
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(formatTime(positionMs), fontSize = 12.sp, color = ReelColors.Dim)
                            Text(formatTime(durationMs), fontSize = 12.sp, color = ReelColors.Dim)
                        }
                        Slider(
                            value = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                            onValueChange = { frac ->
                                if (durationMs > 0) {
                                    val target = (frac * durationMs).toLong()
                                    positionMs = target
                                    controller.seekTo(target)
                                }
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = ReelColors.Lamp,
                                activeTrackColor = ReelColors.Lamp,
                                inactiveTrackColor = Color(0x33EFE7DA)
                            )
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val episodes = routes.getOrNull(activeRouteIdx)?.episodes.orEmpty()
                        if (episodes.size > 1) {
                            IconButton(onClick = {
                                val next = episodes.firstOrNull { it.index == activeEpIndex + 1 }
                                if (next != null) {
                                    activeEpIndex = next.index
                                    activeEpName = next.name
                                    activeUrl = next.playUrl
                                }
                            }) {
                                Icon(Icons.Default.SkipNext, contentDescription = "下一集", tint = ReelColors.Paper)
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = {
                            speedIdx = (speedIdx + 1) % speeds.size
                            controller.setSpeed(speeds[speedIdx])
                        }) {
                            Text("${speeds[speedIdx]}×", color = ReelColors.Paper, fontSize = 13.sp)
                        }
                        if (episodes.size > 1) {
                            TextButton(onClick = { drawerMode = "eps" }) {
                                Text("选集", color = ReelColors.Paper, fontSize = 13.sp)
                            }
                        }
                        if (routes.isNotEmpty()) {
                            TextButton(onClick = { drawerMode = "route" }) {
                                Text(routes.getOrNull(activeRouteIdx)?.siteName ?: "线路", color = ReelColors.Lamp, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }

        // Right-side Drawer for Routes or Episodes with smooth slide-in
        AnimatedVisibility(
            visible = drawerMode != null,
            enter = slideInHorizontally(
                animationSpec = tween(240, easing = LamplitMotion.CinemaEasing),
                initialOffsetX = { it }
            ) + fadeIn(tween(180)),
            exit = slideOutHorizontally(
                animationSpec = tween(200, easing = LamplitMotion.ExitEasing),
                targetOffsetX = { it }
            ) + fadeOut(tween(150)),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(280.dp)
        ) {
            Surface(
                color = ReelColors.Ink.copy(alpha = 0.96f),
                modifier = Modifier.fillMaxSize()
            ) {
                Column(Modifier.padding(20.dp)) {
                    Text(
                        text = when (drawerMode) {
                            "route" -> "切换线路"
                            "cast" -> "家庭接力与客厅投屏"
                            else -> "选集"
                        },
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = ReelColors.Paper
                    )
                    Spacer(Modifier.height(14.dp))
                    if (drawerMode == "cast") {
                        val syncState by lanSyncEngine.uiState.collectAsState()
                        val familyPeers = syncState.trustedPeers
                        if (dlnaStatus != null) {
                            Text(dlnaStatus!!, fontSize = 12.5.sp, color = ReelColors.Lamp, modifier = Modifier.padding(bottom = 10.dp))
                        }
                        if (familyPeers.isNotEmpty()) {
                            Text(
                                text = "掌灯家庭接力（TV / Pad 原生续播）",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ReelColors.Lamp,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                familyPeers.forEach { peer ->
                                    Surface(
                                        onClick = {
                                            dlnaStatus = "正在接力至 ${peer.deviceName}…"
                                            scope.launch {
                                                val req = com.reel.core.data.sync.HandoffPlayRequest(
                                                    mediaId = mediaId,
                                                    title = title,
                                                    posterUrl = posterUrl,
                                                    backdropUrl = backdropUrl,
                                                    siteKey = activeSiteKey,
                                                    siteName = siteName,
                                                    vodId = vodId,
                                                    episodeIndex = (activeEpIndex - 1).coerceAtLeast(0),
                                                    episodeName = activeEpName,
                                                    positionMs = positionMs,
                                                    durationMs = durationMs
                                                )
                                                lanSyncEngine.sendHandoff(peer, req)
                                                    .onSuccess {
                                                        controller.exoPlayer?.pause()
                                                        isPlaying = false
                                                        dlnaStatus = "已接力到 ${peer.deviceName} 续播"
                                                    }
                                                    .onFailure { err ->
                                                        dlnaStatus = "接力失败：${err.message ?: "请确认对方已打开掌灯"}"
                                                    }
                                            }
                                        },
                                        color = ReelColors.Ink2,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(Modifier.padding(12.dp)) {
                                            Text(peer.deviceName, fontSize = 14.sp, color = ReelColors.Paper, fontWeight = FontWeight.Medium)
                                            Text("原生续播 · 手机锁屏不断", fontSize = 11.sp, color = ReelColors.Dim)
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                            Text(
                                text = "DLNA 客厅投屏",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ReelColors.Dim,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                        }
                        if (dlnaSearching) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(color = ReelColors.Lamp, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                                Text("正在搜索同一 Wi-Fi 下的电视/盒子…", fontSize = 12.5.sp, color = ReelColors.Dim)
                            }
                        } else if (dlnaDevices.isEmpty()) {
                            Text("未发现可投屏设备，请确认手机与电视连接同一 Wi-Fi 且电视已开启投屏接收。", fontSize = 12.5.sp, color = ReelColors.Dim, lineHeight = 19.sp)
                            Spacer(Modifier.height(12.dp))
                            OutlinedButton(
                                onClick = {
                                    dlnaSearching = true
                                    scope.launch {
                                        dlnaDevices = runCatching { dlnaCaster.discoverDevices() }.getOrDefault(emptyList())
                                        dlnaSearching = false
                                    }
                                },
                                shape = RoundedCornerShape(18.dp)
                            ) { Text("重新搜索", color = ReelColors.Paper) }
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                itemsIndexed(dlnaDevices) { _, dev ->
                                    Surface(
                                        onClick = {
                                            if (!resolvedStreamUrl.startsWith("http", ignoreCase = true)) {
                                                dlnaStatus = "当前视频未解析为网络直链，暂不支持投屏"
                                                return@Surface
                                            }
                                            dlnaStatus = "正在投屏至 ${dev.friendlyName}…"
                                            scope.launch {
                                                val ok = dlnaCaster.cast(dev.controlUrl, resolvedStreamUrl, title)
                                                dlnaStatus = if (ok) "已投屏至 ${dev.friendlyName}" else "投屏失败，请重试"
                                            }
                                        },
                                        color = ReelColors.Ink2,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = dev.friendlyName,
                                            fontSize = 14.sp,
                                            color = ReelColors.Paper,
                                            modifier = Modifier.padding(14.dp)
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (drawerMode == "route") {
                            itemsIndexed(currentRoutes) { idx, r ->
                                val selected = idx == activeRouteIdx
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            if (selected) ReelColors.Lamp.copy(alpha = 0.12f) else Color.Transparent,
                                            RoundedCornerShape(4.dp)
                                        )
                                        .clickable {
                                            activeRouteIdx = idx
                                            activeSiteKey = r.siteKey
                                            activeFlag = r.flag
                                            val ep = r.episodes.firstOrNull { it.index == activeEpIndex } ?: r.episodes.firstOrNull()
                                            if (ep != null) {
                                                activeEpIndex = ep.index
                                                activeEpName = ep.name
                                                activeUrl = ep.playUrl
                                            }
                                            drawerMode = null
                                        }
                                        .padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(r.siteName, color = if (selected) ReelColors.Lamp else ReelColors.Dim, fontSize = 14.sp)
                                    r.latencyMs?.let { Text("${it}ms", color = ReelColors.Faint, fontSize = 12.sp) }
                                }
                            }
                        } else {
                            val eps: List<Episode> = currentRoutes.getOrNull(activeRouteIdx)?.episodes.orEmpty()
                            itemsIndexed(eps) { _, ep ->
                                val selected = ep.index == activeEpIndex
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            if (selected) ReelColors.Lamp.copy(alpha = 0.12f) else Color.Transparent,
                                            RoundedCornerShape(4.dp)
                                        )
                                        .clickable {
                                            activeEpIndex = ep.index
                                            activeEpName = ep.name
                                            activeUrl = ep.playUrl
                                            drawerMode = null
                                        }
                                        .padding(12.dp)
                                ) {
                                    Text(ep.name, color = if (selected) ReelColors.Lamp else ReelColors.Dim, fontSize = 14.sp)
                                }
                            }
                        }
                    }
                    }
                }
            }
        }

        // Mobile-data playback warning & Wi-Fi -> Cellular switch pause dialog
        cellularPromptMode?.let { mode ->
            val isSwitched = mode == "switched"
            val remainMs = if (durationMs > 0L) (durationMs - positionMs).coerceAtLeast(0L) else 0L
            val trafficMsg = formatConciseCellularMessage(
                isSwitched = isSwitched,
                durationMs = durationMs,
                remainMs = if (isSwitched) remainMs else durationMs
            )
            AlertDialog(
                onDismissRequest = {
                    if (isSwitched) cellularPromptMode = null else onBack()
                },
                containerColor = ReelColors.Ink2,
                title = {
                    Text(
                        text = if (isSwitched) "已切换至移动数据" else "正在使用移动数据",
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        color = ReelColors.Paper
                    )
                },
                text = {
                    Text(
                        text = trafficMsg,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = ReelColors.Lamp,
                        lineHeight = 20.sp
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        cellularAllowed = true
                        cellularPromptMode = null
                        if (isSwitched) {
                            controller.exoPlayer?.play()
                            isPlaying = true
                        }
                    }) {
                        Text("继续播放", color = ReelColors.Lamp, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = {
                        cellularPromptMode = null
                        if (!isSwitched) onBack()
                    }) {
                        Text(if (isSwitched) "保持暂停" else "暂不播放", color = ReelColors.Dim)
                    }
                }
            )
        }
    }
}

private fun isWifiConnected(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
}

private fun isCellularOnlyConnected(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    return caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
        !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
        !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
}

private fun describeCurrentNetwork(context: Context): String {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return "未知网络"
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "无网络连接"
    return when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动数据（流量）"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "有线网络"
        else -> "其他网络"
    }
}

private fun formatConciseCellularMessage(isSwitched: Boolean, durationMs: Long, remainMs: Long): String {
    val effectiveMs = if (remainMs > 0L) remainMs else durationMs
    if (effectiveMs <= 0L) {
        return if (isSwitched) "已暂停播放，高清约消耗 0.9 – 1.3 GB / 小时" else "高清预计消耗约 0.9 – 1.3 GB / 小时"
    }
    val minutes = (effectiveMs / 60_000.0).coerceAtLeast(1.0)
    val lowMb = (minutes * 14.0).toInt().coerceAtLeast(10)
    val highMb = (minutes * 22.0).toInt().coerceAtLeast(lowMb + 10)
    fun fmt(mb: Int): String = if (mb >= 1024) "%.1f GB".format(mb / 1024.0) else "$mb MB"
    val range = "${fmt(lowMb)} – ${fmt(highMb)}"
    return if (isSwitched) "已暂停播放，剩余约消耗 $range 流量" else "本片预计消耗约 $range 流量"
}

private fun formatTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
