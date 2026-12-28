package com.reel.phone

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Alignment
import kotlinx.coroutines.flow.drop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.reel.core.data.MediaRepository
import com.reel.core.data.sync.LanSyncEngine
import com.reel.core.data.sync.SyncDeviceType
import com.reel.core.designsystem.theme.ReelColors
import com.reel.core.designsystem.theme.ReelTheme
import com.reel.core.model.WatchHistory
import com.reel.core.source.spider.SpiderOverlaySilencer
import com.reel.phone.navigation.ReelNavHost
import com.reel.phone.player.PlayerActivity
import com.reel.phone.share.SourceShareHelper
import com.reel.phone.ui.me.FamilySyncGlobalBanner
import com.reel.phone.update.AppUpdateChecker
import com.reel.phone.update.AppUpdateInfo
import android.widget.Toast
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var updateChecker: AppUpdateChecker

    @Inject
    lateinit var lanSyncEngine: LanSyncEngine

    @Inject
    lateinit var repository: MediaRepository

    private fun currentSyncDeviceType(): SyncDeviceType =
        if (resources.configuration.smallestScreenWidthDp >= 600) SyncDeviceType.TABLET else SyncDeviceType.PHONE

    private fun syncPhonePortraitPolicy() {
        val isLargeScreen = resources.configuration.smallestScreenWidthDp >= 600
        requestedOrientation = if (isLargeScreen) {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    override fun onStart() {
        super.onStart()
        lanSyncEngine.start(currentSyncDeviceType())
    }

    override fun onResume() {
        super.onResume()
        syncPhonePortraitPolicy()
        lanSyncEngine.requestSilentSync()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            lanSyncEngine.stop()
        }
    }

    private sealed interface PendingSharedImport {
        data class Url(val name: String, val url: String) : PendingSharedImport
        data class LocalJson(val name: String, val rawJson: String) : PendingSharedImport
    }

    private val pendingSharedImport = mutableStateOf<PendingSharedImport?>(null)

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_VIEW) return
        val data = intent.data ?: return
        val scheme = data.scheme.orEmpty().lowercase()
        if (scheme == SourceShareHelper.DEEP_LINK_SCHEME) {
            val parsed = SourceShareHelper.parseDeepLinkUri(data.toString())
            if (parsed != null) {
                pendingSharedImport.value = PendingSharedImport.Url(parsed.name, parsed.url)
                intent.data = null
            }
        } else if (scheme == "content" || scheme == "file") {
            val raw = runCatching {
                contentResolver.openInputStream(data)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            }.getOrDefault("").trim()
            if (raw.startsWith("{") && (raw.contains("\"sites\"") || raw.contains("\"urls\""))) {
                val fileName = data.lastPathSegment?.substringAfterLast('/')
                    ?.removeSuffix(".json")
                    ?.ifBlank { "好友分享源" } ?: "好友分享源"
                pendingSharedImport.value = PendingSharedImport.LocalJson(fileName, raw)
                intent.data = null
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShareIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingShareIntent(intent)
        syncPhonePortraitPolicy()
        // Always force dark transparent system bars regardless of device light/dark mode
        // Prevents Huawei/HarmonyOS, Xiaomi/HyperOS, OPPO, Vivo from drawing a white bottom bar
        // or rendering black status-bar icons on our dark #16130F theme.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            @Suppress("DEPRECATION")
            window.isStatusBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        setContent {
            ReelTheme {
                var pendingUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }
                val pendingInvite by lanSyncEngine.pendingIncomingInvite.collectAsState()
                val syncBanner by lanSyncEngine.syncBannerEvent.collectAsState()

                // Auto-refresh Home right after receiving newly synced sources from a family peer
                LaunchedEffect(Unit) {
                    lanSyncEngine.sourcesChangedTick.drop(1).collect {
                        repository.onSourcesSyncedFromPeer(BuildConfig.TMDB_API_KEY)
                    }
                }
                var downloadProgress by remember { mutableStateOf<Int?>(null) }
                var downloadError by remember { mutableStateOf<String?>(null) }
                var needsInstallPermission by remember { mutableStateOf(false) }
                val updateScope = rememberCoroutineScope()

                // Silent startup update check (once per cold launch, no spinner/error on failure)
                LaunchedEffect(Unit) {
                    val upd = updateChecker.checkLatest(BuildConfig.VERSION_NAME).getOrNull()
                    if (upd != null) {
                        pendingUpdate = upd
                    }
                }

                // Receive LAN playback handoff from another family device (Phone / Pad / TV)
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
                        val media = repository.getMediaById(req.mediaId)
                        val route = media?.routes?.firstOrNull { it.siteKey == req.siteKey }
                            ?: media?.routes?.firstOrNull()
                        val epIdx = route?.let {
                            com.reel.core.model.EpisodeMatcher.resolveResumeIndex(it.episodes, req.episodeName, req.episodeIndex)
                        } ?: req.episodeIndex.coerceAtLeast(0)
                        val ep = route?.episodes?.getOrNull(epIdx)
                        if (route != null && ep != null && ep.playUrl.isNotBlank()) {
                            Toast.makeText(
                                this@MainActivity,
                                "已接力播放：${req.title}（来自 ${req.fromDeviceName}）",
                                Toast.LENGTH_SHORT
                            ).show()
                            PlayerActivity.launch(
                                context = this@MainActivity,
                                mediaId = req.mediaId,
                                title = req.title,
                                playUrl = ep.playUrl,
                                episodeName = ep.name,
                                episodeIndex = epIdx,
                                siteKey = route.siteKey,
                                siteName = route.siteName,
                                routeFlag = route.flag,
                                vodId = route.vodId,
                                startPositionMs = req.positionMs,
                                posterUrl = req.posterUrl?.takeIf { it.isNotBlank() } ?: media?.posterUrl,
                                backdropUrl = req.backdropUrl?.takeIf { it.isNotBlank() } ?: media?.backdropUrl
                            )
                        } else {
                            Toast.makeText(
                                this@MainActivity,
                                "收到 ${req.fromDeviceName} 接力：《${req.title}》，已置顶到继续观看",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }

                Box(Modifier.fillMaxSize()) {
                    ReelNavHost()
                    FamilySyncGlobalBanner(
                        event = syncBanner,
                        onDismiss = lanSyncEngine::dismissSyncBanner,
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                }

                pendingSharedImport.value?.let { shared ->
                    val displayName = when (shared) {
                        is PendingSharedImport.Url -> shared.name
                        is PendingSharedImport.LocalJson -> shared.name
                    }
                    val detailText = when (shared) {
                        is PendingSharedImport.Url -> "地址：${shared.url}"
                        is PendingSharedImport.LocalJson -> "本地 JSON 配置文件（${shared.rawJson.length} 字符）"
                    }
                    AlertDialog(
                        onDismissRequest = { pendingSharedImport.value = null },
                        containerColor = ReelColors.Ink2,
                        title = {
                            Text(
                                text = "收到朋友分享的影视源",
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Bold,
                                color = ReelColors.Paper
                            )
                        },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(displayName, color = ReelColors.Lamp, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                Text(detailText, color = ReelColors.BodyText, fontSize = 12.5.sp, lineHeight = 18.sp)
                                Text(
                                    "请确认来源可信后再导入（Type 3 爬虫源加载前会自动校验 MD5）。",
                                    color = ReelColors.Dim,
                                    fontSize = 11.5.sp,
                                    lineHeight = 17.sp
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    pendingSharedImport.value = null
                                    updateScope.launch {
                                        runCatching {
                                            when (shared) {
                                                is PendingSharedImport.Url -> repository.importConfigFromUrl(shared.url, shared.name)
                                                is PendingSharedImport.LocalJson -> repository.importConfigFromJson(shared.rawJson, "share://${shared.name}", shared.name)
                                            }
                                            repository.acceptSpiderWarning()
                                            repository.launchHomeRefreshInBackground(BuildConfig.TMDB_API_KEY, forceRestart = true)
                                        }.onSuccess {
                                            Toast.makeText(this@MainActivity, "已导入影视源「$displayName」并刷新首页", Toast.LENGTH_LONG).show()
                                        }.onFailure { err ->
                                            Toast.makeText(this@MainActivity, "导入失败：${err.message ?: "请检查源格式"}", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            ) {
                                Text("一键导入并启用", color = ReelColors.Lamp, fontWeight = FontWeight.Bold)
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { pendingSharedImport.value = null }) {
                                Text("取消", color = ReelColors.Dim)
                            }
                        }
                    )
                }

                pendingInvite?.let { invite ->
                    AlertDialog(
                        onDismissRequest = { lanSyncEngine.consumeIncomingInvite() },
                        containerColor = ReelColors.Ink2,
                        title = {
                            Text(
                                text = "收到家庭同步组邀请",
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Bold,
                                color = ReelColors.Paper
                            )
                        },
                        text = {
                            Text(
                                text = "「${invite.fromDeviceName}」邀请本机加入家庭同步组（家庭码 ${invite.familyId}）。同意后将在同 Wi-Fi 下自动双向同步继续观看、追剧与影视源。",
                                color = ReelColors.BodyText,
                                fontSize = 13.5.sp,
                                lineHeight = 20.sp
                            )
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    lanSyncEngine.consumeIncomingInvite()
                                    updateScope.launch {
                                        lanSyncEngine.acceptIncomingInvite(invite)
                                            .onSuccess { summary ->
                                                Toast.makeText(
                                                    this@MainActivity,
                                                    if (summary.totalChanges > 0) "已加入家庭组并同步 ${summary.totalChanges} 项数据" else "已加入家庭组 ${invite.familyId}",
                                                    Toast.LENGTH_LONG
                                                ).show()
                                            }
                                            .onFailure { err ->
                                                Toast.makeText(
                                                    this@MainActivity,
                                                    "加入失败：${err.message ?: "网络异常"}",
                                                    Toast.LENGTH_LONG
                                                ).show()
                                            }
                                    }
                                }
                            ) {
                                Text("同意加入", color = ReelColors.Lamp, fontWeight = FontWeight.Bold)
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { lanSyncEngine.consumeIncomingInvite() }) {
                                Text("拒绝", color = ReelColors.Dim)
                            }
                        }
                    )
                }

                pendingUpdate?.let { upd ->
                    val isDownloading = downloadProgress != null
                    AlertDialog(
                        onDismissRequest = {
                            if (!isDownloading) {
                                pendingUpdate = null
                                downloadError = null
                                needsInstallPermission = false
                            }
                        },
                        containerColor = ReelColors.Ink2,
                        title = {
                            Text(
                                text = "发现新版本 v${upd.latestVersion}",
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Bold,
                                color = ReelColors.Paper
                            )
                        },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "当前版本：v${BuildConfig.VERSION_NAME}",
                                    fontSize = 12.5.sp,
                                    color = ReelColors.Dim
                                )
                                if (upd.releaseNotes.isNotBlank()) {
                                    Text(
                                        text = upd.releaseNotes,
                                        fontSize = 13.sp,
                                        color = ReelColors.BodyText,
                                        lineHeight = 19.sp
                                    )
                                }
                                downloadProgress?.let { pct ->
                                    LinearProgressIndicator(
                                        progress = { (pct / 100f).coerceIn(0f, 1f) },
                                        color = ReelColors.Lamp,
                                        trackColor = ReelColors.Ink3,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Text(
                                        text = if (pct >= 100) "下载完成，正在调起系统安装…" else "应用内下载中 $pct%…",
                                        fontSize = 12.sp,
                                        color = ReelColors.Lamp
                                    )
                                }
                                if (needsInstallPermission) {
                                    Text(
                                        text = "安装包已下载完成，请在系统设置中允许「安装未知应用」后返回，再点「立即安装」。",
                                        fontSize = 12.sp,
                                        color = ReelColors.Lamp
                                    )
                                }
                                downloadError?.let { err ->
                                    Text(
                                        text = "下载失败：$err",
                                        fontSize = 12.sp,
                                        color = androidx.compose.ui.graphics.Color(0xFFE2614B)
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(
                                enabled = !isDownloading,
                                onClick = {
                                    downloadError = null
                                    needsInstallPermission = false
                                    downloadProgress = 0
                                    updateScope.launch {
                                        updateChecker.downloadAndInstall(this@MainActivity, upd) { pct ->
                                            downloadProgress = pct
                                        }.onSuccess { launched ->
                                            downloadProgress = null
                                            if (launched) {
                                                pendingUpdate = null
                                            } else {
                                                needsInstallPermission = true
                                            }
                                        }.onFailure { err ->
                                            downloadProgress = null
                                            downloadError = err.message ?: "网络异常"
                                        }
                                    }
                                }
                            ) {
                                Text(
                                    text = downloadProgress?.let { "下载中 $it%" }
                                        ?: if (needsInstallPermission) "立即安装"
                                        else if (downloadError != null) "重试下载"
                                        else "立即更新",
                                    color = ReelColors.Lamp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        },
                        dismissButton = {
                            TextButton(
                                enabled = !isDownloading,
                                onClick = {
                                    pendingUpdate = null
                                    downloadError = null
                                    needsInstallPermission = false
                                }
                            ) {
                                Text("暂不更新", color = ReelColors.Dim)
                            }
                        }
                    )
                }
            }
        }
        SpiderOverlaySilencer.attach(this)
    }
}
