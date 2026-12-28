package com.reel.phone.ui.me

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reel.core.data.sync.LanSyncUiState
import com.reel.core.data.sync.SyncBannerEvent
import com.reel.core.data.sync.SyncDeviceType
import com.reel.core.data.sync.SyncPhase
import com.reel.core.designsystem.theme.ReelColors
import com.reel.phone.ui.motion.LamplitMotion

/**
 * Cinema-grade projection-beam sync visualizer for the Phone/Pad Family Sync page.
 * Renders a living golden photon bridge between the local device and household peers:
 * - IDLE: calm warm amber connection track
 * - SYNCING (bidirectional): dual opposing amber photon streams + breathing radar ripples
 * - SYNCING (overwrite): high-contrast golden directional wave sweeping left -> right
 * - RECEIVING: golden directional wave flowing right -> left into the local device
 * - SUCCESS: sage-green completed light bridge + expanding confirmation shockwave ring + haptic tick
 * - ERROR: subtle damped horizontal shake + coral glow
 */
@Composable
fun FamilySyncStageHero(
    state: LanSyncUiState,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val isActive = state.syncPhase == SyncPhase.SYNCING || state.syncPhase == SyncPhase.RECEIVING
    val isSuccess = state.syncPhase == SyncPhase.SUCCESS
    val isError = state.syncPhase == SyncPhase.ERROR

    val borderColor by animateColorAsState(
        targetValue = when (state.syncPhase) {
            SyncPhase.SYNCING, SyncPhase.RECEIVING -> ReelColors.Lamp.copy(alpha = 0.72f)
            SyncPhase.SUCCESS -> ReelColors.FastGreen.copy(alpha = 0.80f)
            SyncPhase.ERROR -> ReelColors.LiveRed.copy(alpha = 0.72f)
            SyncPhase.IDLE -> ReelColors.Line
        },
        animationSpec = tween(260, easing = LamplitMotion.CinemaEasing),
        label = "sync_stage_border"
    )

    val beamProgress = if (isActive) {
        val inf = rememberInfiniteTransition(label = "sync_beam_flow")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1250, easing = LinearEasing), RepeatMode.Restart),
            label = "sync_beam_t"
        ).value
    } else {
        0f
    }

    val iconSpin = if (isActive) {
        val inf = rememberInfiniteTransition(label = "sync_center_spin")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
            label = "sync_center_angle"
        ).value
    } else {
        0f
    }

    val rippleProgress = if (isActive) {
        val inf = rememberInfiniteTransition(label = "sync_node_ripple")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart),
            label = "sync_ripple_t"
        ).value
    } else {
        0f
    }

    val successWave = remember { Animatable(0f) }
    val shakeOffset = remember { Animatable(0f) }
    LaunchedEffect(state.syncPhase) {
        when (state.syncPhase) {
            SyncPhase.SUCCESS -> {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                successWave.snapTo(0f)
                successWave.animateTo(1f, tween(560, easing = LamplitMotion.CinemaEasing))
            }
            SyncPhase.ERROR -> {
                shakeOffset.snapTo(0f)
                listOf(-12f, 12f, -8f, 8f, -4f, 0f).forEach { target ->
                    shakeOffset.animateTo(target, tween(45))
                }
            }
            else -> successWave.snapTo(0f)
        }
    }

    val peerCount = state.trustedPeers.size
    val remoteIcon = if (peerCount == 1) {
        when (state.trustedPeers.first().deviceType) {
            SyncDeviceType.TV -> Icons.Default.Tv
            SyncDeviceType.TABLET -> Icons.Default.TabletAndroid
            SyncDeviceType.PHONE -> Icons.Default.PhoneAndroid
        }
    } else {
        Icons.Default.Devices
    }
    val selfIcon = when (state.deviceType) {
        SyncDeviceType.TV -> Icons.Default.Tv
        SyncDeviceType.TABLET -> Icons.Default.TabletAndroid
        SyncDeviceType.PHONE -> Icons.Default.PhoneAndroid
    }

    val stageHeadline = when (state.syncPhase) {
        SyncPhase.SYNCING -> if (state.syncOverwriteMode) "正在覆盖同步全屋影视源" else "正在与家庭设备双向传输"
        SyncPhase.RECEIVING -> if (state.syncOverwriteMode) "正在接收覆盖同步的影视源" else "正在接收家庭设备更新"
        SyncPhase.SUCCESS -> "多端已对齐完成"
        SyncPhase.ERROR -> "同步未完成"
        SyncPhase.IDLE -> if (peerCount > 0) "已连通 $peerCount 台同组设备 · 就绪" else "等待同 Wi-Fi 家庭设备上线"
    }

    val stageBg = Brush.verticalGradient(
        0f to Color(0xFF241D15),
        1f to ReelColors.Ink2
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer { translationX = shakeOffset.value }
            .clip(RoundedCornerShape(16.dp))
            .background(stageBg)
            .border(1.2.dp, borderColor, RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Link diagram
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(62.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Local device medallion
                SyncEndpointNode(
                    icon = selfIcon,
                    label = "本机",
                    highlighted = isActive || isSuccess,
                    isSuccess = isSuccess,
                    rippleActive = isActive && state.syncPhase == SyncPhase.SYNCING,
                    rippleT = rippleProgress
                )

                // Golden photon beam track
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(58.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val y = size.height / 2f
                        val startX = 6.dp.toPx()
                        val endX = size.width - 6.dp.toPx()
                        val span = (endX - startX).coerceAtLeast(1f)

                        // Subtle base rail
                        drawLine(
                            color = when {
                                isSuccess -> ReelColors.FastGreen.copy(alpha = 0.65f)
                                isError -> ReelColors.LiveRed.copy(alpha = 0.45f)
                                else -> ReelColors.Paper.copy(alpha = 0.14f)
                            },
                            start = Offset(startX, y),
                            end = Offset(endX, y),
                            strokeWidth = if (isSuccess) 3.dp.toPx() else 2.dp.toPx(),
                            cap = StrokeCap.Round
                        )

                        if (isActive) {
                            // Forward golden comet stream (left -> right)
                            if (state.syncPhase == SyncPhase.SYNCING) {
                                val headX = startX + span * beamProgress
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
                                    strokeWidth = if (state.syncOverwriteMode) 4.5.dp.toPx() else 3.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                                repeat(3) { idx ->
                                    val t = (beamProgress + idx * 0.33f) % 1f
                                    val px = startX + span * t
                                    val alpha = kotlin.math.sin(t * Math.PI).toFloat().coerceIn(0f, 1f)
                                    drawCircle(
                                        color = Color(0xFFF7DAA8).copy(alpha = alpha * 0.95f),
                                        radius = (if (state.syncOverwriteMode) 4.5f else 3.5f).dp.toPx(),
                                        center = Offset(px, y)
                                    )
                                }
                            }
                            // Reverse photon stream (right -> left) for bidirectional or incoming
                            if (state.syncPhase == SyncPhase.RECEIVING || !state.syncOverwriteMode) {
                                val revT = 1f - beamProgress
                                val headX = startX + span * revT
                                val tailX = (headX + span * 0.38f).coerceAtMost(endX)
                                drawLine(
                                    brush = Brush.horizontalGradient(
                                        0f to Color(0xFFF7DAA8).copy(alpha = if (state.syncPhase == SyncPhase.RECEIVING) 1f else 0.72f),
                                        1f to Color.Transparent,
                                        startX = headX,
                                        endX = tailX
                                    ),
                                    start = Offset(headX, y - 0.5.dp.toPx()),
                                    end = Offset(tailX, y - 0.5.dp.toPx()),
                                    strokeWidth = if (state.syncPhase == SyncPhase.RECEIVING) 4.dp.toPx() else 2.2.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                                repeat(2) { idx ->
                                    val t = 1f - ((beamProgress + idx * 0.48f) % 1f)
                                    val px = startX + span * t
                                    val alpha = kotlin.math.sin(t * Math.PI).toFloat().coerceIn(0f, 1f)
                                    drawCircle(
                                        color = ReelColors.Lamp.copy(alpha = alpha * 0.85f),
                                        radius = 3.dp.toPx(),
                                        center = Offset(px, y)
                                    )
                                }
                            }
                        }

                        if (isSuccess && successWave.value in 0.01f..0.99f) {
                            val r = 17.dp.toPx() + successWave.value * 26.dp.toPx()
                            drawCircle(
                                color = ReelColors.FastGreen.copy(alpha = (1f - successWave.value) * 0.72f),
                                radius = r,
                                center = Offset(size.width / 2f, y),
                                style = Stroke(width = (3f * (1f - successWave.value) + 0.8f).dp.toPx())
                            )
                        }
                    }

                    // Center status medallion
                    val badgeBg by animateColorAsState(
                        targetValue = when (state.syncPhase) {
                            SyncPhase.SYNCING, SyncPhase.RECEIVING -> ReelColors.Lamp
                            SyncPhase.SUCCESS -> ReelColors.FastGreen
                            SyncPhase.ERROR -> ReelColors.LiveRed
                            SyncPhase.IDLE -> ReelColors.Ink3
                        },
                        animationSpec = tween(220),
                        label = "sync_center_bg"
                    )
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(badgeBg)
                            .border(
                                1.5.dp,
                                if (state.syncPhase == SyncPhase.IDLE) ReelColors.Lamp.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.25f),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        AnimatedContent(
                            targetState = state.syncPhase,
                            transitionSpec = {
                                (fadeIn(tween(150)) + scaleIn(initialScale = 0.72f, animationSpec = LamplitMotion.TactileSpring)) togetherWith
                                    (fadeOut(tween(110)) + scaleOut(targetScale = 0.82f))
                            },
                            label = "sync_center_glyph"
                        ) { phase ->
                            when (phase) {
                                SyncPhase.SYNCING, SyncPhase.RECEIVING -> Icon(
                                    Icons.Default.Sync,
                                    contentDescription = null,
                                    tint = Color(0xFF16130F),
                                    modifier = Modifier
                                        .size(19.dp)
                                        .graphicsLayer { rotationZ = iconSpin }
                                )
                                SyncPhase.SUCCESS -> Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    tint = Color(0xFF16130F),
                                    modifier = Modifier.size(19.dp)
                                )
                                SyncPhase.ERROR -> Icon(
                                    Icons.Default.PriorityHigh,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                                SyncPhase.IDLE -> Icon(
                                    Icons.Default.Link,
                                    contentDescription = null,
                                    tint = ReelColors.Lamp,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                // Remote household device medallion
                SyncEndpointNode(
                    icon = remoteIcon,
                    label = if (peerCount > 0) "家庭 $peerCount 台" else "待上线",
                    highlighted = isActive || isSuccess || peerCount > 0,
                    isSuccess = isSuccess,
                    rippleActive = isActive && (state.syncPhase == SyncPhase.RECEIVING || !state.syncOverwriteMode),
                    rippleT = (rippleProgress + 0.5f) % 1f
                )
            }

            // Headline + subtle summary pills
            AnimatedContent(
                targetState = Triple(state.syncPhase, stageHeadline, state.lastSyncSummary),
                transitionSpec = {
                    (fadeIn(tween(190, easing = LamplitMotion.CinemaEasing)) + slideInVertically(tween(190)) { it / 3 }) togetherWith
                        (fadeOut(tween(120)) + slideOutVertically(tween(120)) { -it / 3 })
                },
                label = "sync_stage_copy"
            ) { (phase, headline, summary) ->
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = headline,
                        color = when (phase) {
                            SyncPhase.SYNCING, SyncPhase.RECEIVING -> ReelColors.Lamp
                            SyncPhase.SUCCESS -> ReelColors.FastGreen
                            SyncPhase.ERROR -> ReelColors.LiveRed
                            SyncPhase.IDLE -> ReelColors.BodyText
                        },
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (phase == SyncPhase.SUCCESS && summary != null && summary.totalChanges > 0) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (summary.sourcesAddedOrUpdated > 0) SyncStatChip("影视源 +${summary.sourcesAddedOrUpdated}")
                            if (summary.watchlistAddedOrUpdated > 0) SyncStatChip("追剧 +${summary.watchlistAddedOrUpdated}")
                            if (summary.historiesAddedOrUpdated > 0) SyncStatChip("进度 +${summary.historiesAddedOrUpdated}")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncEndpointNode(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    highlighted: Boolean,
    isSuccess: Boolean,
    rippleActive: Boolean,
    rippleT: Float
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) {
            if (rippleActive) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val c = Offset(size.width / 2f, size.height / 2f)
                    listOf(rippleT, (rippleT + 0.5f) % 1f).forEach { t ->
                        val r = 16.dp.toPx() + t * 14.dp.toPx()
                        drawCircle(
                            color = ReelColors.Lamp.copy(alpha = (1f - t) * 0.48f),
                            radius = r,
                            center = c,
                            style = Stroke(width = 1.6.dp.toPx())
                        )
                    }
                }
            }
            val bg = when {
                isSuccess -> ReelColors.FastGreen.copy(alpha = 0.18f)
                highlighted -> ReelColors.Lamp.copy(alpha = 0.16f)
                else -> ReelColors.Ink3
            }
            val border = when {
                isSuccess -> ReelColors.FastGreen.copy(alpha = 0.65f)
                highlighted -> ReelColors.Lamp.copy(alpha = 0.55f)
                else -> ReelColors.Line
            }
            val tint = when {
                isSuccess -> ReelColors.FastGreen
                highlighted -> ReelColors.Lamp
                else -> ReelColors.Dim
            }
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(bg)
                    .border(1.2.dp, border, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(19.dp))
            }
        }
        Text(
            text = label,
            color = if (highlighted) ReelColors.Paper else ReelColors.Dim,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun SyncStatChip(text: String) {
    Surface(
        color = ReelColors.FastGreen.copy(alpha = 0.14f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.8.dp, ReelColors.FastGreen.copy(alpha = 0.45f))
    ) {
        Text(
            text = text,
            color = ReelColors.FastGreen,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

/**
 * Global floating frosted pill shown anywhere in the Phone/Pad app when household devices
 * push or receive synced sources so users always get unmistakable visual feedback.
 */
@Composable
fun FamilySyncGlobalBanner(
    event: SyncBannerEvent?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = event != null,
        enter = slideInVertically(
            animationSpec = tween(280, easing = LamplitMotion.CinemaEasing),
            initialOffsetY = { -it - 24 }
        ) + fadeIn(tween(200)),
        exit = slideOutVertically(
            animationSpec = tween(200, easing = LamplitMotion.ExitEasing),
            targetOffsetY = { -it - 24 }
        ) + fadeOut(tween(160)),
        modifier = modifier
            .statusBarsPadding()
            .padding(top = 12.dp, start = 16.dp, end = 16.dp)
    ) {
        val ev = event ?: return@AnimatedVisibility
        val isActive = ev.phase == SyncPhase.SYNCING || ev.phase == SyncPhase.RECEIVING
        val accent = when (ev.phase) {
            SyncPhase.SYNCING, SyncPhase.RECEIVING -> ReelColors.Lamp
            SyncPhase.SUCCESS -> ReelColors.FastGreen
            SyncPhase.ERROR -> ReelColors.LiveRed
            SyncPhase.IDLE -> ReelColors.Lamp
        }
        val spin = if (isActive) {
            val inf = rememberInfiniteTransition(label = "global_sync_spin")
            inf.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(880, easing = LinearEasing), RepeatMode.Restart),
                label = "global_sync_angle"
            ).value
        } else 0f

        Surface(
            color = Color(0xF01F1B16),
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.62f)),
            shadowElevation = 10.dp,
            modifier = Modifier
                .widthIn(max = 420.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.20f)),
                    contentAlignment = Alignment.Center
                ) {
                    AnimatedContent(
                        targetState = ev.phase,
                        transitionSpec = {
                            (fadeIn(tween(150)) + scaleIn(initialScale = 0.72f)) togetherWith
                                (fadeOut(tween(100)) + scaleOut(targetScale = 0.8f))
                        },
                        label = "global_sync_glyph"
                    ) { phase ->
                        when (phase) {
                            SyncPhase.SYNCING, SyncPhase.RECEIVING -> Icon(
                                Icons.Default.Sync,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier
                                    .size(16.dp)
                                    .graphicsLayer { rotationZ = spin }
                            )
                            SyncPhase.SUCCESS -> Icon(
                                Icons.Default.Check,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(16.dp)
                            )
                            else -> Icon(
                                Icons.Default.PriorityHigh,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = ev.title,
                        color = ReelColors.Paper,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (ev.subtitle.isNotBlank()) {
                        Text(
                            text = ev.subtitle,
                            color = ReelColors.Dim,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
