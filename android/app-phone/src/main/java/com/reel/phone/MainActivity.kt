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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
                var pendingInvite by remember { mutableStateOf<com.reel.core.data.sync.FamilyInviteRequest?>(null) }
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
                        val ep = route?.episodes?.getOrNull(req.episodeIndex)
                            ?: route?.episodes?.firstOrNull { it.name == req.episodeName }
                            ?: route?.episodes?.firstOrNull()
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
                                episodeIndex = ep.index,
                                siteKey = route.siteKey,
                                siteName = route.siteName,
                                routeFlag = route.flag,
                                vodId = route.vodId,
                                startPositionMs = req.positionMs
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

                // Receive LAN family group invitation from another device
                LaunchedEffect(Unit) {
                    lanSyncEngine.incomingInvite.collect { invite ->
                        pendingInvite = invite
                    }
                }

                ReelNavHost()

                pendingInvite?.let { invite ->
                    AlertDialog(
                        onDismissRequest = { pendingInvite = null },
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
                                    pendingInvite = null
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
                            TextButton(onClick = { pendingInvite = null }) {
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
