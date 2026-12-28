package com.reel.tv.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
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
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PriorityHigh
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.TabletAndroid
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reel.core.data.sync.LanSyncUiState
import com.reel.core.data.sync.PeerTransferStatus
import com.reel.core.data.sync.SyncBannerEvent
import com.reel.core.data.sync.SyncDeviceType
import com.reel.core.data.sync.SyncPhase
import com.reel.core.designsystem.theme.ReelColors

private val TvCinemaEase = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/**
 * 10-foot cinema sync visualizer for TV Settings -> Family Sync.
 * Hardware-adaptive:
 * - Flagship / Standard TVs: 60fps Canvas golden photon bridge + staggered ripples + spring shockwave ring
 * - LOW_RAM_STB / API < 26: crisp lightweight fade + solid badge/track transitions (zero heavy redraws)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvFamilySyncVisualCard(
    syncState: LanSyncUiState,
    useLiteTvAnim: Boolean,
    modifier: Modifier = Modifier
) {
    val isActive = syncState.syncPhase == SyncPhase.SYNCING || syncState.syncPhase == SyncPhase.RECEIVING
    val isSuccess = syncState.syncPhase == SyncPhase.SUCCESS
    val isError = syncState.syncPhase == SyncPhase.ERROR

    val borderColor by animateColorAsState(
        targetValue = when (syncState.syncPhase) {
            SyncPhase.SYNCING, SyncPhase.RECEIVING -> ReelColors.Lamp.copy(alpha = 0.80f)
            SyncPhase.SUCCESS -> ReelColors.FastGreen.copy(alpha = 0.85f)
            SyncPhase.ERROR -> ReelColors.LiveRed.copy(alpha = 0.75f)
            SyncPhase.IDLE -> ReelColors.Line
        },
        animationSpec = tween(if (useLiteTvAnim) 0 else 260, easing = TvCinemaEase),
        label = "tv_sync_border"
    )

    val beamT = if (isActive && !useLiteTvAnim) {
        val inf = rememberInfiniteTransition(label = "tv_sync_beam")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Restart),
            label = "tv_sync_beam_t"
        ).value
    } else 0f

    val spinDeg = if (isActive && !useLiteTvAnim) {
        val inf = rememberInfiniteTransition(label = "tv_sync_spin")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(920, easing = LinearEasing), RepeatMode.Restart),
            label = "tv_sync_spin_deg"
        ).value
    } else 0f

    val rippleT = if (isActive && !useLiteTvAnim) {
        val inf = rememberInfiniteTransition(label = "tv_sync_ripple")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart),
            label = "tv_sync_ripple_t"
        ).value
    } else 0f

    val successWave = remember { Animatable(0f) }
    LaunchedEffect(syncState.syncPhase) {
        if (syncState.syncPhase == SyncPhase.SUCCESS && !useLiteTvAnim) {
            successWave.snapTo(0f)
            successWave.animateTo(1f, tween(560, easing = TvCinemaEase))
        } else {
            successWave.snapTo(0f)
        }
    }

    val onlinePeers = syncState.trustedPeers
    val allPeers = syncState.knownFamilyPeers.ifEmpty { onlinePeers }
    val onlineIds = onlinePeers.map { it.deviceId }.toSet()

    val headline = when (syncState.syncPhase) {
        SyncPhase.SYNCING -> if (syncState.syncOverwriteMode) "正在覆盖同步全屋影视源…" else "正在与家庭设备双向传输…"
        SyncPhase.RECEIVING -> if (syncState.syncOverwriteMode) "正在接收覆盖同步的影视源…" else "正在接收来自手机 / Pad 的更新…"
        SyncPhase.SUCCESS -> syncState.lastStatus.ifBlank { "多端已对齐完成" }
        SyncPhase.ERROR -> syncState.lastStatus.ifBlank { "同步未完成，请检查同一 Wi-Fi" }
        SyncPhase.IDLE -> if (onlinePeers.isNotEmpty()) "已连通 ${onlinePeers.size} 台同组设备 · 随时同步" else "等待手机 / Pad 在同一 Wi-Fi 下上线"
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.verticalGradient(
                    0f to Color(0xFF251E15),
                    1f to ReelColors.Ink2
                )
            )
            .border(1.5.dp, borderColor, RoundedCornerShape(14.dp))
            .padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(74.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TvSyncEndpointNode(
                icon = Icons.Outlined.Tv,
                label = "本机电视",
                highlighted = true,
                isSuccess = isSuccess,
                rippleActive = isActive && !useLiteTvAnim && syncState.syncPhase == SyncPhase.SYNCING,
                rippleT = rippleT
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(70.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val y = size.height / 2f
                    val startX = 14.dp.toPx()
                    val endX = size.width - 14.dp.toPx()
                    val span = (endX - startX).coerceAtLeast(1f)

                    drawLine(
                        color = when {
                            isSuccess -> ReelColors.FastGreen.copy(alpha = 0.72f)
                            isError -> ReelColors.LiveRed.copy(alpha = 0.50f)
                            isActive && useLiteTvAnim -> ReelColors.Lamp.copy(alpha = 0.80f)
                            else -> ReelColors.Paper.copy(alpha = 0.16f)
                        },
                        start = Offset(startX, y),
                        end = Offset(endX, y),
                        strokeWidth = if (isSuccess || (isActive && useLiteTvAnim)) 4.dp.toPx() else 2.5.dp.toPx(),
                        cap = StrokeCap.Round
                    )

                    if (isActive && !useLiteTvAnim) {
                        if (syncState.syncPhase == SyncPhase.SYNCING) {
                            val headX = startX + span * beamT
                            val tailX = (headX - span * 0.42f).coerceAtLeast(startX)
                            drawLine(
                                brush = Brush.horizontalGradient(
                                    0f to Color.Transparent,
                                    1f to ReelColors.Lamp,
                                    startX = tailX,
                                    endX = headX
                                ),
                                start = Offset(tailX, y),
                                end = Offset(headX, y),
                                strokeWidth = if (syncState.syncOverwriteMode) 5.5.dp.toPx() else 3.8.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                            repeat(3) { idx ->
                                val t = (beamT + idx * 0.33f) % 1f
                                val px = startX + span * t
                                val alpha = kotlin.math.sin(t * Math.PI).toFloat().coerceIn(0f, 1f)
                                drawCircle(
                                    color = Color(0xFFF7DAA8).copy(alpha = alpha * 0.95f),
                                    radius = (if (syncState.syncOverwriteMode) 5.5f else 4.2f).dp.toPx(),
                                    center = Offset(px, y)
                                )
                            }
                        }
                        if (syncState.syncPhase == SyncPhase.RECEIVING || !syncState.syncOverwriteMode) {
                            val revT = 1f - beamT
                            val headX = startX + span * revT
                            val tailX = (headX + span * 0.42f).coerceAtMost(endX)
                            drawLine(
                                brush = Brush.horizontalGradient(
                                    0f to Color(0xFFF7DAA8).copy(alpha = if (syncState.syncPhase == SyncPhase.RECEIVING) 1f else 0.72f),
                                    1f to Color.Transparent,
                                    startX = headX,
                                    endX = tailX
                                ),
                                start = Offset(headX, y),
                                end = Offset(tailX, y),
                                strokeWidth = if (syncState.syncPhase == SyncPhase.RECEIVING) 5.dp.toPx() else 2.8.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                            repeat(3) { idx ->
                                val t = 1f - ((beamT + idx * 0.33f) % 1f)
                                val px = startX + span * t
                                val alpha = kotlin.math.sin(t * Math.PI).toFloat().coerceIn(0f, 1f)
                                drawCircle(
                                    color = ReelColors.Lamp.copy(alpha = alpha * 0.9f),
                                    radius = 4.dp.toPx(),
                                    center = Offset(px, y)
                                )
                            }
                        }
                    }

                    if (isSuccess && !useLiteTvAnim && successWave.value in 0.01f..0.99f) {
                        drawCircle(
                            color = ReelColors.FastGreen.copy(alpha = (1f - successWave.value) * 0.75f),
                            radius = 22.dp.toPx() + successWave.value * 34.dp.toPx(),
                            center = Offset(size.width / 2f, y),
                            style = Stroke(width = (3.5f * (1f - successWave.value) + 1f).dp.toPx())
                        )
                    }
                }

                val badgeBg by animateColorAsState(
                    targetValue = when (syncState.syncPhase) {
                        SyncPhase.SYNCING, SyncPhase.RECEIVING -> ReelColors.Lamp
                        SyncPhase.SUCCESS -> ReelColors.FastGreen
                        SyncPhase.ERROR -> ReelColors.LiveRed
                        SyncPhase.IDLE -> ReelColors.Ink3
                    },
                    animationSpec = tween(if (useLiteTvAnim) 0 else 220),
                    label = "tv_sync_badge_bg"
                )
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(badgeBg)
                        .border(1.5.dp, Color.White.copy(alpha = 0.25f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    AnimatedContent(
                        targetState = syncState.syncPhase,
                        transitionSpec = {
                            if (useLiteTvAnim) fadeIn(tween(80)) togetherWith fadeOut(tween(80))
                            else (fadeIn(tween(150)) + scaleIn(initialScale = 0.75f)) togetherWith (fadeOut(tween(100)) + scaleOut(targetScale = 0.85f))
                        },
                        label = "tv_sync_badge_icon"
                    ) { phase ->
                        when (phase) {
                            SyncPhase.SYNCING, SyncPhase.RECEIVING -> Icon(
                                Icons.Outlined.Sync,
                                contentDescription = null,
                                tint = Color(0xFF16130F),
                                modifier = Modifier.size(24.dp).graphicsLayer { rotationZ = spinDeg }
                            )
                            SyncPhase.SUCCESS -> Icon(Icons.Outlined.Check, contentDescription = null, tint = Color(0xFF16130F), modifier = Modifier.size(24.dp))
                            SyncPhase.ERROR -> Icon(Icons.Outlined.PriorityHigh, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                            SyncPhase.IDLE -> Icon(Icons.Outlined.Link, contentDescription = null, tint = ReelColors.Lamp, modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }

            TvSyncEndpointNode(
                icon = Icons.Outlined.Devices,
                label = if (onlinePeers.isNotEmpty()) "在线 ${onlinePeers.size} 台" else "待上线",
                highlighted = isActive || isSuccess || onlinePeers.isNotEmpty(),
                isSuccess = isSuccess,
                rippleActive = isActive && !useLiteTvAnim && (syncState.syncPhase == SyncPhase.RECEIVING || !syncState.syncOverwriteMode),
                rippleT = (rippleT + 0.5f) % 1f
            )
        }

        Text(
            text = headline,
            color = when (syncState.syncPhase) {
                SyncPhase.SYNCING, SyncPhase.RECEIVING -> ReelColors.Lamp
                SyncPhase.SUCCESS -> ReelColors.FastGreen
                SyncPhase.ERROR -> ReelColors.LiveRed
                SyncPhase.IDLE -> ReelColors.Paper
            },
            fontFamily = TvSerifFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 20.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )

        if (allPeers.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                allPeers.forEach { peer ->
                    val isOnline = peer.deviceId in onlineIds
                    val ts = syncState.peerTransferStates[peer.deviceId]
                    val chipBorder = when (ts) {
                        PeerTransferStatus.TRANSFERRING -> ReelColors.Lamp
                        PeerTransferStatus.DONE -> ReelColors.FastGreen
                        PeerTransferStatus.FAILED -> ReelColors.LiveRed
                        else -> if (isOnline) ReelColors.Lamp.copy(alpha = 0.35f) else ReelColors.Line
                    }
                    val devIcon = when (peer.deviceType) {
                        SyncDeviceType.TV -> Icons.Outlined.Tv
                        SyncDeviceType.TABLET -> Icons.Outlined.TabletAndroid
                        SyncDeviceType.PHONE -> Icons.Outlined.PhoneAndroid
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(ReelColors.Ink3)
                            .border(1.2.dp, chipBorder, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (isOnline) Color(0xFF4CAF50) else ReelColors.Faint)
                        )
                        Icon(
                            devIcon,
                            contentDescription = null,
                            tint = if (isOnline) ReelColors.Paper else ReelColors.Dim,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = peer.deviceName,
                            color = if (isOnline) ReelColors.Paper else ReelColors.Dim,
                            fontFamily = TvFontFamily,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        when (ts) {
                            PeerTransferStatus.TRANSFERRING -> Text("传输中", color = ReelColors.Lamp, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            PeerTransferStatus.DONE -> Text("✓ 已同步", color = ReelColors.FastGreen, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            PeerTransferStatus.FAILED -> Text("未连通", color = ReelColors.LiveRed, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            else -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvSyncEndpointNode(
    icon: ImageVector,
    label: String,
    highlighted: Boolean,
    isSuccess: Boolean,
    rippleActive: Boolean,
    rippleT: Float
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(modifier = Modifier.size(56.dp), contentAlignment = Alignment.Center) {
            if (rippleActive) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val c = Offset(size.width / 2f, size.height / 2f)
                    listOf(rippleT, (rippleT + 0.5f) % 1f).forEach { t ->
                        drawCircle(
                            color = ReelColors.Lamp.copy(alpha = (1f - t) * 0.45f),
                            radius = 20.dp.toPx() + t * 18.dp.toPx(),
                            center = c,
                            style = Stroke(width = 2.dp.toPx())
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            isSuccess -> ReelColors.FastGreen.copy(alpha = 0.20f)
                            highlighted -> ReelColors.Lamp.copy(alpha = 0.18f)
                            else -> ReelColors.Ink3
                        }
                    )
                    .border(
                        1.5.dp,
                        when {
                            isSuccess -> ReelColors.FastGreen.copy(alpha = 0.72f)
                            highlighted -> ReelColors.Lamp.copy(alpha = 0.62f)
                            else -> ReelColors.Line
                        },
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = when {
                        isSuccess -> ReelColors.FastGreen
                        highlighted -> ReelColors.Lamp
                        else -> ReelColors.Dim
                    },
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        Text(
            text = label,
            color = if (highlighted) ReelColors.Paper else ReelColors.Dim,
            fontFamily = TvFontFamily,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

/**
 * Living-room floating frosted sync banner shown at top-center (outside Live & VOD player)
 * when Phone/Pad pushes or syncs sources to the TV.
 */
@Composable
fun TvGlobalSyncBanner(
    event: SyncBannerEvent?,
    useLiteTvAnim: Boolean,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = event != null,
        enter = if (useLiteTvAnim) fadeIn(tween(120)) else (slideInVertically(tween(260, easing = TvCinemaEase)) { -it - 24 } + fadeIn(tween(200))),
        exit = if (useLiteTvAnim) fadeOut(tween(100)) else (slideOutVertically(tween(200)) { -it - 24 } + fadeOut(tween(160))),
        modifier = modifier.padding(top = TvOverscanPadding.Vertical, start = 48.dp, end = 48.dp)
    ) {
        val ev = event ?: return@AnimatedVisibility
        val isActive = ev.phase == SyncPhase.SYNCING || ev.phase == SyncPhase.RECEIVING
        val accent = when (ev.phase) {
            SyncPhase.SYNCING, SyncPhase.RECEIVING -> ReelColors.Lamp
            SyncPhase.SUCCESS -> ReelColors.FastGreen
            SyncPhase.ERROR -> ReelColors.LiveRed
            SyncPhase.IDLE -> ReelColors.Lamp
        }
        val spin = if (isActive && !useLiteTvAnim) {
            val inf = rememberInfiniteTransition(label = "tv_global_sync_spin")
            inf.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
                label = "tv_global_sync_deg"
            ).value
        } else 0f

        Row(
            modifier = Modifier
                .widthIn(max = 720.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xF01C1813))
                .border(1.5.dp, accent.copy(alpha = 0.72f), RoundedCornerShape(14.dp))
                .padding(horizontal = 22.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.20f)),
                contentAlignment = Alignment.Center
            ) {
                when (ev.phase) {
                    SyncPhase.SYNCING, SyncPhase.RECEIVING -> Icon(
                        Icons.Outlined.Sync,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = spin }
                    )
                    SyncPhase.SUCCESS -> Icon(Icons.Outlined.Check, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
                    else -> Icon(Icons.Outlined.PriorityHigh, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = ev.title,
                    color = ReelColors.Paper,
                    fontFamily = TvFontFamily,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (ev.subtitle.isNotBlank()) {
                    Text(
                        text = ev.subtitle,
                        color = ReelColors.Dim,
                        fontFamily = TvFontFamily,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
