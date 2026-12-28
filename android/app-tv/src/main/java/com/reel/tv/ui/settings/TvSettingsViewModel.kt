package com.reel.tv.ui.settings

import android.content.Context
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.SingletonImageLoader
import com.reel.core.data.MediaRepository
import com.reel.core.data.sync.LanSyncEngine
import com.reel.core.data.sync.LanSyncUiState
import java.io.File
import com.reel.core.database.entity.LiveSourceEntity
import com.reel.core.database.prefs.ReelPreferences
import com.reel.core.model.HomeSectionPref
import com.reel.core.model.SourceConfig
import com.reel.core.player.TvAudioCapabilities
import com.reel.core.player.TvHardwareProfile
import com.reel.tv.BuildConfig
import com.reel.tv.lan.LanPushEvent
import com.reel.tv.ui.home.TvHomeSectionPolicy
import com.reel.tv.update.TvReleaseInfo
import com.reel.tv.update.TvUpdateChecker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import javax.inject.Inject

data class TvSettingsUiState(
    val vodConfigs: List<SourceConfig> = emptyList(),
    val liveSources: List<LiveSourceEntity> = emptyList(),
    val activeLiveSourceId: String? = null,
    val launchDirectlyToLive: Boolean = false,
    val liveChannelUpIsNext: Boolean = true,
    val audioPassthroughEnabled: Boolean = true,
    val voiceEnhanceEnabled: Boolean = false,
    val vodPrefetchEnabled: Boolean = true,
    val hlsAdFilterEnabled: Boolean = true,
    val adPenalizedSiteCount: Int = 0,
    val elderModeEnabled: Boolean = false,
    val nightModeEnabled: Boolean = false,
    val homeSections: List<HomeSectionPref> = TvHomeSectionPolicy.TV_DEFAULT_SECTIONS,
    val deviceAudioSummary: String = "",
    val deviceOsSummary: String = "",
    val cacheSizeText: String = "0.0 MB",
    val localBackupSummary: String = "尚未创建本地备份",
    val statusMessage: String = "",
    val pendingUpdate: TvReleaseInfo? = null,
    val downloadProgress: Int? = null
)

@HiltViewModel
class TvSettingsViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val repo: MediaRepository,
    private val prefs: ReelPreferences,
    private val okHttpClient: OkHttpClient,
    private val lanSyncEngine: LanSyncEngine
) : ViewModel() {

    val syncState: StateFlow<LanSyncUiState> = lanSyncEngine.uiState
    private val familyQrPayloadFlow = MutableStateFlow<String?>(null)
    val familyQrPayload: StateFlow<String?> = familyQrPayloadFlow

    fun openFamilySyncQr() = viewModelScope.launch {
        lanSyncEngine.ensureFamilyGroupCreated()
        familyQrPayloadFlow.value = lanSyncEngine.buildJoinQrPayload()
        lanSyncEngine.broadcastBeaconOnce()
    }

    fun dismissFamilySyncQr() {
        familyQrPayloadFlow.value = null
    }

    fun triggerFamilySyncNow() = viewModelScope.launch {
        statusFlow.value = "正在与家庭设备双向同步..."
        lanSyncEngine.syncWithAllPeers(overwriteSources = false)
            .onSuccess {
                statusFlow.value = lanSyncEngine.uiState.value.lastStatus.ifBlank { "同步完成" }
            }
            .onFailure { err ->
                statusFlow.value = "同步失败：${err.message ?: "请确认在同一 Wi-Fi"}"
            }
    }

    fun triggerFamilyOverwriteSources() = viewModelScope.launch {
        statusFlow.value = "正在以本机影视源覆盖全屋..."
        lanSyncEngine.syncWithAllPeers(overwriteSources = true)
            .onSuccess {
                statusFlow.value = lanSyncEngine.uiState.value.lastStatus.ifBlank { "已完成覆盖同步" }
            }
            .onFailure { err ->
                statusFlow.value = "覆盖同步失败：${err.message ?: "请确认在同一 Wi-Fi"}"
            }
    }

    fun leaveFamilySync() = viewModelScope.launch {
        lanSyncEngine.leaveFamily()
        familyQrPayloadFlow.value = null
        statusFlow.value = "已退出家庭同步组"
    }

    fun joinFamilyGroup(familyId: String, secret: String) = viewModelScope.launch {
        statusFlow.value = "正在加入家庭组并同步..."
        lanSyncEngine.joinFamily(familyId, secret)
            .onSuccess { summary ->
                familyQrPayloadFlow.value = null
                statusFlow.value = if (summary.totalChanges > 0) {
                    "已加入家庭组 ${familyId.trim()}，同步 ${summary.totalChanges} 项数据"
                } else {
                    "已加入家庭组 ${familyId.trim()}"
                }
            }
            .onFailure { err ->
                statusFlow.value = "加入失败：${err.message ?: "请检查家庭码与密钥"}"
            }
    }

    private val statusFlow = MutableStateFlow("")
    private val updateFlow = MutableStateFlow<TvReleaseInfo?>(null)
    private val progressFlow = MutableStateFlow<Int?>(null)
    private val cacheSizeFlow = MutableStateFlow(computeCacheSizeText(appContext))
    private val localBackupSummaryFlow = MutableStateFlow(describeLocalBackup(appContext))
    private val importSuccessCounter = MutableStateFlow(0)
    val importCompletedTick: StateFlow<Int> = importSuccessCounter

    private val audioSummary = TvAudioCapabilities.describeDeviceCapabilities(appContext)
    private val hardwareProfile = TvHardwareProfile.detect(appContext)
    private val osSummary = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · v${BuildConfig.VERSION_NAME} · ${hardwareProfile.deviceSummary}"

    val uiState: StateFlow<TvSettingsUiState> = combine(
        combine(repo.observeSourceConfigs(), repo.observeLiveSources(), repo.observeActiveLiveSourceId()) { a, b, c -> Triple(a, b, c) },
        combine(
            combine(
                prefs.launchDirectlyToLive,
                prefs.liveChannelUpIsNext,
                prefs.audioPassthroughEnabled
            ) { a, b, c -> Triple(a, b, c) },
            combine(
                prefs.voiceEnhanceEnabled,
                prefs.vodPrefetchEnabled,
                prefs.hlsAdFilterEnabled,
                prefs.tvElderModeEnabled,
                prefs.nightModeEnabled
            ) { d, e, ad, f, g -> listOf(d, e, ad, f, g) }
        ) { (a, b, c), rest ->
            listOf(a, b, c, rest[0], rest[1], rest[2], rest[3], rest[4])
        },
        prefs.tvHomeSectionPrefs,
        combine(statusFlow, updateFlow, progressFlow, cacheSizeFlow, localBackupSummaryFlow) { s, u, p, c, b ->
            listOf(s, u, p, c, b)
        },
        prefs.adSitePenalties
    ) { (vods, lives, activeLive), flags, sections, meta, adPenalties ->
        TvSettingsUiState(
            vodConfigs = vods,
            liveSources = lives,
            activeLiveSourceId = activeLive,
            launchDirectlyToLive = flags[0],
            liveChannelUpIsNext = flags[1],
            audioPassthroughEnabled = flags[2],
            voiceEnhanceEnabled = flags[3],
            vodPrefetchEnabled = flags[4],
            hlsAdFilterEnabled = flags[5],
            adPenalizedSiteCount = adPenalties.size,
            elderModeEnabled = flags[6],
            nightModeEnabled = flags[7],
            homeSections = TvHomeSectionPolicy.resolveSections(sections),
            deviceAudioSummary = audioSummary,
            deviceOsSummary = osSummary,
            cacheSizeText = meta[3] as String,
            localBackupSummary = meta[4] as String,
            statusMessage = meta[0] as String,
            pendingUpdate = meta[1] as TvReleaseInfo?,
            downloadProgress = meta[2] as Int?
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TvSettingsUiState())

    fun toggleLaunchDirectlyToLive() = viewModelScope.launch {
        prefs.setLaunchDirectlyToLive(!uiState.value.launchDirectlyToLive)
    }

    fun toggleLiveChannelUpIsNext() = viewModelScope.launch {
        prefs.setLiveChannelUpIsNext(!uiState.value.liveChannelUpIsNext)
    }

    fun toggleAudioPassthrough() = viewModelScope.launch {
        prefs.setAudioPassthroughEnabled(!uiState.value.audioPassthroughEnabled)
    }

    fun toggleVoiceEnhance() = viewModelScope.launch {
        prefs.setVoiceEnhanceEnabled(!uiState.value.voiceEnhanceEnabled)
    }

    fun toggleElderMode() = viewModelScope.launch {
        val next = !uiState.value.elderModeEnabled
        prefs.setTvElderModeEnabled(next)
        statusFlow.value = if (next) "已开启长辈极简模式：放大字体并防误删源" else "已关闭长辈极简模式"
    }

    fun toggleNightMode() = viewModelScope.launch {
        val next = !uiState.value.nightModeEnabled
        prefs.setNightModeEnabled(next)
        statusFlow.value = if (next) "已开启深夜防炸耳动态压限" else "已关闭深夜防炸耳"
    }

    fun toggleVodPrefetch() = viewModelScope.launch {
        val next = !uiState.value.vodPrefetchEnabled
        prefs.setVodPrefetchEnabled(next)
        statusFlow.value = if (next) "已开启多线程分片预取（晚高峰防卡顿，遇限流自动降级）" else "已关闭多线程分片预取"
    }

    fun toggleHlsAdFilter() = viewModelScope.launch {
        val next = !uiState.value.hlsAdFilterEnabled
        prefs.setHlsAdFilterEnabled(next)
        statusFlow.value = if (next) "已开启智能过滤片源插播广告" else "已关闭智能过滤片源插播广告"
    }

    fun clearAdSitePenalties() = viewModelScope.launch {
        repo.clearAdSitePenalties()
        statusFlow.value = "已重置广告源降权名单"
    }

    fun toggleHomeSection(id: String) = viewModelScope.launch {
        val updated = uiState.value.homeSections.map {
            if (it.id == id) it.copy(enabled = !it.enabled) else it
        }
        prefs.saveTvHomeSectionPrefs(updated)
    }

    fun activateVodConfig(configId: String) = viewModelScope.launch {
        repo.setActiveConfig(configId)
        repo.launchHomeRefreshInBackground(BuildConfig.TMDB_API_KEY, forceRestart = true)
        statusFlow.value = "已切换影视源并刷新首页"
    }

    fun deleteVodConfig(configId: String) = viewModelScope.launch {
        repo.deleteConfig(configId)
        statusFlow.value = "已删除影视源"
    }

    fun selectLiveSource(id: String?) = viewModelScope.launch {
        repo.selectLiveSource(id)
        statusFlow.value = if (id == null) "已切换为「当前影视源附带直播」" else "已切换当前直播源"
    }

    fun deleteLiveSource(id: String) = viewModelScope.launch {
        repo.deleteLiveSource(id)
        statusFlow.value = "已删除独立直播源"
    }

    fun handleLanEvent(event: LanPushEvent) = viewModelScope.launch {
        runCatching {
            when (event) {
                is LanPushEvent.VodSourceUrl -> {
                    statusFlow.value = "正在导入影视源..."
                    repo.importConfigFromUrl(event.url)
                    repo.launchHomeRefreshInBackground(BuildConfig.TMDB_API_KEY, forceRestart = true)
                    statusFlow.value = "影视源导入成功"
                    importSuccessCounter.value += 1
                }
                is LanPushEvent.VodSourceJson -> {
                    repo.importConfigFromJson(event.json, "lan://push", event.name)
                    repo.launchHomeRefreshInBackground(BuildConfig.TMDB_API_KEY, forceRestart = true)
                    statusFlow.value = "本地 JSON 影视源导入成功"
                    importSuccessCounter.value += 1
                }
                is LanPushEvent.LiveSourceUrl -> {
                    statusFlow.value = "正在校验并获取直播源..."
                    val (_, count) = repo.importLiveSourceUrl(event.name, event.url, event.epgUrl)
                    statusFlow.value = "直播源「${event.name}」导入成功（共 $count 个频道）"
                    importSuccessCounter.value += 1
                }
                is LanPushEvent.LiveSourceContent -> {
                    statusFlow.value = "正在解析本地直播列表..."
                    val (_, count) = repo.importLiveSourceContent(event.name, event.content, event.epgUrl)
                    statusFlow.value = "本地直播源「${event.name}」导入成功（共 $count 个频道）"
                    importSuccessCounter.value += 1
                }
                is LanPushEvent.SearchQuery -> {
                    statusFlow.value = "请在搜索页使用扫码搜片"
                }
            }
        }.onFailure { err ->
            statusFlow.value = "推送失败：${err.message ?: "未知错误"}"
        }
    }

    fun exportLocalBackup() = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        statusFlow.value = "正在导出本地备份..."
        runCatching {
            val json = lanSyncEngine.exportBackupJson()
            val file = resolveBackupFile(appContext)
            file.parentFile?.mkdirs()
            file.writeText(json, Charsets.UTF_8)
            localBackupSummaryFlow.value = describeLocalBackup(appContext)
            statusFlow.value = "已导出备份至 ${file.name}（包含观看历史、追剧、影视源与板块）"
        }.onFailure { err ->
            statusFlow.value = "导出备份失败：${err.message ?: "存储不可写"}"
        }
    }

    fun restoreLocalBackup() = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        val file = resolveBackupFile(appContext)
        if (!file.exists() || file.length() <= 0L) {
            statusFlow.value = "未找到本地备份文件，请先点击「立即导出备份」"
            return@launch
        }
        statusFlow.value = "正在从本地备份恢复..."
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        if (raw.isNullOrBlank()) {
            statusFlow.value = "恢复失败：备份文件为空或无法读取"
            return@launch
        }
        lanSyncEngine.importBackupJson(raw)
            .onSuccess { summary ->
                if (summary.sourcesAddedOrUpdated > 0) {
                    repo.launchHomeRefreshInBackground(BuildConfig.TMDB_API_KEY, forceRestart = true)
                }
                statusFlow.value = if (summary.totalChanges > 0) {
                    "已从本地备份恢复 ${summary.totalChanges} 项数据"
                } else {
                    "本地数据已是最新，无需重复恢复"
                }
            }
            .onFailure { err ->
                statusFlow.value = "恢复失败：${err.message ?: "备份格式无效"}"
            }
    }

    private fun resolveBackupFile(context: Context): File {
        val candidates = listOfNotNull(
            context.getExternalFilesDir("backups"),
            File(context.filesDir, "backups")
        )
        for (dir in candidates) {
            val ok = runCatching {
                if (!dir.exists()) dir.mkdirs()
                dir.exists() && dir.isDirectory && dir.canWrite()
            }.getOrDefault(false)
            if (ok) return File(dir, "lamplit-tv-backup.json")
        }
        return File(File(context.filesDir, "backups"), "lamplit-tv-backup.json")
    }

    private fun describeLocalBackup(context: Context): String {
        val f = resolveBackupFile(context)
        if (!f.exists() || f.length() <= 0L) return "尚未创建本地备份"
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA)
        val kb = (f.length() / 1024L).coerceAtLeast(1L)
        return "最近备份：${fmt.format(java.util.Date(f.lastModified()))}（${kb} KB）\n路径：${f.absolutePath}"
    }

    fun clearStatus() {
        statusFlow.value = ""
    }

    fun clearCache() = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        val beforeBytes = computeCacheBytes(appContext)
        runCatching {
            val loader = SingletonImageLoader.get(appContext)
            loader.memoryCache?.clear()
            loader.diskCache?.clear()
        }
        runCatching { File(appContext.cacheDir, "tv_image_cache").deleteRecursively() }
        runCatching { File(appContext.cacheDir, "updates").deleteRecursively() }
        runCatching { repo.clearTransientCaches() }
        cacheSizeFlow.value = computeCacheSizeText(appContext)
        val freedMb = beforeBytes / (1024.0 * 1024.0)
        statusFlow.value = "缓存已清理（释放 %.1f MB），源与观影记录不受影响".format(freedMb)
    }

    private fun computeCacheBytes(context: Context): Long {
        fun dirSize(f: File): Long {
            if (!f.exists()) return 0L
            if (f.isFile) return f.length()
            return f.listFiles()?.sumOf { dirSize(it) } ?: 0L
        }
        return dirSize(File(context.cacheDir, "tv_image_cache")) +
            dirSize(File(context.cacheDir, "updates"))
    }

    private fun computeCacheSizeText(context: Context): String {
        val mb = computeCacheBytes(context) / (1024.0 * 1024.0)
        return "%.1f MB".format(mb)
    }

    fun checkUpdate() = viewModelScope.launch {
        statusFlow.value = "正在检查新版本..."
        TvUpdateChecker.checkUpdate(okHttpClient, BuildConfig.VERSION_NAME, prefs)
            .onSuccess { rel ->
                updateFlow.value = rel
                statusFlow.value = if (rel != null) "发现新版本 v${rel.versionName}" else "当前已是最新版本 v${BuildConfig.VERSION_NAME}"
            }
            .onFailure { err ->
                statusFlow.value = "检查更新失败：${err.message ?: "网络异常"}"
            }
    }

    fun installPendingUpdate(launcherContext: Context = appContext) {
        val rel = updateFlow.value ?: return
        if (progressFlow.value != null) return
        viewModelScope.launch {
            progressFlow.value = 0
            statusFlow.value = "正在多源测速并下载 v${rel.versionName}..."
            TvUpdateChecker.downloadAndInstall(launcherContext, okHttpClient, rel, prefs) { pct ->
                progressFlow.value = pct
                statusFlow.value = if (pct >= 100) {
                    "下载完成，正在拉起系统安装器..."
                } else {
                    "正在下载 v${rel.versionName}（$pct%）..."
                }
            }.onSuccess { launched ->
                progressFlow.value = null
                statusFlow.value = if (launched) {
                    "已调起系统安装器（v${rel.versionName}）"
                } else {
                    "安装包已下载，请在系统设置中允许安装未知应用后返回再点立即安装"
                }
            }.onFailure { err ->
                progressFlow.value = null
                statusFlow.value = "下载或安装失败：${err.message ?: "请检查网络或安装权限"}"
            }
        }
    }
}
