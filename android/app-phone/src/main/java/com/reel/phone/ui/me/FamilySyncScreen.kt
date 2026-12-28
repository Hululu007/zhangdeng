package com.reel.phone.ui.me

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.reel.core.data.sync.LanSyncEngine
import com.reel.core.data.sync.LanSyncUiState
import com.reel.core.data.sync.PeerTransferStatus
import com.reel.core.data.sync.SyncDeviceType
import com.reel.core.data.sync.SyncPeer
import com.reel.core.data.sync.SyncPhase
import com.reel.core.designsystem.theme.ReelColors
import com.reel.phone.ui.motion.lamplitStaggeredEntrance
import com.reel.phone.ui.sources.PortraitCaptureActivity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class FamilySyncViewModel @Inject constructor(
    private val syncEngine: LanSyncEngine
) : ViewModel() {
    val state: StateFlow<LanSyncUiState> = syncEngine.uiState

    private val _qrPayload = MutableStateFlow<String?>(null)
    val qrPayload: StateFlow<String?> = _qrPayload.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    init {
        refreshDiscovery()
    }

    fun refreshDiscovery() {
        viewModelScope.launch {
            syncEngine.refreshIdentityState()
            syncEngine.broadcastBeaconOnce()
            if (state.value.familyId.isNotBlank()) {
                _qrPayload.value = syncEngine.buildJoinQrPayload()
            }
        }
    }

    fun createFamilyGroup() {
        viewModelScope.launch {
            val (fid, _) = syncEngine.ensureFamilyGroupCreated()
            _qrPayload.value = syncEngine.buildJoinQrPayload()
            _toast.value = "已创建家庭组（家庭码 $fid），其他设备扫码即可加入"
        }
    }

    fun joinByQrOrCode(raw: String) {
        val parsed = syncEngine.parseJoinQrPayload(raw)
        if (parsed == null) {
            _toast.value = "未识别的家庭同步二维码或口令"
            return
        }
        joinManual(parsed.first, parsed.second)
    }

    fun joinManual(familyId: String, secret: String) {
        viewModelScope.launch {
            syncEngine.joinFamily(familyId, secret)
                .onSuccess { summary ->
                    _qrPayload.value = syncEngine.buildJoinQrPayload()
                    _toast.value = if (summary.totalChanges > 0) {
                        "已加入家庭组并同步 ${summary.totalChanges} 项数据"
                    } else {
                        "已加入家庭组 ${familyId.trim()}"
                    }
                }
                .onFailure { err ->
                    _toast.value = "加入失败：${err.message ?: "请检查家庭码与密钥"}"
                }
        }
    }

    fun leaveFamily() {
        viewModelScope.launch {
            syncEngine.leaveFamily()
            _qrPayload.value = null
            _toast.value = "已退出当前家庭同步组"
        }
    }

    fun setSyncEnabled(enabled: Boolean) {
        viewModelScope.launch { syncEngine.setSyncEnabled(enabled) }
    }

    fun invitePeer(peer: SyncPeer) {
        viewModelScope.launch {
            syncEngine.invitePeerToFamily(peer)
                .onSuccess {
                    _toast.value = "已向 ${peer.deviceName} 发送入组邀请，请在对方设备上点击确认"
                }
                .onFailure { err ->
                    _toast.value = "发送邀请失败：${err.message ?: "请确认对方已打开掌灯并升级到最新版本"}"
                }
        }
    }

    fun syncNow(overwriteSources: Boolean = false) {
        viewModelScope.launch {
            syncEngine.syncWithAllPeers(overwriteSources = overwriteSources)
                .onSuccess {
                    _toast.value = state.value.lastStatus.ifBlank { "同步完成" }
                }
                .onFailure { err ->
                    _toast.value = "同步失败：${err.message ?: "网络异常"}"
                }
        }
    }

    suspend fun exportBackupJson(): String = syncEngine.exportBackupJson()

    fun importBackupJson(rawJson: String) {
        viewModelScope.launch {
            syncEngine.importBackupJson(rawJson)
                .onSuccess { summary ->
                    _toast.value = "已恢复备份：观看进度 ${summary.historiesAddedOrUpdated}、追剧 ${summary.watchlistAddedOrUpdated}、影视源 ${summary.sourcesAddedOrUpdated}"
                }
                .onFailure { err ->
                    _toast.value = "备份解析失败：${err.message ?: "文件格式无效"}"
                }
        }
    }

    fun consumeToast() {
        _toast.value = null
    }
}

@Composable
fun FamilySyncScreen(
    onBack: () -> Unit,
    backupOnly: Boolean = false,
    viewModel: FamilySyncViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsState()
    val qrPayload by viewModel.qrPayload.collectAsState()
    val toast by viewModel.toast.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var showManualJoinDialog by remember { mutableStateOf(false) }
    var showOverwriteConfirm by remember { mutableStateOf(false) }
    var showLeaveConfirm by remember { mutableStateOf(false) }
    var invitedPeerIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val qrScanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val raw = result.contents?.trim().orEmpty()
        if (raw.isNotBlank()) {
            viewModel.joinByQrOrCode(raw)
        }
    }

    val exportDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val ok = runCatching {
                    val jsonText = viewModel.exportBackupJson()
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(jsonText.toByteArray(Charsets.UTF_8))
                        }
                    }
                }.isSuccess
                snackbar.showSnackbar(if (ok) "完整备份已导出" else "导出失败，请检查存储权限")
            }
        }
    }

    val importDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val raw = runCatching {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    }
                }.getOrNull()
                if (raw.isNullOrBlank()) {
                    snackbar.showSnackbar("读取备份文件失败")
                } else {
                    viewModel.importBackupJson(raw)
                }
            }
        }
    }

    LaunchedEffect(toast) {
        toast?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeToast()
        }
    }

    val qrBitmap = remember(qrPayload) {
        qrPayload?.let { generateQrBitmap(it, 480) }
    }

    Scaffold(
        containerColor = ReelColors.Ink,
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(ReelColors.Ink)
                .padding(padding)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = ReelColors.Paper)
                }
                Text(
                    text = if (backupOnly) "本地备份与恢复" else "家庭同步组",
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 21.sp,
                    color = ReelColors.Paper,
                    modifier = Modifier.weight(1f)
                )
                if (!backupOnly) {
                    val syncSpin = if (state.isSyncing) {
                        val inf = rememberInfiniteTransition(label = "sync_refresh_spin")
                        inf.animateFloat(
                            initialValue = 0f,
                            targetValue = 360f,
                            animationSpec = infiniteRepeatable(tween(850, easing = LinearEasing), RepeatMode.Restart),
                            label = "sync_refresh_angle"
                        ).value
                    } else {
                        0f
                    }
                    IconButton(onClick = viewModel::refreshDiscovery) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "刷新局域网设备",
                            tint = ReelColors.Lamp,
                            modifier = Modifier.graphicsLayer { rotationZ = syncSpin }
                        )
                    }
                }
            }

            LazyColumn(
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .widthIn(max = 720.dp)
                    .align(Alignment.CenterHorizontally)
            ) {
                if (!backupOnly) {
                // 1. Family group card
                item {
                    Surface(
                        color = ReelColors.Ink2,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .lamplitStaggeredEntrance(0)
                            .border(1.dp, ReelColors.Line, RoundedCornerShape(14.dp))
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (state.familyId.isNotBlank()) "家庭同步组 · ${state.familyId}" else "局域网家庭无感同步",
                                        color = ReelColors.Paper,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 16.sp
                                    )
                                    Text(
                                        text = "本机：${state.deviceName} · ${state.localIp.ifBlank { "未连 Wi-Fi" }}",
                                        color = ReelColors.Dim,
                                        fontSize = 12.sp
                                    )
                                }
                                if (state.familyId.isNotBlank()) {
                                    Switch(
                                        checked = state.enabled,
                                        onCheckedChange = viewModel::setSyncEnabled,
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = ReelColors.Ink,
                                            checkedTrackColor = ReelColors.Lamp
                                        )
                                    )
                                }
                            }

                            if (state.familyId.isBlank()) {
                                Text(
                                    text = "同 Wi-Fi 下手机、Pad 与掌灯 TV 自动同步「继续观看、追剧、影视源与首页板块」，零账号、纯本地。首次扫码或输入家庭码加入同一家庭组即可。",
                                    color = ReelColors.BodyText,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Button(
                                        onClick = viewModel::createFamilyGroup,
                                        colors = ButtonDefaults.buttonColors(containerColor = ReelColors.Lamp, contentColor = ReelColors.LampInk),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("创建家庭组", fontWeight = FontWeight.Bold)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            val opts = ScanOptions().apply {
                                                setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                                setPrompt("扫描其他设备上的掌灯家庭同步二维码")
                                                setBeepEnabled(false)
                                                setCaptureActivity(PortraitCaptureActivity::class.java)
                                                setOrientationLocked(false)
                                            }
                                            qrScanner.launch(opts)
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("扫码加入", color = ReelColors.Lamp)
                                    }
                                }
                                TextButton(onClick = { showManualJoinDialog = true }) {
                                    Text("手动输入家庭码与密钥加入", color = ReelColors.Dim, fontSize = 12.5.sp)
                                }
                            } else {
                                if (state.familyId.isNotBlank()) {
                                    FamilySyncStageHero(state = state)
                                }
                                if (qrBitmap != null) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(124.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(Color.White)
                                                .padding(8.dp)
                                        ) {
                                            Image(
                                                bitmap = qrBitmap.asImageBitmap(),
                                                contentDescription = "家庭同步二维码",
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        }
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text("其他设备扫码即可入组", color = ReelColors.Paper, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                            Text("家庭码：${state.familyId}", color = ReelColors.Lamp, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                            Text("密钥：${state.familySecret}", color = ReelColors.Dim, fontSize = 12.sp)
                                            Text(
                                                text = state.lastStatus.ifBlank { "入组后同 Wi-Fi 自动双向无感同步" },
                                                color = ReelColors.BodyText,
                                                fontSize = 12.sp,
                                                lineHeight = 17.sp
                                            )
                                        }
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    val btnSpin = if (state.isSyncing) {
                                        val inf = rememberInfiniteTransition(label = "sync_btn_spin")
                                        inf.animateFloat(
                                            initialValue = 0f,
                                            targetValue = 360f,
                                            animationSpec = infiniteRepeatable(tween(850, easing = LinearEasing), RepeatMode.Restart),
                                            label = "sync_btn_angle"
                                        ).value
                                    } else 0f
                                    Button(
                                        onClick = { viewModel.syncNow(overwriteSources = false) },
                                        enabled = !state.isSyncing,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (state.syncPhase == SyncPhase.SUCCESS) ReelColors.FastGreen else ReelColors.Lamp,
                                            contentColor = Color(0xFF16130F),
                                            disabledContainerColor = ReelColors.Lamp.copy(alpha = 0.65f),
                                            disabledContentColor = Color(0xFF16130F)
                                        ),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        AnimatedContent(
                                            targetState = state.syncPhase,
                                            transitionSpec = {
                                                (fadeIn(tween(140)) + scaleIn(initialScale = 0.86f)) togetherWith
                                                    (fadeOut(tween(100)) + scaleOut(targetScale = 0.90f))
                                            },
                                            label = "sync_btn_content"
                                        ) { phase ->
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                when (phase) {
                                                    SyncPhase.SYNCING, SyncPhase.RECEIVING -> Icon(
                                                        Icons.Default.Sync,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp).graphicsLayer { rotationZ = btnSpin }
                                                    )
                                                    SyncPhase.SUCCESS -> Icon(
                                                        Icons.Default.Check,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                    else -> Icon(
                                                        Icons.Default.Sync,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                                Text(
                                                    text = when (phase) {
                                                        SyncPhase.SYNCING -> if (state.syncOverwriteMode) "覆盖同步中…" else "同步中…"
                                                        SyncPhase.RECEIVING -> "接收同步中…"
                                                        SyncPhase.SUCCESS -> "已同步完成"
                                                        else -> "立即双向同步"
                                                    },
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            val opts = ScanOptions().apply {
                                                setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                                setPrompt("扫描加入其他家庭组")
                                                setBeepEnabled(false)
                                                setCaptureActivity(PortraitCaptureActivity::class.java)
                                                setOrientationLocked(false)
                                            }
                                            qrScanner.launch(opts)
                                        }
                                    ) {
                                        Text("扫其他组", color = ReelColors.Paper)
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    TextButton(
                                        enabled = !state.isSyncing,
                                        onClick = { showOverwriteConfirm = true }
                                    ) {
                                        Text(
                                            text = if (state.isSyncing && state.syncOverwriteMode) "正在覆盖全屋…" else "以本机源覆盖全屋",
                                            color = if (state.isSyncing) ReelColors.Lamp.copy(alpha = 0.55f) else ReelColors.Lamp,
                                            fontSize = 12.5.sp
                                        )
                                    }
                                    TextButton(
                                        enabled = !state.isSyncing,
                                        onClick = { showLeaveConfirm = true }
                                    ) {
                                        Text("退出家庭组", color = ReelColors.Dim, fontSize = 12.5.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                // 2. Group devices (current device pinned at top, followed by online & offline members)
                val onlineIds = state.trustedPeers.map { it.deviceId }.toSet()
                val selfPeer = if (state.familyId.isNotBlank() && state.deviceId.isNotBlank()) {
                    SyncPeer(
                        deviceId = state.deviceId,
                        deviceName = state.deviceName.ifBlank { "当前设备" },
                        deviceType = state.deviceType,
                        familyId = state.familyId,
                        host = state.localIp.ifBlank { "未连 Wi-Fi" },
                        port = state.serverPort
                    )
                } else null
                val remoteGroupPeers = state.knownFamilyPeers.ifEmpty { state.trustedPeers }
                val totalGroupCount = (if (selfPeer != null) 1 else 0) + remoteGroupPeers.size

                item {
                    Text(
                        text = "组内设备（$totalGroupCount）",
                        color = ReelColors.Dim,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                if (selfPeer == null && remoteGroupPeers.isEmpty()) {
                    item {
                        Surface(
                            color = ReelColors.Ink2,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "尚未加入家庭同步组。创建家庭组或扫码加入后，组内全部设备（含当前设备）将显示在此处。",
                                color = ReelColors.Dim,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }
                } else {
                    if (selfPeer != null) {
                        item(key = "self_${selfPeer.deviceId}") {
                            PeerRowCard(
                                peer = selfPeer,
                                trusted = true,
                                isSelf = true,
                                isOnline = true,
                                modifier = Modifier.animateItem().lamplitStaggeredEntrance(1)
                            )
                        }
                    }
                    items(remoteGroupPeers, key = { it.deviceId }) { peer ->
                        PeerRowCard(
                            peer = peer,
                            trusted = true,
                            isSelf = false,
                            isOnline = peer.deviceId in onlineIds,
                            transferStatus = state.peerTransferStates[peer.deviceId],
                            modifier = Modifier.animateItem()
                        )
                    }
                }

                if (state.nearbyPeers.isNotEmpty()) {
                    item {
                        Text(
                            text = "附近其他掌灯设备（未入同组：${state.nearbyPeers.size}）",
                            color = ReelColors.Dim,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    items(state.nearbyPeers, key = { "near_${it.deviceId}" }) { peer ->
                        val isInvited = peer.deviceId in invitedPeerIds
                        PeerRowCard(
                            peer = peer,
                            trusted = false,
                            isSelf = false,
                            isOnline = true,
                            isInvitedRecently = isInvited,
                            onInvite = if (state.familyId.isNotBlank()) {
                                {
                                    invitedPeerIds = invitedPeerIds + peer.deviceId
                                    viewModel.invitePeer(peer)
                                    scope.launch {
                                        kotlinx.coroutines.delay(4_500L)
                                        invitedPeerIds = invitedPeerIds - peer.deviceId
                                    }
                                }
                            } else null,
                            modifier = Modifier.animateItem()
                        )
                    }
                }

                // 3. Local JSON backup & restore
                } // end if (!backupOnly)
                if (backupOnly) {
                item {
                    Text(
                        text = "本地完整备份与防丢恢复",
                        color = ReelColors.Dim,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                item {
                    Surface(
                        color = ReelColors.Ink2,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, ReelColors.Line, RoundedCornerShape(14.dp))
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "将「继续观看、追剧、影视源配置与首页板块」打包导出为本地 JSON 文件；卸载重装或换新机时一键恢复，永不丢失。",
                                color = ReelColors.BodyText,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = {
                                        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.getDefault()).format(Date())
                                        exportDocLauncher.launch("zhangdeng-backup-$stamp.json")
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = ReelColors.Ink3, contentColor = ReelColors.Paper),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("导出备份", maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = { importDocLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("从文件恢复", color = ReelColors.Lamp, maxLines = 1)
                                }
                            }
                        }
                    }
                }
                } // end if (backupOnly)
            }
        }
    }

    if (showManualJoinDialog) {
        var fidInput by remember { mutableStateOf("") }
        var secInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showManualJoinDialog = false },
            containerColor = ReelColors.Ink2,
            title = { Text("输入家庭码加入", color = ReelColors.Paper, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = fidInput,
                        onValueChange = { fidInput = it },
                        label = { Text("6 位家庭码") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = secInput,
                        onValueChange = { secInput = it },
                        label = { Text("家庭密钥") },
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.joinManual(fidInput, secInput)
                        showManualJoinDialog = false
                    }
                ) { Text("加入", color = ReelColors.Lamp, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showManualJoinDialog = false }) {
                    Text("取消", color = ReelColors.Dim)
                }
            }
        )
    }

    if (showOverwriteConfirm) {
        AlertDialog(
            onDismissRequest = { showOverwriteConfirm = false },
            containerColor = ReelColors.Ink2,
            title = { Text("以本机源覆盖全屋？", color = ReelColors.Paper, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "将使用本机当前的全部影视源配置，覆盖替换同组内所有在线 Pad 与 TV 的影视源（继续观看与追剧仍按合并保留，不会丢失）。",
                    color = ReelColors.BodyText,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showOverwriteConfirm = false
                        viewModel.syncNow(overwriteSources = true)
                    }
                ) { Text("确认覆盖", color = ReelColors.Lamp, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showOverwriteConfirm = false }) {
                    Text("取消", color = ReelColors.Dim)
                }
            }
        )
    }

    if (showLeaveConfirm) {
        AlertDialog(
            onDismissRequest = { showLeaveConfirm = false },
            containerColor = ReelColors.Ink2,
            title = { Text("退出家庭同步组？", color = ReelColors.Paper, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "退出后本机本地数据全部保留，但不再与其他设备自动同步。",
                    color = ReelColors.BodyText,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLeaveConfirm = false
                        viewModel.leaveFamily()
                    }
                ) { Text("确认退出", color = ReelColors.Lamp, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showLeaveConfirm = false }) {
                    Text("取消", color = ReelColors.Dim)
                }
            }
        )
    }
}

@Composable
private fun PeerRowCard(
    peer: SyncPeer,
    trusted: Boolean,
    isSelf: Boolean = false,
    isOnline: Boolean = true,
    transferStatus: PeerTransferStatus? = null,
    isInvitedRecently: Boolean = false,
    onInvite: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val icon = when (peer.deviceType) {
        SyncDeviceType.TV -> Icons.Default.Tv
        SyncDeviceType.TABLET -> Icons.Default.TabletAndroid
        SyncDeviceType.PHONE -> Icons.Default.PhoneAndroid
    }
    val isTransferring = transferStatus == PeerTransferStatus.TRANSFERRING
    val isDone = transferStatus == PeerTransferStatus.DONE
    val isFailed = transferStatus == PeerTransferStatus.FAILED

    val statusDotColor = if (isOnline) Color(0xFF4CAF50) else ReelColors.Faint
    val statusTextColor = if (isOnline) Color(0xFF9CC49A) else ReelColors.Dim
    val addressText = if (peer.port > 0 && peer.host.contains(".")) "${peer.host}:${peer.port}" else peer.host

    val borderColor by animateColorAsState(
        targetValue = when {
            isTransferring -> ReelColors.Lamp.copy(alpha = 0.85f)
            isDone -> ReelColors.FastGreen.copy(alpha = 0.72f)
            isFailed -> ReelColors.LiveRed.copy(alpha = 0.65f)
            else -> Color.Transparent
        },
        animationSpec = tween(220),
        label = "peer_card_border"
    )

    val dotPulseScale = if (isOnline) {
        val inf = rememberInfiniteTransition(label = "peer_dot_pulse_${peer.deviceId}")
        inf.animateFloat(
            initialValue = 0.86f,
            targetValue = 1.22f,
            animationSpec = infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Reverse),
            label = "peer_dot_scale"
        ).value
    } else 1f

    val sheenProgress = if (isTransferring) {
        val inf = rememberInfiniteTransition(label = "peer_sheen_${peer.deviceId}")
        inf.animateFloat(
            initialValue = -0.3f,
            targetValue = 1.3f,
            animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart),
            label = "peer_sheen_t"
        ).value
    } else -1f

    val miniSpin = if (isTransferring) {
        val inf = rememberInfiniteTransition(label = "peer_spin_${peer.deviceId}")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(800, easing = LinearEasing), RepeatMode.Restart),
            label = "peer_spin_angle"
        ).value
    } else 0f

    Surface(
        color = ReelColors.Ink2,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(1.2.dp, borderColor, RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .drawWithContent {
                drawContent()
                if (isTransferring && sheenProgress >= -0.3f) {
                    val centerX = size.width * sheenProgress
                    val bandW = size.width * 0.36f
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(Color.Transparent, ReelColors.Lamp.copy(alpha = 0.16f), Color.Transparent),
                            start = Offset(centerX - bandW / 2f, 0f),
                            end = Offset(centerX + bandW / 2f, size.height)
                        )
                    )
                }
            }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = when {
                    isDone -> ReelColors.FastGreen
                    isTransferring -> ReelColors.Lamp
                    trusted && isOnline -> ReelColors.Lamp
                    else -> ReelColors.Dim
                }
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = peer.deviceName,
                        color = if (isOnline) ReelColors.Paper else ReelColors.Dim,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .graphicsLayer {
                                    scaleX = dotPulseScale
                                    scaleY = dotPulseScale
                                }
                                .clip(CircleShape)
                                .background(statusDotColor)
                        )
                        Text(
                            text = if (isOnline) "在线" else "离线",
                            color = statusTextColor,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
                Text(addressText, color = ReelColors.Dim, fontSize = 12.sp)
            }
            if (onInvite != null) {
                Button(
                    onClick = onInvite,
                    enabled = !isInvitedRecently,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ReelColors.Lamp,
                        contentColor = ReelColors.LampInk,
                        disabledContainerColor = ReelColors.Lamp.copy(alpha = 0.25f),
                        disabledContentColor = ReelColors.Lamp
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    AnimatedContent(
                        targetState = isInvitedRecently,
                        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
                        label = "invite_btn_state"
                    ) { invited ->
                        Text(
                            text = if (invited) "已发邀请…" else "邀请入组",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            } else {
                AnimatedContent(
                    targetState = transferStatus,
                    transitionSpec = {
                        (fadeIn(tween(150)) + scaleIn(initialScale = 0.8f)) togetherWith
                            (fadeOut(tween(100)) + scaleOut(targetScale = 0.85f))
                    },
                    label = "peer_transfer_badge"
                ) { st ->
                    when (st) {
                        PeerTransferStatus.TRANSFERRING -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Default.Sync,
                                contentDescription = null,
                                tint = ReelColors.Lamp,
                                modifier = Modifier.size(14.dp).graphicsLayer { rotationZ = miniSpin }
                            )
                            Text("传输中", color = ReelColors.Lamp, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                        PeerTransferStatus.DONE -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = null,
                                tint = ReelColors.FastGreen,
                                modifier = Modifier.size(14.dp)
                            )
                            Text("已同步", color = ReelColors.FastGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                        PeerTransferStatus.FAILED -> Text("未连通", color = ReelColors.LiveRed, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        else -> Text(
                            text = when {
                                isSelf -> "当前设备"
                                trusted -> "已入组"
                                else -> "未配对"
                            },
                            color = when {
                                isSelf -> ReelColors.Lamp
                                trusted && isOnline -> Color(0xFF9CC49A)
                                else -> ReelColors.Dim
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

private fun generateQrBitmap(content: String, sizePx: Int): Bitmap? = runCatching {
    val hints = mapOf(
        EncodeHintType.CHARACTER_SET to "UTF-8",
        EncodeHintType.MARGIN to 1
    )
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
    for (x in 0 until sizePx) {
        for (y in 0 until sizePx) {
            bmp.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
    }
    bmp
}.getOrNull()
