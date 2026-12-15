package com.reel.tv

import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.reel.core.data.MediaRepository
import com.reel.core.data.sync.LanSyncEngine
import com.reel.core.data.sync.SyncDeviceType
import com.reel.core.database.prefs.ReelPreferences
import com.reel.core.designsystem.theme.ReelColors
import com.reel.core.designsystem.theme.ReelTheme
import com.reel.core.model.WatchHistory
import com.reel.core.source.spider.SpiderOverlaySilencer
import com.reel.tv.player.TvVodPlayerActivity
import com.reel.tv.ui.components.TvDestination
import com.reel.tv.ui.components.TvNavRail
import com.reel.tv.ui.components.TvNavRailCollapsedWidth
import com.reel.tv.ui.detail.TvDetailScreen
import com.reel.tv.ui.follows.TvFollowsScreen
import com.reel.tv.ui.home.TvHomeScreen
import com.reel.tv.ui.library.TvLibraryScreen
import com.reel.tv.ui.live.TvLiveScreen
import com.reel.tv.ui.search.TvSearchScreen
import com.reel.tv.ui.settings.TvSettingsScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import javax.inject.Inject

@AndroidEntryPoint
class MainTvActivity : ComponentActivity() {

    @Inject lateinit var prefs: ReelPreferences
    @Inject lateinit var lanSyncEngine: LanSyncEngine
    @Inject lateinit var repository: MediaRepository

    override fun onStart() {
        super.onStart()
        lanSyncEngine.start(SyncDeviceType.TV)
    }

    override fun onResume() {
        super.onResume()
        lanSyncEngine.requestSilentSync()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            lanSyncEngine.stop()
        }
    }

    private var activeScreenKeyHandler: ((KeyEvent) -> Boolean)? = null
    private var globalBackHandler: (() -> Boolean)? = null
    private var recoverFocusHandler: (() -> Boolean)? = null
    @Volatile private var hasComposeFocus: Boolean = false

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Normalize logical canvas height to standard 720dp (1280x720dp on 16:9) across ALL TVs & 4K projectors.
        // Fixes 320dpi/640dpi projectors (like JMGO) where Android defaults to 960x540dp and blows up every UI element by 1.33x.
        val targetDensity = (resources.displayMetrics.heightPixels / 720f).coerceAtLeast(1.0f)
        val tvNormalizedDensity = Density(density = targetDensity, fontScale = 1.0f)

        val fastTvBringIntoView = object : BringIntoViewSpec {
            override val scrollAnimationSpec: AnimationSpec<Float> =
                tween(durationMillis = 140, easing = FastOutSlowInEasing)

            // Reserve density-scaled leading/trailing margins so:
            // 1. 1.05x-1.08x scaled focus rings NEVER clip against leading edges
            // 2. Non-focusable poster titles + metadata (~60dp below the focusable poster box)
            //    ALWAYS scroll completely into view above the bottom edge on 1080p & 4K screens.
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                val leadingMargin = (44f * targetDensity).coerceAtMost(containerSize * 0.12f)
                val trailingMargin = (96f * targetDensity).coerceAtMost(containerSize * 0.18f)
                val leading = offset - leadingMargin
                val trailing = offset + size + trailingMargin
                return when {
                    leading < 0f && trailing <= containerSize -> leading
                    trailing > containerSize && leading >= 0f -> trailing - containerSize
                    leading < 0f -> leading
                    else -> 0f
                }
            }
        }

        setContent {
            ReelTheme {
                var pendingInvite by remember { mutableStateOf<com.reel.core.data.sync.FamilyInviteRequest?>(null) }
                val tvScope = rememberCoroutineScope()
                LaunchedEffect(Unit) {
                    lanSyncEngine.incomingInvite.collect { invite ->
                        pendingInvite = invite
                    }
                }
                LaunchedEffect(Unit) {
                    lanSyncEngine.incomingHandoff.collect { req ->
                        repository.saveWatchProgress(
                            WatchHistory(
                                mediaId = req.mediaId,
                                title = req.title,
                                posterUrl = req.posterUrl,
                                backdropUrl = req.backdropUrl,
                                siteKey = req.siteKey,
                                siteName = req.siteName,
                                vodId = req.vodId,
                                episodeIndex = req.episodeIndex,
                                episodeName = req.episodeName,
                                positionMs = req.positionMs,
                                durationMs = req.durationMs,
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                        Toast.makeText(
                            this@MainTvActivity,
                            "已接力播放：${req.title}（来自 ${req.fromDeviceName}）",
                            Toast.LENGTH_SHORT
                        ).show()
                        startActivity(
                            TvVodPlayerActivity.createIntent(
                                context = this@MainTvActivity,
                                mediaId = req.mediaId,
                                routeIndex = 0,
                                episodeIndex = req.episodeIndex
                            )
                        )
                    }
                }
                CompositionLocalProvider(
                    LocalDensity provides tvNormalizedDensity,
                    LocalBringIntoViewSpec provides fastTvBringIntoView
                ) {
                    TvAppRoot(
                        prefs = prefs,
                        registerScreenKeyHandler = { activeScreenKeyHandler = it },
                        registerGlobalBackHandler = { globalBackHandler = it },
                        registerFocusRecovery = { handler -> recoverFocusHandler = handler },
                        onRootFocusChanged = { hasComposeFocus = it },
                        onExitApp = { finish() }
                    )

                    pendingInvite?.let { invite ->
                        val acceptFocus = remember { FocusRequester() }
                        LaunchedEffect(invite) {
                            kotlinx.coroutines.delay(120L)
                            runCatching { acceptFocus.requestFocus() }
                        }
                        androidx.compose.ui.window.Dialog(onDismissRequest = { pendingInvite = null }) {
                            Column(
                                modifier = Modifier
                                    .width(540.dp)
                                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                                    .background(ReelColors.Ink2)
                                    .border(2.dp, ReelColors.Lamp.copy(alpha = 0.7f), androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                                    .padding(28.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                Text(
                                    text = "收到家庭同步组邀请",
                                    color = ReelColors.Paper,
                                    fontFamily = com.reel.tv.ui.components.TvFontFamily,
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                                    fontSize = 26.sp
                                )
                                Text(
                                    text = "「${invite.fromDeviceName}」邀请本台电视加入家庭同步组（家庭码 ${invite.familyId}）。同意后将自动同步继续观看、追剧与影视源（保留电视端短剧开关）。",
                                    color = ReelColors.BodyText,
                                    fontFamily = com.reel.tv.ui.components.TvFontFamily,
                                    fontSize = 18.sp,
                                    lineHeight = 26.sp
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.End)
                                ) {
                                    com.reel.tv.ui.components.TvActionButton(
                                        text = "拒绝",
                                        onClick = { pendingInvite = null }
                                    )
                                    com.reel.tv.ui.components.TvActionButton(
                                        text = "同意加入",
                                        primary = true,
                                        modifier = Modifier.focusRequester(acceptFocus),
                                        onClick = {
                                            pendingInvite = null
                                            tvScope.launch {
                                                lanSyncEngine.acceptIncomingInvite(invite)
                                                    .onSuccess { summary ->
                                                        Toast.makeText(
                                                            this@MainTvActivity,
                                                            if (summary.totalChanges > 0) "已加入家庭组并同步 ${summary.totalChanges} 项数据" else "已加入家庭组 ${invite.familyId}",
                                                            Toast.LENGTH_LONG
                                                        ).show()
                                                    }
                                                    .onFailure { err ->
                                                        Toast.makeText(
                                                            this@MainTvActivity,
                                                            "加入失败：${err.message ?: "网络异常"}",
                                                            Toast.LENGTH_LONG
                                                        ).show()
                                                    }
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        SpiderOverlaySilencer.attach(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            window?.decorView?.postDelayed({
                if (!hasComposeFocus) {
                    recoverFocusHandler?.invoke()
                }
            }, 120L)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (activeScreenKeyHandler?.invoke(event) == true) return true
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (!hasComposeFocus && isNavigationKey(event.keyCode)) {
                if (recoverFocusHandler?.invoke() == true) return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (globalBackHandler?.invoke() == true) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isNavigationKey(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_MENU,
        KeyEvent.KEYCODE_BACK -> true
        else -> false
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TvAppRoot(
    prefs: ReelPreferences,
    registerScreenKeyHandler: (((KeyEvent) -> Boolean)?) -> Unit,
    registerGlobalBackHandler: (() -> Boolean) -> Unit,
    registerFocusRecovery: ((() -> Boolean)) -> Unit,
    onRootFocusChanged: (Boolean) -> Unit,
    onExitApp: () -> Unit
) {
    val context = LocalContext.current
    var destination by remember { mutableStateOf(TvDestination.HOME) }
    var detailMediaId by remember { mutableStateOf<String?>(null) }
    var lastOpenedMediaId by remember { mutableStateOf<String?>(null) }
    var restoreMediaTick by remember { mutableIntStateOf(0) }
    var isRailFocused by remember { mutableStateOf(false) }
    var enterContentTick by remember { mutableIntStateOf(0) }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }
    val railFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        if (prefs.launchDirectlyToLive.first()) {
            destination = TvDestination.LIVE
        } else {
            // Default remote focus directly onto the "首页" menu item on app launch
            repeat(6) {
                delay(50L)
                if (runCatching { railFocusRequester.requestFocus() }.isSuccess) return@LaunchedEffect
            }
        }
    }

    LaunchedEffect(destination, detailMediaId) {
        registerFocusRecovery {
            if (destination == TvDestination.LIVE || detailMediaId != null) {
                false
            } else {
                runCatching { railFocusRequester.requestFocus() }.isSuccess
            }
        }
    }

    fun openDetail(mediaId: String) {
        lastOpenedMediaId = mediaId
        detailMediaId = mediaId
    }

    fun closeDetail() {
        detailMediaId = null
        restoreMediaTick += 1
    }

    // When returning from Detail, immediately anchor focus to the current destination's menu item
    // so Compose never falls back to the very first rail item ("搜索").
    LaunchedEffect(restoreMediaTick) {
        if (restoreMediaTick > 0) {
            repeat(4) {
                delay(20L)
                if (runCatching { railFocusRequester.requestFocus() }.isSuccess) return@LaunchedEffect
            }
        }
    }

    LaunchedEffect(destination, detailMediaId, isRailFocused) {
        registerGlobalBackHandler {
            if (detailMediaId != null) {
                closeDetail()
                true
            } else if (!isRailFocused) {
                runCatching { railFocusRequester.requestFocus() }
                true
            } else {
                val now = System.currentTimeMillis()
                if (now - lastBackPressMs < 2_000L) {
                    onExitApp()
                } else {
                    lastBackPressMs = now
                    Toast.makeText(context, "再按一次返回退出掌灯", Toast.LENGTH_SHORT).show()
                }
                true
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Ink)
            .onFocusChanged { onRootFocusChanged(it.hasFocus) }
    ) {
        if (destination == TvDestination.LIVE) {
            TvLiveScreen(
                registerKeyHandler = registerScreenKeyHandler,
                onExitLive = {
                    destination = TvDestination.HOME
                    enterContentTick += 1
                }
            )
        } else {
            // Note: Do NOT use Compose 1.7 Modifier.focusRestorer() around dynamic LazyColumns
            // (triggers known Compose "Release should only be called once" crash in Settings).
            // Instead each screen explicitly restores focus to lastOpenedMediaId / firstItemFocusRequester.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .focusProperties { canFocus = (detailMediaId == null) }
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = TvNavRailCollapsedWidth)
                        .focusProperties {
                            exit = { direction ->
                                if (direction == FocusDirection.Left) railFocusRequester else FocusRequester.Default
                            }
                        }
                        .focusGroup()
                ) {
                    when (destination) {
                        TvDestination.HOME -> TvHomeScreen(
                            enterContentTick = enterContentTick,
                            restoreMediaId = lastOpenedMediaId,
                            restoreMediaTick = restoreMediaTick,
                            onOpenDetail = ::openDetail,
                            onResumePlay = { hist ->
                                context.startActivity(
                                    TvVodPlayerActivity.createIntent(
                                        context,
                                        hist.mediaId,
                                        0,
                                        hist.episodeIndex ?: 0
                                    )
                                )
                            },
                            onOpenLive = { destination = TvDestination.LIVE }
                        )
                        TvDestination.SEARCH -> TvSearchScreen(
                            enterContentTick = enterContentTick,
                            onOpenDetail = ::openDetail
                        )
                        TvDestination.LIBRARY -> TvLibraryScreen(
                            enterContentTick = enterContentTick,
                            onOpenDetail = ::openDetail
                        )
                        TvDestination.FOLLOWS -> TvFollowsScreen(
                            enterContentTick = enterContentTick,
                            onOpenDetail = ::openDetail,
                            onResumePlay = { hist ->
                                context.startActivity(
                                    TvVodPlayerActivity.createIntent(
                                        context,
                                        hist.mediaId,
                                        0,
                                        hist.episodeIndex ?: 0
                                    )
                                )
                            }
                        )
                        TvDestination.SETTINGS -> TvSettingsScreen(
                            enterContentTick = enterContentTick
                        )
                        TvDestination.LIVE -> Unit
                    }
                }

                TvNavRail(
                    selected = destination,
                    onSelectAndEnterContent = { target ->
                        destination = target
                        if (target != TvDestination.LIVE) {
                            enterContentTick += 1
                        }
                    },
                    onEnterCurrentContent = {
                        if (destination != TvDestination.LIVE) {
                            enterContentTick += 1
                        }
                    },
                    onRailFocusChanged = { isRailFocused = it },
                    railFocusRequester = railFocusRequester
                )
            }

            detailMediaId?.let { id ->
                TvDetailScreen(
                    mediaId = id,
                    onPlayEpisode = { mediaId, routeIdx, epIdx ->
                        context.startActivity(TvVodPlayerActivity.createIntent(context, mediaId, routeIdx, epIdx))
                    },
                    onBack = ::closeDetail
                )
            }
        }
    }
}
