package com.reel.core.data.sync

import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.reel.core.database.dao.HistoryDao
import com.reel.core.database.dao.SourceConfigDao
import com.reel.core.database.dao.WatchlistDao
import com.reel.core.database.prefs.ReelPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class LanSyncUiState(
    val enabled: Boolean = true,
    val deviceId: String = "",
    val deviceName: String = "",
    val deviceType: SyncDeviceType = SyncDeviceType.PHONE,
    val familyId: String = "",
    val familySecret: String = "",
    val localIp: String = "",
    val serverPort: Int = 0,
    val trustedPeers: List<SyncPeer> = emptyList(),
    val knownFamilyPeers: List<SyncPeer> = emptyList(),
    val nearbyPeers: List<SyncPeer> = emptyList(),
    val isSyncing: Boolean = false,
    val lastSyncTimeMs: Long = 0L,
    val lastStatus: String = ""
)

@Singleton
class LanSyncEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val historyDao: HistoryDao,
    private val watchlistDao: WatchlistDao,
    private val sourceConfigDao: SourceConfigDao,
    private val prefs: ReelPreferences,
    private val okHttpClient: OkHttpClient
) {
    private val syncErrorHandler = CoroutineExceptionHandler { _, throwable ->
        Log.w(TAG, "LanSyncEngine background error: ${throwable.message}", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + syncErrorHandler)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }
    private val prettyJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    private val _uiState = MutableStateFlow(LanSyncUiState())
    val uiState: StateFlow<LanSyncUiState> = _uiState.asStateFlow()

    private val _incomingHandoff = MutableSharedFlow<HandoffPlayRequest>(extraBufferCapacity = 4)
    val incomingHandoff: SharedFlow<HandoffPlayRequest> = _incomingHandoff.asSharedFlow()

    private val _incomingInvite = MutableSharedFlow<FamilyInviteRequest>(extraBufferCapacity = 4)
    val incomingInvite: SharedFlow<FamilyInviteRequest> = _incomingInvite.asSharedFlow()

    private val _pendingIncomingInvite = MutableStateFlow<FamilyInviteRequest?>(null)
    val pendingIncomingInvite: StateFlow<FamilyInviteRequest?> = _pendingIncomingInvite.asStateFlow()

    private val _sourcesChangedTick = MutableStateFlow(0)
    val sourcesChangedTick: StateFlow<Int> = _sourcesChangedTick.asStateFlow()

    private val peersMap = ConcurrentHashMap<String, SyncPeer>()
    private val knownFamilyPeersMap = ConcurrentHashMap<String, SyncPeer>()
    private val outgoingPendingInvites = ConcurrentHashMap<String, FamilyInviteRequest>()
    private val seenInviteKeys = ConcurrentHashMap<String, Long>()
    @Volatile private var knownPeersLoadedForFamily: String? = null
    private val syncMutex = Mutex()

    @Volatile private var running = false
    @Volatile private var currentDeviceType: SyncDeviceType = SyncDeviceType.PHONE
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var udpListenSocket: DatagramSocket? = null
    @Volatile private var multicastLock: WifiManager.MulticastLock? = null
    @Volatile private var lastBackgroundSyncAt: Long = 0L

    private var serverJob: Job? = null
    private var udpListenJob: Job? = null
    private var udpBeaconJob: Job? = null
    private var invitePollJob: Job? = null

    private val syncHttpClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .proxy(java.net.Proxy.NO_PROXY)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    fun start(deviceType: SyncDeviceType) {
        currentDeviceType = deviceType
        if (running) {
            scope.launch {
                refreshIdentityState()
                broadcastBeaconOnce()
                requestSilentSync()
            }
            return
        }
        running = true
        acquireMulticastLock()
        scope.launch {
            refreshIdentityState()
            startHttpServer()
            startUdpDiscovery()
            startInvitePullLoop()
            delay(800L)
            requestSilentSync()
        }
    }

    fun stop() {
        running = false
        serverJob?.cancel()
        udpListenJob?.cancel()
        udpBeaconJob?.cancel()
        invitePollJob?.cancel()
        runCatching { serverSocket?.close() }
        runCatching { udpListenSocket?.close() }
        releaseMulticastLock()
        serverSocket = null
        udpListenSocket = null
    }

    private fun acquireMulticastLock() {
        runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            if (multicastLock == null) {
                multicastLock = wm.createMulticastLock("lamplit_lan_sync").apply {
                    setReferenceCounted(false)
                }
            }
            if (multicastLock?.isHeld == false) {
                multicastLock?.acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        }
        multicastLock = null
    }

    fun consumeIncomingInvite() {
        _pendingIncomingInvite.value = null
    }

    private fun deliverIncomingInvite(invite: FamilyInviteRequest) {
        val myId = _uiState.value.deviceId
        if (invite.familyId.isBlank() || invite.familySecret.length < 6) return
        if (invite.fromDeviceId == myId) return
        if (invite.targetDeviceId.isNotBlank() && myId.isNotBlank() && invite.targetDeviceId != myId) return
        if (_uiState.value.familyId == invite.familyId) return
        val key = "${invite.fromDeviceId}|${invite.familyId}|${invite.sentAt}"
        val now = System.currentTimeMillis()
        seenInviteKeys.entries.removeIf { now - it.value > 180_000L }
        if (seenInviteKeys.putIfAbsent(key, now) != null) return
        _pendingIncomingInvite.value = invite
        _incomingInvite.tryEmit(invite)
    }

    suspend fun refreshIdentityState() {
        val defaultName = buildDefaultDeviceName(currentDeviceType)
        val (devId, devName) = prefs.ensureLanSyncDeviceIdentity(defaultName)
        val enabled = prefs.lanSyncEnabled.first()
        val fid = prefs.lanSyncFamilyId.first()
        val sec = prefs.lanSyncFamilySecret.first()
        val ip = detectLocalIpv4().orEmpty()
        val port = serverSocket?.localPort ?: 0
        ensureKnownPeersLoaded(fid, devId)
        publishPeerSnapshot(
            enabled = enabled,
            deviceId = devId,
            deviceName = devName,
            familyId = fid,
            familySecret = sec,
            localIp = ip,
            serverPort = port
        )
    }

    private suspend fun ensureKnownPeersLoaded(familyId: String, myDeviceId: String) {
        if (familyId.isBlank()) {
            knownFamilyPeersMap.clear()
            knownPeersLoadedForFamily = ""
            return
        }
        if (knownPeersLoadedForFamily == familyId) return
        knownFamilyPeersMap.clear()
        val raw = prefs.getLanSyncKnownPeersJson()
        if (raw.isNotBlank()) {
            val saved = runCatching { json.decodeFromString<List<SyncPeer>>(raw) }.getOrDefault(emptyList())
            saved.filter { it.familyId == familyId && it.deviceId != myDeviceId && it.deviceId.isNotBlank() }
                .forEach { knownFamilyPeersMap[it.deviceId] = it }
        }
        knownPeersLoadedForFamily = familyId
    }

    private fun persistKnownFamilyPeersAsync() {
        val snapshot = knownFamilyPeersMap.values.toList()
        scope.launch {
            val encoded = runCatching { json.encodeToString(snapshot) }.getOrDefault("")
            prefs.saveLanSyncKnownPeersJson(encoded)
        }
    }

    suspend fun ensureFamilyGroupCreated(): Pair<String, String> {
        val pair = prefs.getOrCreateSyncFamily()
        refreshIdentityState()
        broadcastBeaconOnce()
        return pair
    }

    suspend fun joinFamily(familyId: String, familySecret: String): Result<SyncApplySummary> = runCatching {
        val fid = familyId.trim()
        val sec = familySecret.trim()
        require(fid.isNotBlank() && sec.isNotBlank()) { "家庭码与密钥不能为空" }
        val prevFid = _uiState.value.familyId
        if (prevFid != fid) {
            knownFamilyPeersMap.clear()
            knownPeersLoadedForFamily = null
            prefs.saveLanSyncKnownPeersJson("")
        }
        prefs.joinSyncFamily(fid, sec)
        refreshIdentityState()
        broadcastBeaconOnce()
        delay(500L)
        syncWithAllPeers(overwriteSources = false).getOrDefault(SyncApplySummary())
    }

    suspend fun leaveFamily() {
        knownFamilyPeersMap.clear()
        knownPeersLoadedForFamily = ""
        prefs.saveLanSyncKnownPeersJson("")
        prefs.leaveSyncFamily()
        refreshIdentityState()
        _uiState.value = _uiState.value.copy(lastStatus = "已退出家庭同步组")
    }

    /**
     * Sends a LAN family group invitation to an unpaired nearby device.
     * The target device must explicitly confirm in a modal dialog before joining.
     */
    suspend fun invitePeerToFamily(peer: SyncPeer): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            refreshIdentityState()
            val st = _uiState.value
            require(st.familyId.isNotBlank() && st.familySecret.isNotBlank()) { "请先创建或加入家庭同步组" }
            val inviteObj = FamilyInviteRequest(
                fromDeviceId = st.deviceId,
                fromDeviceName = st.deviceName.ifBlank { "掌灯设备" },
                fromDeviceType = currentDeviceType,
                targetDeviceId = peer.deviceId,
                familyId = st.familyId,
                familySecret = st.familySecret
            )
            val payload = json.encodeToString(inviteObj)
            outgoingPendingInvites[peer.deviceId] = inviteObj
            val tcpRes = runCatching {
                val req = Request.Builder()
                    .url("http://${peer.host}:${peer.port}/sync/invite")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                syncHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("对方拒绝或版本过旧（HTTP ${resp.code}）")
                }
            }
            if (tcpRes.isSuccess) {
                outgoingPendingInvites.remove(peer.deviceId)
                _uiState.value = _uiState.value.copy(lastStatus = "已向 ${peer.deviceName} 发送入组邀请，请在对方设备上点击确认")
            } else {
                // Multi-channel fallback for TVs/routers blocking inbound TCP (e.g. K950):
                // 1) Bound Wi-Fi UDP unicast + subnet broadcast + 255.255.255.255
                // 2) Immediate SyncBeacon carrying pendingInviteTargets so TV reverse-pulls via outbound TCP GET /sync/pending-invite
                val udpBytes = ("INVITE:" + payload).toByteArray(StandardCharsets.UTF_8)
                sendUdpPayloadMultiTarget(udpBytes, extraUnicastHost = peer.host)
                broadcastBeaconOnce(extraUnicastHost = peer.host)
                // Short background redelivery window (12s) while outgoingPendingInvites remains pullable for 90s
                scope.launch {
                    repeat(4) {
                        delay(3_000L)
                        val stillPending = outgoingPendingInvites[peer.deviceId]
                        val peerJoined = peersMap[peer.deviceId]?.familyId == st.familyId
                        if (stillPending == null || peerJoined) return@launch
                        sendUdpPayloadMultiTarget(udpBytes, extraUnicastHost = peer.host)
                        broadcastBeaconOnce(extraUnicastHost = peer.host)
                    }
                }
                _uiState.value = _uiState.value.copy(lastStatus = "已向 ${peer.deviceName} 推送入组邀请，请在电视上点击确认（如未弹出请稍候 3~5 秒）")
            }
        }
    }

    suspend fun acceptIncomingInvite(invite: FamilyInviteRequest): Result<SyncApplySummary> =
        joinFamily(invite.familyId, invite.familySecret)

    suspend fun setSyncEnabled(enabled: Boolean) {
        prefs.setLanSyncEnabled(enabled)
        refreshIdentityState()
        if (enabled) requestSilentSync()
    }

    suspend fun buildJoinQrPayload(): String {
        val (fid, sec) = ensureFamilyGroupCreated()
        val state = _uiState.value
        return Uri.Builder()
            .scheme("lamplit-sync")
            .authority("join")
            .appendQueryParameter("fid", fid)
            .appendQueryParameter("sec", sec)
            .appendQueryParameter("name", state.deviceName)
            .build()
            .toString()
    }

    fun parseJoinQrPayload(raw: String): Pair<String, String>? {
        val clean = raw.trim()
        if (clean.startsWith("lamplit-sync://", ignoreCase = true)) {
            val uri = runCatching { Uri.parse(clean) }.getOrNull() ?: return null
            val fid = uri.getQueryParameter("fid")?.trim().orEmpty()
            val sec = uri.getQueryParameter("sec")?.trim().orEmpty()
            if (fid.isNotBlank() && sec.isNotBlank()) return fid to sec
        }
        // Also support "familyId:secret" manual paste format
        if (clean.contains(":")) {
            val parts = clean.split(":", limit = 2)
            val fid = parts[0].trim()
            val sec = parts[1].trim()
            if (fid.length >= 4 && sec.length >= 6) return fid to sec
        }
        return null
    }

    fun requestSilentSync() {
        scope.launch {
            val now = System.currentTimeMillis()
            if (now - lastBackgroundSyncAt < 3_500L) return@launch
            lastBackgroundSyncAt = now
            val st = _uiState.value
            if (!st.enabled || st.familyId.isBlank() || st.familySecret.isBlank()) return@launch
            broadcastBeaconOnce()
            if (st.trustedPeers.isEmpty()) delay(600L)
            syncWithAllPeers(overwriteSources = false)
        }
    }

    suspend fun syncWithAllPeers(overwriteSources: Boolean = false): Result<SyncApplySummary> =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                runCatching {
                    refreshIdentityState()
                    val st = _uiState.value
                    if (st.familyId.isBlank() || st.familySecret.isBlank()) {
                        error("尚未加入家庭同步组")
                    }
                    val peers = st.trustedPeers
                    if (peers.isEmpty()) {
                        _uiState.value = _uiState.value.copy(
                            isSyncing = false,
                            lastStatus = "当前局域网暂未发现其他已入组设备"
                        )
                        return@runCatching SyncApplySummary()
                    }
                    _uiState.value = _uiState.value.copy(isSyncing = true, lastStatus = "正在与 ${peers.size} 台设备同步…")

                    var totalSummary = SyncApplySummary()
                    var okCount = 0
                    val localSnapshot = buildLocalSnapshot(overwriteSources = overwriteSources)
                    val payloadBytes = json.encodeToString(localSnapshot).toByteArray(StandardCharsets.UTF_8)

                    for (peer in peers) {
                        val res = runCatching {
                            val req = Request.Builder()
                                .url("http://${peer.host}:${peer.port}/sync/exchange")
                                .header("X-Lamplit-Family", st.familyId)
                                .header("X-Lamplit-Token", st.familySecret)
                                .post(payloadBytes.toRequestBody(JSON_MEDIA_TYPE))
                                .build()
                            syncHttpClient.newCall(req).execute().use { resp ->
                                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                                val body = resp.body?.string().orEmpty()
                                val remoteSnap = json.decodeFromString<LamplitSyncSnapshot>(body)
                                applyRemoteSnapshot(remoteSnap)
                            }
                        }
                        res.onSuccess { summary ->
                            okCount++
                            totalSummary = SyncApplySummary(
                                historiesAddedOrUpdated = totalSummary.historiesAddedOrUpdated + summary.historiesAddedOrUpdated,
                                historiesDeleted = totalSummary.historiesDeleted + summary.historiesDeleted,
                                watchlistAddedOrUpdated = totalSummary.watchlistAddedOrUpdated + summary.watchlistAddedOrUpdated,
                                watchlistDeleted = totalSummary.watchlistDeleted + summary.watchlistDeleted,
                                sourcesAddedOrUpdated = totalSummary.sourcesAddedOrUpdated + summary.sourcesAddedOrUpdated,
                                sourcesDeleted = totalSummary.sourcesDeleted + summary.sourcesDeleted,
                                homeSectionsUpdated = totalSummary.homeSectionsUpdated || summary.homeSectionsUpdated
                            )
                        }.onFailure { err ->
                            Log.w(TAG, "Sync with ${peer.deviceName} (${peer.host}:${peer.port}) failed: ${err.message}")
                        }
                    }

                    val statusMsg = if (okCount > 0) {
                        if (overwriteSources) {
                            "已将本机影视源覆盖同步至 $okCount 台设备"
                        } else if (totalSummary.totalChanges > 0) {
                            "已同步 $okCount 台设备（更新 ${totalSummary.totalChanges} 项）"
                        } else {
                            "已与 $okCount 台设备对齐，数据已是最新"
                        }
                    } else {
                        "暂未连上同组设备，请确认处于同一 Wi-Fi"
                    }
                    _uiState.value = _uiState.value.copy(
                        isSyncing = false,
                        lastSyncTimeMs = System.currentTimeMillis(),
                        lastStatus = statusMsg
                    )
                    totalSummary
                }.onFailure { err ->
                    _uiState.value = _uiState.value.copy(
                        isSyncing = false,
                        lastStatus = "同步失败：${err.message ?: "网络异常"}"
                    )
                }
            }
        }

    suspend fun sendHandoff(peer: SyncPeer, request: HandoffPlayRequest): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val st = _uiState.value
                require(st.familyId.isNotBlank() && st.familySecret.isNotBlank()) { "请先加入同一家庭同步组" }
                val enriched = request.copy(
                    fromDeviceName = st.deviceName.ifBlank { buildDefaultDeviceName(currentDeviceType) },
                    fromDeviceType = currentDeviceType,
                    sentAt = System.currentTimeMillis()
                )
                val body = json.encodeToString(enriched).toRequestBody(JSON_MEDIA_TYPE)
                val req = Request.Builder()
                    .url("http://${peer.host}:${peer.port}/sync/handoff")
                    .header("X-Lamplit-Family", st.familyId)
                    .header("X-Lamplit-Token", st.familySecret)
                    .post(body)
                    .build()
                syncHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("目标设备拒绝接力 (HTTP ${resp.code})")
                }
            }
        }

    suspend fun exportBackupJson(): String = withContext(Dispatchers.IO) {
        val snap = buildLocalSnapshot(overwriteSources = false)
        prettyJson.encodeToString(snap)
    }

    suspend fun importBackupJson(rawJson: String): Result<SyncApplySummary> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                val snap = json.decodeFromString<LamplitSyncSnapshot>(rawJson.trim())
                applyRemoteSnapshot(snap)
            }
        }
    }

    private suspend fun buildLocalSnapshot(overwriteSources: Boolean): LamplitSyncSnapshot {
        val st = _uiState.value
        val isTv = currentDeviceType == SyncDeviceType.TV
        val histories = historyDao.getAll().map { SyncHistoryRecord.fromEntity(it) }
        val watchlist = watchlistDao.getAll().map { SyncWatchlistRecord.fromEntity(it) }
        val sources = sourceConfigDao.getAll().map { SyncSourceRecord.fromEntity(it) }
        val homePrefs = if (isTv) prefs.tvHomeSectionPrefs.first() else prefs.homeSectionPrefs.first()
        val homeUpdatedAt = if (isTv) prefs.getTvHomeSectionPrefsUpdatedAt() else prefs.getHomeSectionPrefsUpdatedAt()

        return LamplitSyncSnapshot(
            schemaVersion = 1,
            exportedAt = System.currentTimeMillis(),
            deviceId = st.deviceId,
            deviceName = st.deviceName,
            deviceType = currentDeviceType,
            histories = histories,
            historyTombstones = prefs.getTombstones("history"),
            watchlist = watchlist,
            watchlistTombstones = prefs.getTombstones("watchlist"),
            sources = sources,
            sourceTombstones = prefs.getTombstones("sources"),
            homeSections = SyncHomeSectionsPayload.fromPrefs(homePrefs, homeUpdatedAt, currentDeviceType),
            overwriteSources = overwriteSources
        )
    }

    private suspend fun applyRemoteSnapshot(remote: LamplitSyncSnapshot): SyncApplySummary {
        val isTv = currentDeviceType == SyncDeviceType.TV
        // 1. Histories
        val localHistories = historyDao.getAll().map { SyncHistoryRecord.fromEntity(it) }
        val histMerge = SyncMergeEngine.mergeHistories(
            local = localHistories,
            remote = remote.histories,
            localTombstones = prefs.getTombstones("history"),
            remoteTombstones = remote.historyTombstones
        )
        histMerge.upserts.forEach { historyDao.upsert(it.toEntity()) }
        histMerge.deletes.forEach { historyDao.delete(it) }
        prefs.replaceTombstones("history", histMerge.mergedTombstones)

        // 2. Watchlist
        val localWatchlist = watchlistDao.getAll().map { SyncWatchlistRecord.fromEntity(it) }
        val wlMerge = SyncMergeEngine.mergeWatchlist(
            local = localWatchlist,
            remote = remote.watchlist,
            localTombstones = prefs.getTombstones("watchlist"),
            remoteTombstones = remote.watchlistTombstones
        )
        wlMerge.upserts.forEach { watchlistDao.upsert(it.toEntity()) }
        wlMerge.deletes.forEach { watchlistDao.delete(it) }
        prefs.replaceTombstones("watchlist", wlMerge.mergedTombstones)

        // 3. Sources (smart dedup + empty-device lock + optional explicit overwrite)
        val localSources = sourceConfigDao.getAll().map { SyncSourceRecord.fromEntity(it) }
        val srcMerge = SyncMergeEngine.mergeSources(
            local = localSources,
            remote = remote.sources,
            localTombstones = prefs.getTombstones("sources"),
            remoteTombstones = remote.sourceTombstones,
            overwriteSources = remote.overwriteSources
        )
        srcMerge.upserts.forEach { sourceConfigDao.upsert(it.toEntity()) }
        srcMerge.deletes.forEach { sourceConfigDao.delete(it) }
        prefs.replaceTombstones("sources", srcMerge.mergedTombstones)
        if (srcMerge.upserts.isNotEmpty() || srcMerge.deletes.isNotEmpty()) {
            _sourcesChangedTick.value += 1
        }

        // 4. Home sections (TV preserves local short_drama red line)
        val localSections = if (isTv) prefs.tvHomeSectionPrefs.first() else prefs.homeSectionPrefs.first()
        val localSecUpdatedAt = if (isTv) prefs.getTvHomeSectionPrefsUpdatedAt() else prefs.getHomeSectionPrefsUpdatedAt()
        val mergedSections = SyncMergeEngine.mergeHomeSections(
            local = localSections,
            localUpdatedAt = localSecUpdatedAt,
            remote = remote.homeSections,
            targetIsTv = isTv
        )
        if (mergedSections != null && remote.homeSections != null) {
            if (isTv) {
                prefs.saveTvHomeSectionPrefs(mergedSections, remote.homeSections.updatedAt)
            } else {
                prefs.saveHomeSectionPrefsWithTimestamp(mergedSections, remote.homeSections.updatedAt)
            }
        }

        return SyncApplySummary(
            historiesAddedOrUpdated = histMerge.upserts.size,
            historiesDeleted = histMerge.deletes.size,
            watchlistAddedOrUpdated = wlMerge.upserts.size,
            watchlistDeleted = wlMerge.deletes.size,
            sourcesAddedOrUpdated = srcMerge.upserts.size,
            sourcesDeleted = srcMerge.deletes.size,
            homeSectionsUpdated = mergedSections != null
        )
    }

    private fun startHttpServer() {
        serverJob?.cancel()
        serverJob = scope.launch {
            val srv = runCatching {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress("0.0.0.0", PREFERRED_HTTP_PORT))
                }
            }.getOrElse {
                runCatching { ServerSocket(0) }.getOrNull()
            } ?: return@launch
            serverSocket = srv
            refreshIdentityState()
            while (isActive && running && !srv.isClosed) {
                val client = runCatching { srv.accept() }.getOrNull() ?: break
                launch {
                    runCatching { handleHttpClient(client) }
                        .onFailure { Log.w(TAG, "HTTP sync handler error: ${it.message}") }
                }
            }
        }
    }

    private suspend fun handleHttpClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 10_000
            val input = BufferedInputStream(sock.getInputStream())
            val reqLine = readLineAscii(input) ?: return
            val parts = reqLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore("?")
            val queryStr = parts[1].substringAfter("?", "")

            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readLineAscii(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }
            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 8 * 1024 * 1024) ?: 0
            val bodyBytes = if (contentLength > 0) {
                val buf = ByteArray(contentLength)
                var readTotal = 0
                while (readTotal < contentLength) {
                    val n = input.read(buf, readTotal, contentLength - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                buf.copyOf(readTotal)
            } else {
                ByteArray(0)
            }

            val st = _uiState.value
            if (method == "GET" && path == "/sync/ping") {
                val beacon = SyncBeacon(st.deviceId, st.deviceName, currentDeviceType, st.familyId, st.serverPort, activePendingInviteTargets())
                writeHttpResponse(sock, 200, json.encodeToString(beacon))
                return
            }

            // Reverse-pull endpoint: allows TV/devices whose inbound TCP/UDP is blocked to pull queued invites via outbound HTTP
            if (method == "GET" && path == "/sync/pending-invite") {
                val reqDevId = queryStr.split("&")
                    .mapNotNull { kv ->
                        val idx = kv.indexOf('=')
                        if (idx > 0) kv.substring(0, idx) to Uri.decode(kv.substring(idx + 1)) else null
                    }
                    .firstOrNull { it.first == "deviceId" }
                    ?.second
                    .orEmpty()
                val now = System.currentTimeMillis()
                outgoingPendingInvites.entries.removeIf { now - it.value.sentAt > 90_000L }
                val pending = if (reqDevId.isNotBlank()) outgoingPendingInvites.remove(reqDevId) else null
                if (pending != null) {
                    writeHttpResponse(sock, 200, json.encodeToString(pending))
                } else {
                    writeHttpResponse(sock, 200, """{"pending":false}""")
                }
                return
            }

            // Unauthenticated LAN invitation endpoint: never auto-joins; emits to UI for explicit user approval
            if (method == "POST" && path == "/sync/invite") {
                val invite = runCatching {
                    json.decodeFromString<FamilyInviteRequest>(String(bodyBytes, StandardCharsets.UTF_8))
                }.getOrNull()
                if (invite == null ||
                    invite.familyId.isBlank() ||
                    invite.familySecret.length < 6 ||
                    invite.fromDeviceId == st.deviceId
                ) {
                    writeHttpResponse(sock, 400, """{"error":"bad_invite"}""")
                    return
                }
                deliverIncomingInvite(invite)
                writeHttpResponse(sock, 200, """{"ok":true}""")
                return
            }

            // Authenticated endpoints
            val reqFid = headers["x-lamplit-family"].orEmpty()
            val reqTok = headers["x-lamplit-token"].orEmpty()
            if (st.familyId.isBlank() || st.familySecret.isBlank() ||
                reqFid != st.familyId || reqTok != st.familySecret
            ) {
                writeHttpResponse(sock, 403, """{"error":"unauthorized"}""")
                return
            }

            when {
                method == "POST" && path == "/sync/exchange" -> {
                    val remoteSnap = runCatching {
                        json.decodeFromString<LamplitSyncSnapshot>(String(bodyBytes, StandardCharsets.UTF_8))
                    }.getOrNull()
                    if (remoteSnap == null) {
                        writeHttpResponse(sock, 400, """{"error":"bad_payload"}""")
                        return
                    }
                    syncMutex.withLock {
                        applyRemoteSnapshot(remoteSnap)
                        val replySnap = buildLocalSnapshot(overwriteSources = false)
                        writeHttpResponse(sock, 200, json.encodeToString(replySnap))
                    }
                    _uiState.value = _uiState.value.copy(
                        lastSyncTimeMs = System.currentTimeMillis(),
                        lastStatus = "已与 ${remoteSnap.deviceName.ifBlank { "家庭设备" }} 完成双向同步"
                    )
                }

                method == "POST" && path == "/sync/handoff" -> {
                    val req = runCatching {
                        json.decodeFromString<HandoffPlayRequest>(String(bodyBytes, StandardCharsets.UTF_8))
                    }.getOrNull()
                    if (req == null) {
                        writeHttpResponse(sock, 400, """{"error":"bad_handoff"}""")
                        return
                    }
                    _incomingHandoff.tryEmit(req)
                    writeHttpResponse(sock, 200, """{"ok":true}""")
                }

                else -> writeHttpResponse(sock, 404, """{"error":"not_found"}""")
            }
        }
    }

    private fun startUdpDiscovery() {
        udpListenJob?.cancel()
        udpBeaconJob?.cancel()

        udpListenJob = scope.launch {
            val sock = runCatching {
                DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(UDP_DISCOVERY_PORT))
                    soTimeout = 3000
                }
            }.getOrNull() ?: return@launch
            udpListenSocket = sock
            val buf = ByteArray(2048)
            while (isActive && running && !sock.isClosed) {
                val packet = DatagramPacket(buf, buf.size)
                try {
                    sock.receive(packet)
                    val msg = String(packet.data, 0, packet.length, StandardCharsets.UTF_8).trim()
                    val myId = _uiState.value.deviceId
                    if (msg.startsWith("INVITE:")) {
                        val invite = runCatching {
                            json.decodeFromString<FamilyInviteRequest>(msg.removePrefix("INVITE:"))
                        }.getOrNull()
                        if (invite != null) {
                            deliverIncomingInvite(invite)
                        }
                        continue
                    }
                    val beacon = runCatching { json.decodeFromString<SyncBeacon>(msg) }.getOrNull() ?: continue
                    if (beacon.deviceId.isBlank() || beacon.deviceId == myId || beacon.port <= 0) continue
                    val host = packet.address?.hostAddress.orEmpty()
                    if (host.isBlank() || host == "127.0.0.1") continue
                    val peer = SyncPeer(
                        deviceId = beacon.deviceId,
                        deviceName = beacon.deviceName.ifBlank { beacon.deviceType.name },
                        deviceType = beacon.deviceType,
                        familyId = beacon.familyId,
                        host = host,
                        port = beacon.port,
                        lastSeenAt = System.currentTimeMillis()
                    )
                    peersMap[beacon.deviceId] = peer
                    val curFamily = _uiState.value.familyId
                    if (curFamily.isNotBlank() && peer.familyId == curFamily) {
                        val prev = knownFamilyPeersMap[peer.deviceId]
                        knownFamilyPeersMap[peer.deviceId] = peer
                        if (prev == null || prev.deviceName != peer.deviceName || prev.host != peer.host || prev.port != peer.port) {
                            persistKnownFamilyPeersAsync()
                        }
                    }
                    if (myId.isNotBlank() && myId in beacon.pendingInviteTargets) {
                        scope.launch { pullPendingInviteFromPeer(host, beacon.port, myId) }
                    }
                    publishCurrentPeers()
                } catch (_: Throwable) {
                    // Timeout tick: prune stale peers
                    pruneStalePeers()
                }
            }
        }

        udpBeaconJob = scope.launch {
            while (isActive && running) {
                broadcastBeaconOnce()
                delay(12_000L)
            }
        }
    }

    private fun activePendingInviteTargets(): List<String> {
        val now = System.currentTimeMillis()
        outgoingPendingInvites.entries.removeIf { now - it.value.sentAt > 90_000L }
        return outgoingPendingInvites.keys.toList()
    }

    private fun startInvitePullLoop() {
        invitePollJob?.cancel()
        invitePollJob = scope.launch {
            while (isActive && running) {
                delay(4_000L)
                val st = _uiState.value
                if (st.deviceId.isBlank()) continue
                // Poll nearby devices that belong to a different (non-empty) family so even if TV blocks inbound TCP+UDP,
                // outbound TCP GET /sync/pending-invite immediately delivers the invite modal!
                val candidates = peersMap.values.filter { p ->
                    p.familyId.isNotBlank() && p.familyId != st.familyId
                }
                for (peer in candidates) {
                    pullPendingInviteFromPeer(peer.host, peer.port, st.deviceId)
                }
            }
        }
    }

    private fun pullPendingInviteFromPeer(host: String, port: Int, myDeviceId: String) {
        if (host.isBlank() || port <= 0 || myDeviceId.isBlank()) return
        runCatching {
            val req = Request.Builder()
                .url("http://$host:$port/sync/pending-invite?deviceId=${Uri.encode(myDeviceId)}")
                .get()
                .build()
            syncHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return
                val body = resp.body?.string().orEmpty()
                if (!body.contains("familySecret")) return
                val invite = runCatching { json.decodeFromString<FamilyInviteRequest>(body) }.getOrNull() ?: return
                deliverIncomingInvite(invite)
            }
        }
    }

    fun broadcastBeaconOnce(extraUnicastHost: String? = null) {
        scope.launch {
            runCatching {
                val st = _uiState.value
                val port = serverSocket?.localPort ?: return@launch
                if (st.deviceId.isBlank() || port <= 0) return@launch
                val payload = json.encodeToString(
                    SyncBeacon(
                        deviceId = st.deviceId,
                        deviceName = st.deviceName,
                        deviceType = currentDeviceType,
                        familyId = st.familyId,
                        port = port,
                        pendingInviteTargets = activePendingInviteTargets()
                    )
                ).toByteArray(StandardCharsets.UTF_8)
                sendUdpPayloadMultiTarget(payload, extraUnicastHost = extraUnicastHost)
            }.onFailure {
                Log.w(TAG, "UDP beacon error: ${it.message}")
            }
        }
    }

    /**
     * Sends a UDP packet bound to each active IPv4 LAN interface (bypassing dual-SIM cellular routing)
     * to subnet-directed broadcast (e.g. 192.168.100.255), 255.255.255.255, and optional unicast target.
     */
    private fun sendUdpPayloadMultiTarget(payload: ByteArray, extraUnicastHost: String? = null) {
        val lanBindings = detectLocalIpv4Interfaces()
        val unicastAddr = extraUnicastHost?.takeIf { it.isNotBlank() }?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
        val globalBroadcast = runCatching { InetAddress.getByName("255.255.255.255") }.getOrNull()

        if (lanBindings.isEmpty()) {
            runCatching {
                DatagramSocket().use { sock ->
                    sock.broadcast = true
                    if (unicastAddr != null) {
                        runCatching { sock.send(DatagramPacket(payload, payload.size, unicastAddr, UDP_DISCOVERY_PORT)) }
                    }
                    if (globalBroadcast != null) {
                        runCatching { sock.send(DatagramPacket(payload, payload.size, globalBroadcast, UDP_DISCOVERY_PORT)) }
                    }
                }
            }
            return
        }

        for ((localAddr, subnetBroadcast) in lanBindings) {
            runCatching {
                DatagramSocket(InetSocketAddress(localAddr, 0)).use { sock ->
                    sock.broadcast = true
                    if (unicastAddr != null) {
                        runCatching { sock.send(DatagramPacket(payload, payload.size, unicastAddr, UDP_DISCOVERY_PORT)) }
                    }
                    if (subnetBroadcast != null) {
                        runCatching { sock.send(DatagramPacket(payload, payload.size, subnetBroadcast, UDP_DISCOVERY_PORT)) }
                    }
                    if (globalBroadcast != null) {
                        runCatching { sock.send(DatagramPacket(payload, payload.size, globalBroadcast, UDP_DISCOVERY_PORT)) }
                    }
                }
            }
        }
    }

    private fun detectLocalIpv4Interfaces(): List<Pair<Inet4Address, InetAddress?>> = runCatching {
        val result = mutableListOf<Pair<Inet4Address, InetAddress?>>()
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching result
        while (interfaces.hasMoreElements()) {
            val nif = interfaces.nextElement()
            if (!nif.isUp || nif.isLoopback) continue
            for (ia in nif.interfaceAddresses) {
                val addr = ia.address
                if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                    result += addr to ia.broadcast
                }
            }
        }
        result
    }.getOrDefault(emptyList())

    private fun pruneStalePeers() {
        val cutoff = System.currentTimeMillis() - 45_000L
        var changed = false
        val iter = peersMap.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value.lastSeenAt < cutoff) {
                iter.remove()
                changed = true
            }
        }
        if (changed) publishCurrentPeers()
    }

    private fun publishCurrentPeers() {
        val cur = _uiState.value
        publishPeerSnapshot(
            enabled = cur.enabled,
            deviceId = cur.deviceId,
            deviceName = cur.deviceName,
            familyId = cur.familyId,
            familySecret = cur.familySecret,
            localIp = cur.localIp,
            serverPort = cur.serverPort
        )
    }

    private fun publishPeerSnapshot(
        enabled: Boolean,
        deviceId: String,
        deviceName: String,
        familyId: String,
        familySecret: String,
        localIp: String,
        serverPort: Int
    ) {
        val all = peersMap.values.sortedByDescending { it.lastSeenAt }
        val trusted = if (familyId.isNotBlank()) all.filter { it.familyId == familyId } else emptyList()
        val nearby = if (familyId.isNotBlank()) all.filter { it.familyId != familyId } else all
        val onlineIds = trusted.map { it.deviceId }.toSet()
        // Merge currently online trusted peers with persisted known family peers (online first, then offline)
        if (familyId.isNotBlank()) {
            trusted.forEach { knownFamilyPeersMap[it.deviceId] = it }
        }
        val knownAll = if (familyId.isNotBlank()) {
            knownFamilyPeersMap.values
                .filter { it.familyId == familyId && it.deviceId != deviceId }
                .sortedWith(
                    compareByDescending<SyncPeer> { it.deviceId in onlineIds }
                        .thenByDescending { it.lastSeenAt }
                )
        } else {
            emptyList()
        }
        _uiState.value = _uiState.value.copy(
            enabled = enabled,
            deviceId = deviceId,
            deviceName = deviceName,
            deviceType = currentDeviceType,
            familyId = familyId,
            familySecret = familySecret,
            localIp = localIp,
            serverPort = serverPort,
            trustedPeers = trusted,
            knownFamilyPeers = knownAll,
            nearbyPeers = nearby
        )
    }

    private fun readLineAscii(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString("UTF-8")
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, StandardCharsets.UTF_8)
            }
            baos.write(b)
            prev = b
        }
    }

    private fun writeHttpResponse(socket: Socket, code: Int, jsonBody: String) {
        val bodyBytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        val statusText = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            else -> "Not Found"
        }
        val header = buildString {
            append("HTTP/1.1 $code $statusText\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.UTF_8)
        val out = socket.getOutputStream()
        out.write(header)
        out.write(bodyBytes)
        out.flush()
    }

    private fun buildDefaultDeviceName(type: SyncDeviceType): String {
        val model = Build.MODEL.orEmpty().trim()
        val label = when (type) {
            SyncDeviceType.TV -> "电视"
            SyncDeviceType.TABLET -> "平板"
            SyncDeviceType.PHONE -> "手机"
        }
        return if (model.isNotBlank()) "$model ($label)" else "掌灯$label"
    }

    private fun detectLocalIpv4(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
        while (interfaces.hasMoreElements()) {
            val nif = interfaces.nextElement()
            if (!nif.isUp || nif.isLoopback) continue
            val addrs = nif.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                    return@runCatching addr.hostAddress
                }
            }
        }
        null
    }.getOrNull()

    companion object {
        private const val TAG = "LanSyncEngine"
        private const val PREFERRED_HTTP_PORT = 18960
        private const val UDP_DISCOVERY_PORT = 18961
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
