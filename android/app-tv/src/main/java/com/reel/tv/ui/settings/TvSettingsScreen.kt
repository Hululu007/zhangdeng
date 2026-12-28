package com.reel.tv.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.DashboardCustomize
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Speaker
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.reel.core.designsystem.theme.ReelColors
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.reel.core.data.sync.SyncPhase
import com.reel.core.player.TvDeviceTier
import com.reel.core.player.TvHardwareProfile
import com.reel.tv.ui.components.LanQrDialog
import com.reel.tv.ui.components.TvActionButton
import com.reel.tv.ui.components.TvFamilySyncVisualCard
import com.reel.tv.ui.components.TvFocusCard
import com.reel.tv.ui.components.TvFocusFillColor
import com.reel.tv.ui.components.TvFontFamily
import com.reel.tv.ui.components.TvIconActionButton
import com.reel.tv.ui.components.TvOverscanPadding
import com.reel.tv.ui.components.TvSectionTitle
import kotlinx.coroutines.delay

private enum class SettingsCategory(val title: String, val icon: ImageVector) {
    SOURCES("影视源与直播源", Icons.Outlined.CloudSync),
    LIVE("直播与启动", Icons.Outlined.LiveTv),
    AUDIO("声音与回音壁", Icons.Outlined.Speaker),
    HOME("首页板块定制", Icons.Outlined.DashboardCustomize),
    BACKUP("本地备份与恢复", Icons.Outlined.SaveAlt),
    FAMILY_SYNC("家庭同步组", Icons.Outlined.Devices),
    MAINTENANCE("缓存与更新", Icons.Outlined.Storage)
}

/**
 * Apple TV / Plex / Infuse inspired 2-pane Settings:
 * Left category menu + Right clean vertical list of spacious setting & source rows.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvSettingsScreen(
    enterContentTick: Int = 0,
    viewModel: TvSettingsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsState()
    val syncState by viewModel.syncState.collectAsState()
    val familyQrPayload by viewModel.familyQrPayload.collectAsState()
    val importTick by viewModel.importCompletedTick.collectAsState()
    val activityContext = LocalContext.current
    var selectedCategory by remember { mutableStateOf(SettingsCategory.SOURCES) }
    var showLanDialog by remember { mutableStateOf(false) }
    var confirmOverwriteSources by remember { mutableStateOf(false) }
    val useLiteTvAnim = remember(activityContext) {
        android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O ||
            TvHardwareProfile.detect(activityContext).tier == TvDeviceTier.LOW_RAM_STB
    }
    val categoryRequesters = remember { SettingsCategory.entries.associateWith { FocusRequester() } }
    val rightPaneFirstRequester = remember { FocusRequester() }
    val defaultLiveFocusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(enterContentTick) {
        if (enterContentTick > 0) {
            val target = categoryRequesters[selectedCategory] ?: categoryRequesters.getValue(SettingsCategory.SOURCES)
            repeat(8) {
                delay(45L)
                if (runCatching { target.requestFocus() }.isSuccess) return@LaunchedEffect
            }
        }
    }

    // Keep QR dialog open after import so phone console stays uninterrupted (and persistent server stays alive even after close!)

    LaunchedEffect(state.statusMessage) {
        if (state.statusMessage.isNotBlank() && !state.statusMessage.contains("正在")) {
            delay(3_500L)
            viewModel.clearStatus()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Ink)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = 28.dp,
                    end = TvOverscanPadding.Horizontal,
                    top = TvOverscanPadding.Vertical
                ),
            horizontalArrangement = Arrangement.spacedBy(28.dp)
        ) {
            // Left Category Column
            Column(
                modifier = Modifier
                    .width(268.dp)
                    .fillMaxHeight()
                    .onPreviewKeyEvent { keyEvent ->
                        if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (keyEvent.key) {
                            Key.DirectionRight -> {
                                runCatching { rightPaneFirstRequester.requestFocus() }
                                true
                            }
                            Key.DirectionUp -> selectedCategory == SettingsCategory.entries.first()
                            Key.DirectionDown -> selectedCategory == SettingsCategory.entries.last()
                            else -> false
                        }
                    },
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TvSectionTitle(title = "设置")
                Spacer(Modifier.height(6.dp))

                SettingsCategory.entries.forEach { cat ->
                    val isSelected = cat == selectedCategory
                    TvFocusCard(
                        onClick = {
                            selectedCategory = cat
                            runCatching { rightPaneFirstRequester.requestFocus() }
                        },
                        onFocused = { selectedCategory = cat },
                        focusedScale = 1.03f,
                        containerColor = if (isSelected) Color(0xFF2B2319) else ReelColors.Ink2,
                        modifier = Modifier
                            .focusRequester(categoryRequesters.getValue(cat))
                            .fillMaxWidth()
                    ) { isFocused ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Icon(
                                imageVector = cat.icon,
                                contentDescription = cat.title,
                                tint = when {
                                    isFocused -> TvFocusFillColor
                                    isSelected -> ReelColors.Lamp
                                    else -> ReelColors.Dim
                                },
                                modifier = Modifier.size(24.dp)
                            )
                            Text(
                                text = cat.title,
                                color = when {
                                    isFocused -> TvFocusFillColor
                                    isSelected -> ReelColors.Paper
                                    else -> ReelColors.BodyText
                                },
                                fontFamily = TvFontFamily,
                                fontSize = 24.sp,
                                fontWeight = if (isSelected || isFocused) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }

            // Right Detail Pane: pressing Left exits back to the exact previously selected secondary menu
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .focusProperties {
                        exit = { direction ->
                            when (direction) {
                                FocusDirection.Left -> categoryRequesters[selectedCategory] ?: FocusRequester.Default
                                FocusDirection.Down, FocusDirection.Up, FocusDirection.Right -> FocusRequester.Cancel
                                else -> FocusRequester.Default
                            }
                        }
                    }
                    .focusGroup(),
                contentPadding = PaddingValues(top = 4.dp, bottom = TvOverscanPadding.BottomSafe),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (selectedCategory) {
                    SettingsCategory.SOURCES -> {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "影视源与直播源",
                                    color = ReelColors.Paper,
                                    fontFamily = TvFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 22.sp
                                )
                                TvActionButton(
                                    text = "手机扫码添加源",
                                    primary = true,
                                    modifier = Modifier.focusRequester(rightPaneFirstRequester),
                                    onClick = { showLanDialog = true }
                                )
                            }
                        }

                        item {
                            SubHeader("已导入影视源（共 ${state.vodConfigs.size} 条）")
                        }
                        if (state.vodConfigs.isEmpty()) {
                            item {
                                EmptyHint("暂未导入影视源，点击右上角「手机扫码添加源」即可推送")
                            }
                        } else {
                            items(state.vodConfigs, key = { "vod_${it.id}" }) { cfg ->
                                SourceRowCard(
                                    title = cfg.name,
                                    subtitle = "${cfg.sites.size} 个站点 · ${cfg.url.take(48)}",
                                    isActive = cfg.isActive,
                                    onActivate = { viewModel.activateVodConfig(cfg.id) },
                                    onDelete = if (state.elderModeEnabled) null else {
                                        {
                                            // Keep focus inside Settings page after row removal (never jump to left rail)
                                            runCatching { rightPaneFirstRequester.requestFocus() }
                                            viewModel.deleteVodConfig(cfg.id)
                                            scope.launch {
                                                delay(60L)
                                                runCatching { rightPaneFirstRequester.requestFocus() }
                                            }
                                        }
                                    }
                                )
                            }
                        }

                        item {
                            Spacer(Modifier.height(6.dp))
                            SubHeader("直播源配置（单选生效）")
                        }
                        item(key = "live_default") {
                            SourceRowCard(
                                title = "当前影视源附带直播",
                                subtitle = "自动读取当前激活影视源内附带的直播频道列表",
                                isActive = state.activeLiveSourceId == null,
                                activateModifier = Modifier.focusRequester(defaultLiveFocusRequester),
                                onActivate = { viewModel.selectLiveSource(null) },
                                onDelete = null
                            )
                        }
                        items(state.liveSources, key = { "live_${it.id}" }) { live ->
                            SourceRowCard(
                                title = live.name,
                                subtitle = if (live.isLocalFile) "本地上传列表" else live.urlOrFilePath.take(52),
                                isActive = state.activeLiveSourceId == live.id,
                                onActivate = { viewModel.selectLiveSource(live.id) },
                                onDelete = if (state.elderModeEnabled) null else {
                                    {
                                        runCatching { defaultLiveFocusRequester.requestFocus() }
                                        viewModel.deleteLiveSource(live.id)
                                        scope.launch {
                                            delay(60L)
                                            runCatching { defaultLiveFocusRequester.requestFocus() }
                                        }
                                    }
                                }
                            )
                        }
                    }

                    SettingsCategory.LIVE -> {
                        item { SubHeader("启动与长辈看电视习惯") }
                        item {
                            ToggleSettingRow(
                                title = "启动直达电视直播",
                                description = "开启后每次打开掌灯直接全屏播放上次看的央视/卫视频道，适合长辈专用电视",
                                enabled = state.launchDirectlyToLive,
                                modifier = Modifier.focusRequester(rightPaneFirstRequester),
                                onToggle = viewModel::toggleLaunchDirectlyToLive
                            )
                        }
                        item {
                            ToggleSettingRow(
                                title = "遥控器上键切下一台",
                                description = if (state.liveChannelUpIsNext) "当前：上键下一台，下键上一台" else "当前：上键上一台，下键下一台",
                                enabled = state.liveChannelUpIsNext,
                                onToggle = viewModel::toggleLiveChannelUpIsNext
                            )
                        }
                        item {
                            ToggleSettingRow(
                                title = "长辈极简模式",
                                description = "放大文字字号、锁定防误删影视源，优先展示直播与常看剧集",
                                enabled = state.elderModeEnabled,
                                onToggle = viewModel::toggleElderMode
                            )
                        }
                    }

                    SettingsCategory.AUDIO -> {
                        item { SubHeader("客厅音响 / 回音壁输出") }
                        item {
                            EmptyHint("已检测设备音频能力：${state.deviceAudioSummary}")
                        }
                        item {
                            ToggleSettingRow(
                                title = "HDMI 音频源码直通（杜比 / DTS）",
                                description = "连接回音壁或功放时，将片源中的 Dolby Digital / DD+ / Atmos / DTS 原始音轨透传解码",
                                enabled = state.audioPassthroughEnabled,
                                modifier = Modifier.focusRequester(rightPaneFirstRequester),
                                onToggle = viewModel::toggleAudioPassthrough
                            )
                        }
                        item {
                            ToggleSettingRow(
                                title = "夜间人声增强",
                                description = "提升人物对白清晰度、缓和爆炸等过大音量反差，适合客厅夜间观影",
                                enabled = state.voiceEnhanceEnabled,
                                onToggle = viewModel::toggleVoiceEnhance
                            )
                        }
                        item {
                            ToggleSettingRow(
                                title = "深夜防炸耳（动态压限）",
                                description = "自动压低突发的爆炸与配乐峰值，保持对白音量平稳",
                                enabled = state.nightModeEnabled,
                                onToggle = viewModel::toggleNightMode
                            )
                        }
                    }

                    SettingsCategory.HOME -> {
                        item { SubHeader("首页板块开关（独立于手机端，含短剧开关）") }
                        items(state.homeSections, key = { "sec_${it.id}" }) { sec ->
                            val isFirst = sec.id == state.homeSections.firstOrNull()?.id
                            ToggleSettingRow(
                                title = sec.title,
                                description = if (sec.id == "short_drama") "默认关闭，开启后将在电视首页展示短剧精选行" else "控制该板块是否在首页显示",
                                enabled = sec.enabled,
                                modifier = if (isFirst) Modifier.focusRequester(rightPaneFirstRequester) else Modifier,
                                onToggle = { viewModel.toggleHomeSection(sec.id) }
                            )
                        }
                    }

                    SettingsCategory.BACKUP -> {
                        item { SubHeader("本地完整备份与防丢恢复") }
                        item {
                            EmptyHint(
                                "将「继续观看、追剧、影视源配置与首页板块」打包保存为本机 JSON 文件。\n${state.localBackupSummary}"
                            )
                        }
                        item {
                            ActionSettingRow(
                                title = "导出本地备份",
                                description = "生成或覆盖本机备份文件（lamplit-tv-backup.json）",
                                buttonText = "立即导出备份",
                                primary = true,
                                buttonModifier = Modifier.focusRequester(rightPaneFirstRequester),
                                onClick = viewModel::exportLocalBackup
                            )
                        }
                        item {
                            ActionSettingRow(
                                title = "从本地备份恢复",
                                description = "合并恢复最近一次导出的本机备份数据，不丢失当前新增记录",
                                buttonText = "立即恢复",
                                onClick = viewModel::restoreLocalBackup
                            )
                        }
                    }

                    SettingsCategory.FAMILY_SYNC -> {
                        item { SubHeader("多端家庭无感同步（手机 / 平板 / TV）") }
                        if (syncState.familyId.isNotBlank()) {
                            item {
                                TvFamilySyncVisualCard(
                                    syncState = syncState,
                                    useLiteTvAnim = useLiteTvAnim
                                )
                            }
                        }
                        item {
                            val syncDesc = if (syncState.familyId.isNotBlank()) {
                                "家庭码：${syncState.familyId} · 在线同组设备：${syncState.trustedPeers.size} 台（${syncState.lastStatus.ifBlank { "同 Wi-Fi 自动双向同步继续观看、追剧与影视源" }}）"
                            } else {
                                "同 Wi-Fi 下与手机/Pad 自动同步观看进度、追剧、影视源与首页板块，并支持手机一键接力到电视播放"
                            }
                            ActionSettingRow(
                                title = if (syncState.familyId.isNotBlank()) "家庭同步二维码（手机扫码入组）" else "创建新家庭同步组",
                                description = syncDesc,
                                buttonText = if (syncState.familyId.isNotBlank()) "显示二维码" else "生成家庭码",
                                primary = syncState.familyId.isBlank(),
                                buttonModifier = Modifier.focusRequester(rightPaneFirstRequester),
                                onClick = viewModel::openFamilySyncQr
                            )
                        }
                        item {
                            EmptyHint(
                                "如需将本台电视加入手机或 Pad 已有的家庭组：请在手机/Pad 打开「设置 → 家庭同步组」，在附近设备中点击本机（${syncState.deviceName.ifBlank { "当前电视" }}）右侧的「邀请入组」，电视弹出确认窗后按遥控器确定即可，无需输入密码。"
                            )
                        }
                        if (syncState.familyId.isNotBlank()) {
                            item {
                                val syncBtnLabel = when (syncState.syncPhase) {
                                    SyncPhase.SYNCING -> if (syncState.syncOverwriteMode) "覆盖中..." else "同步中..."
                                    SyncPhase.RECEIVING -> "接收中..."
                                    SyncPhase.SUCCESS -> "✓ 已同步"
                                    else -> "立即同步"
                                }
                                ActionSettingRow(
                                    title = "立即与家庭设备同步",
                                    description = "双向合并继续观看、追剧、影视源与首页板块（自动保留电视端短剧开关）",
                                    buttonText = syncBtnLabel,
                                    onClick = viewModel::triggerFamilySyncNow
                                )
                            }
                            item {
                                ActionSettingRow(
                                    title = "以本机源覆盖全屋",
                                    description = "用本机电视当前影视源替换同组在线手机与 Pad 的影视源（保留观看进度与追剧）",
                                    buttonText = "覆盖全屋",
                                    onClick = { confirmOverwriteSources = true }
                                )
                            }
                            item {
                                ActionSettingRow(
                                    title = "退出家庭同步组",
                                    description = "退出后保留本机全部数据，不再与其他设备同步",
                                    buttonText = "退出家庭组",
                                    onClick = viewModel::leaveFamilySync
                                )
                            }
                        }
                    }

                    SettingsCategory.MAINTENANCE -> {
                        item { SubHeader("播放缓冲与晚高峰防卡顿") }
                        item {
                            ToggleSettingRow(
                                title = "多线程分片预取",
                                description = "晚高峰并发预拉后续视频分片以突破单连接限速，遇站点限流自动降级为单线程",
                                enabled = state.vodPrefetchEnabled,
                                modifier = Modifier.focusRequester(rightPaneFirstRequester),
                                onToggle = viewModel::toggleVodPrefetch
                            )
                        }
                        item {
                            ToggleSettingRow(
                                title = "智能过滤片源插播广告",
                                description = "本地自动识别并切除第三方 m3u8 中途插入的 5–45 秒赌博/贴片广告（异常片源自动放行）",
                                enabled = state.hlsAdFilterEnabled,
                                onToggle = viewModel::toggleHlsAdFilter
                            )
                        }
                        if (state.adPenalizedSiteCount > 0) {
                            item {
                                ActionSettingRow(
                                    title = "广告源自动降权名单",
                                    description = "已自动/手动降权 ${state.adPenalizedSiteCount} 个含广告站点，选线时将自动优先避开",
                                    buttonText = "重置名单",
                                    onClick = viewModel::clearAdSitePenalties
                                )
                            }
                        }
                        item { SubHeader("存储清理与版本更新") }
                        if (!state.elderModeEnabled) {
                            item {
                                ActionSettingRow(
                                    title = "清理缓存",
                                    description = "当前图片与临时缓存：${state.cacheSizeText}（清理不会删除影视源、追剧和观看历史）",
                                    buttonText = "立即清理",
                                    onClick = viewModel::clearCache
                                )
                            }
                        }
                        item {
                            ActionSettingRow(
                                title = "检查新版本",
                                description = "当前系统与版本：${state.deviceOsSummary}",
                                buttonText = "检查更新",
                                onClick = viewModel::checkUpdate
                            )
                        }
                        state.pendingUpdate?.let { rel ->
                            item {
                                val pct = state.downloadProgress
                                val label = pct?.let { "下载中 $it%" } ?: "立即安装 v${rel.versionName}"
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    ActionSettingRow(
                                        title = "发现新版本 v${rel.versionName}",
                                        description = rel.releaseNotes.ifBlank { "点击右侧按钮应用内下载并调起安装" },
                                        buttonText = label,
                                        primary = true,
                                        onClick = { viewModel.installPendingUpdate(activityContext) }
                                    )
                                    if (pct != null) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(8.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(ReelColors.Ink3)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth((pct / 100f).coerceIn(0.03f, 1f))
                                                    .height(8.dp)
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(ReelColors.Lamp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (state.statusMessage.isNotBlank()) {
            val isError = state.statusMessage.contains("失败") || state.statusMessage.contains("错误")
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = TvOverscanPadding.Vertical, start = 48.dp, end = 48.dp)
                    .widthIn(max = 760.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xF5251E16))
                    .border(1.5.dp, if (isError) ReelColors.LiveRed else ReelColors.Lamp, RoundedCornerShape(10.dp))
                    .padding(horizontal = 24.dp, vertical = 12.dp)
            ) {
                Text(
                    text = state.statusMessage,
                    color = if (isError) ReelColors.LiveRed else ReelColors.Lamp,
                    fontFamily = TvFontFamily,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    if (showLanDialog) {
        LanQrDialog(
            statusMessage = state.statusMessage,
            onDismiss = { showLanDialog = false }
        )
    }

    if (confirmOverwriteSources) {
        val confirmFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            delay(80L)
            runCatching { confirmFocus.requestFocus() }
        }
        Dialog(onDismissRequest = { confirmOverwriteSources = false }) {
            Column(
                modifier = Modifier
                    .width(520.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(ReelColors.Ink2)
                    .border(2.dp, ReelColors.Lamp.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
                    .padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = "以本机源覆盖全屋？",
                    color = ReelColors.Paper,
                    fontFamily = TvFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 26.sp
                )
                Text(
                    text = "将使用本机电视当前的全部影视源覆盖同组内所有在线手机与 Pad（继续观看与追剧仍保留不丢失）。",
                    color = ReelColors.BodyText,
                    fontFamily = TvFontFamily,
                    fontSize = 18.sp,
                    lineHeight = 26.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.End)
                ) {
                    TvActionButton(
                        text = "取消",
                        onClick = { confirmOverwriteSources = false }
                    )
                    TvActionButton(
                        text = "确认覆盖",
                        primary = true,
                        modifier = Modifier.focusRequester(confirmFocus),
                        onClick = {
                            confirmOverwriteSources = false
                            viewModel.triggerFamilyOverwriteSources()
                        }
                    )
                }
            }
        }
    }

    familyQrPayload?.let { payload ->
        val qrBmp = remember(payload) {
            runCatching {
                val hints = mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.MARGIN to 1)
                val m = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 420, 420, hints)
                Bitmap.createBitmap(420, 420, Bitmap.Config.RGB_565).apply {
                    for (x in 0 until 420) {
                        for (y in 0 until 420) {
                            setPixel(x, y, if (m[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                        }
                    }
                }
            }.getOrNull()
        }
        Dialog(onDismissRequest = viewModel::dismissFamilySyncQr) {
            Column(
                modifier = Modifier
                    .width(520.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(ReelColors.Ink2)
                    .border(2.dp, ReelColors.Lamp.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                    .padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "扫码加入掌灯家庭同步组",
                    color = ReelColors.Paper,
                    fontFamily = TvFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 26.sp
                )
                Text(
                    text = "打开手机或 Pad 端掌灯 → 我的 → 设置 → 家庭同步组 → 扫码加入",
                    color = ReelColors.BodyText,
                    fontFamily = TvFontFamily,
                    fontSize = 16.sp
                )
                if (qrBmp != null) {
                    Box(
                        modifier = Modifier
                            .size(220.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .padding(10.dp)
                    ) {
                        Image(
                            bitmap = qrBmp.asImageBitmap(),
                            contentDescription = "家庭同步二维码",
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Text(
                    text = "家庭码：${syncState.familyId}   密钥：${syncState.familySecret}",
                    color = ReelColors.Lamp,
                    fontFamily = TvFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
                TvActionButton(
                    text = "关闭",
                    primary = true,
                    onClick = viewModel::dismissFamilySyncQr
                )
            }
        }
    }
}

@Composable
private fun SubHeader(text: String) {
    Text(
        text = text,
        color = ReelColors.Lamp,
        fontFamily = TvFontFamily,
        fontSize = 16.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 4.dp)
    )
}

@Composable
private fun EmptyHint(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(ReelColors.Ink2)
            .border(1.dp, ReelColors.Line, RoundedCornerShape(10.dp))
            .padding(20.dp)
    ) {
        Text(text = text, color = ReelColors.BodyText, fontFamily = TvFontFamily, fontSize = 16.sp)
    }
}

@Composable
private fun SourceRowCard(
    title: String,
    subtitle: String,
    isActive: Boolean,
    activateModifier: Modifier = Modifier,
    onActivate: () -> Unit,
    onDelete: (() -> Unit)?
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (isActive) Color(0xFF282117) else ReelColors.Ink2)
            .border(
                width = 1.dp,
                color = if (isActive) ReelColors.Lamp.copy(alpha = 0.55f) else ReelColors.Line,
                shape = RoundedCornerShape(10.dp)
            )
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = title,
                    color = ReelColors.Paper,
                    fontFamily = TvFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 19.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(ReelColors.Lamp)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("使用中", color = Color(0xFF161008), fontFamily = TvFontFamily, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Text(
                text = subtitle,
                color = ReelColors.Dim,
                fontFamily = TvFontFamily,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        TvActionButton(
            text = if (isActive) "已启用" else "启用",
            primary = isActive,
            modifier = activateModifier,
            onClick = onActivate
        )
        if (onDelete != null) {
            TvIconActionButton(
                icon = Icons.Outlined.DeleteOutline,
                contentDescription = "删除",
                dangerOnFocus = true,
                onClick = onDelete
            )
        }
    }
}

@Composable
private fun ToggleSettingRow(
    title: String,
    description: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit
) {
    TvFocusCard(
        onClick = onToggle,
        focusedScale = 1.02f,
        containerColor = if (enabled) Color(0xFF261F16) else ReelColors.Ink2,
        modifier = modifier.fillMaxWidth()
    ) { isFocused ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = title,
                    color = if (isFocused) TvFocusFillColor else ReelColors.Paper,
                    fontFamily = TvFontFamily,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = description,
                    color = ReelColors.Dim,
                    fontFamily = TvFontFamily,
                    fontSize = 19.sp,
                    lineHeight = 26.sp
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (enabled) ReelColors.Lamp else ReelColors.Ink3)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    text = if (enabled) "已开启" else "已关闭",
                    color = if (enabled) Color(0xFF161008) else ReelColors.Dim,
                    fontFamily = TvFontFamily,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun ActionSettingRow(
    title: String,
    description: String,
    buttonText: String,
    primary: Boolean = false,
    buttonModifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(ReelColors.Ink2)
            .border(1.dp, ReelColors.Line, RoundedCornerShape(10.dp))
            .padding(horizontal = 22.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                text = title,
                color = ReelColors.Paper,
                fontFamily = TvFontFamily,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = description,
                color = ReelColors.Dim,
                fontFamily = TvFontFamily,
                fontSize = 15.sp,
                lineHeight = 22.sp
            )
        }
        TvActionButton(text = buttonText, primary = primary, modifier = buttonModifier, onClick = onClick)
    }
}
