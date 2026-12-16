package com.reel.core.designsystem.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.reel.core.designsystem.theme.ReelColors

@Composable
fun SectionHeader(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    onSubtitleClick: (() -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom
    ) {
        Text(
            text = title,
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.Bold,
            fontSize = 19.sp,
            color = ReelColors.Paper
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = if (onSubtitleClick != null) "$subtitle ›" else subtitle,
                fontSize = 12.sp,
                color = if (onSubtitleClick != null) ReelColors.Lamp else ReelColors.Dim,
                modifier = if (onSubtitleClick != null) {
                    Modifier
                        .clickable { onSubtitleClick() }
                        .padding(vertical = 2.dp, horizontal = 4.dp)
                } else {
                    Modifier
                }
            )
        }
    }
}

private fun upgradePosterUrl(raw: String): String {
    val lower = raw.lowercase()
    return when {
        lower.contains("doubanio.com") -> raw
            .replace("/view/photo/s_ratio_poster/", "/view/photo/l_ratio_poster/")
            .replace("/view/photo/m_ratio_poster/", "/view/photo/l_ratio_poster/")
            .replace("/view/photo/sqxs/", "/view/photo/l_ratio_poster/")
            .replace("/view/subject/s/", "/view/subject/l/")
            .replace("/view/subject/m/", "/view/subject/l/")
        lower.contains("image.tmdb.org") -> raw
            .replace("/w185/", "/w500/")
            .replace("/w342/", "/w500/")
        lower.contains("iqiyipic.com") || lower.contains("qiyipic.com") -> raw
            .replace("_180_236.", "_480_640.")
            .replace("_195_260.", "_480_640.")
            .replace("_220_308.", "_480_640.")
            .replace("_260_360.", "_480_640.")
        lower.contains("qpic.cn") && lower.contains("vcover_vt_pic") -> raw
            .replace(Regex("/(?:180|220|260|332)$"), "/0")
        else -> raw
    }
}

@Composable
private fun rememberPosterRequest(
    url: String?,
    referer: String?,
    targetWidth: Int = 450,
    targetHeight: Int = 675
): ImageRequest? {
    if (url.isNullOrBlank()) return null
    val context = LocalContext.current
    val upgradedUrl = remember(url) { upgradePosterUrl(url) }
    val effectiveReferer = remember(upgradedUrl, referer) {
        when {
            !referer.isNullOrBlank() -> referer
            upgradedUrl.contains("doubanio.com", ignoreCase = true) -> "https://movie.douban.com/"
            else -> null
        }
    }
    return remember(upgradedUrl, effectiveReferer, targetWidth, targetHeight) {
        val headers = NetworkHeaders.Builder().apply {
            add("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
            if (!effectiveReferer.isNullOrBlank()) add("Referer", effectiveReferer)
        }.build()
        ImageRequest.Builder(context)
            .data(upgradedUrl)
            .size(targetWidth, targetHeight)
            .crossfade(180)
            .httpHeaders(headers)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .build()
    }
}

@Composable
fun PosterImage(
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    badge: String? = null,
    cloudBadge: Boolean = false,
    referer: String? = null,
    fallbackTitle: String = contentDescription.orEmpty()
) {
    var failed by remember(url) { mutableStateOf(false) }
    val request = rememberPosterRequest(url, referer, targetWidth = 450, targetHeight = 675)

    Box(
        modifier = modifier
            .aspectRatio(2f / 3f)
            .clip(RoundedCornerShape(4.dp))
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF3A2F22), ReelColors.Ink)
                )
            )
    ) {
        if (request != null && !failed) {
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            // Never render a blank card: show warm cinema placeholder + title text (Appendix §5)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = fallbackTitle.ifBlank { "暂无封面" },
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = ReelColors.Dim,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (!badge.isNullOrBlank()) {
            Text(
                text = badge,
                fontSize = 10.sp,
                color = ReelColors.Paper,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .background(Color(0xBF16130F), RoundedCornerShape(3.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }
        if (cloudBadge) {
            Text(
                text = "网盘",
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = ReelColors.LampInk,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .background(ReelColors.Lamp, RoundedCornerShape(3.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
fun StillImage(
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    progress: Float? = null,
    referer: String? = null
) {
    var failed by remember(url) { mutableStateOf(false) }
    val request = rememberPosterRequest(url, referer, targetWidth = 720, targetHeight = 405)

    Box(
        modifier = modifier
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(4.dp))
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF3A2F22), ReelColors.Ink)
                )
            )
    ) {
        if (request != null && !failed) {
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                onError = { failed = true },
                modifier = Modifier.fillMaxSize()
            )
        } else if (!contentDescription.isNullOrBlank()) {
            Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) {
                Text(
                    text = contentDescription,
                    fontFamily = FontFamily.Serif,
                    fontSize = 14.sp,
                    color = ReelColors.Dim,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (progress != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(Color(0x33EFE7DA))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(progress.coerceIn(0f, 1f))
                        .background(ReelColors.Lamp)
                )
            }
        }
    }
}

@Composable
fun PosterCard(
    title: String,
    subtitle: String,
    posterUrl: String?,
    badge: String? = null,
    cloudBadge: Boolean = false,
    referer: String? = null,
    width: Dp = 112.dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.955f else 1f,
        animationSpec = spring(dampingRatio = 0.74f, stiffness = 540f),
        label = "poster_press_scale"
    )
    Column(
        modifier = modifier
            .width(width)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
    ) {
        PosterImage(
            url = posterUrl,
            contentDescription = title,
            badge = badge,
            cloudBadge = cloudBadge,
            referer = referer,
            fallbackTitle = title
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = title,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = ReelColors.Paper,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                color = ReelColors.Dim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun SourceChip(
    label: String,
    detail: String? = null,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 560f),
        label = "chip_press_scale"
    )
    val bgColor by animateColorAsState(
        targetValue = if (selected) ReelColors.Lamp.copy(alpha = 0.12f) else Color.Transparent,
        animationSpec = tween(180),
        label = "chip_bg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) ReelColors.Lamp else ReelColors.Line,
        animationSpec = tween(180),
        label = "chip_border"
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) ReelColors.Lamp else ReelColors.Dim,
        animationSpec = tween(180),
        label = "chip_text"
    )
    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        shape = RoundedCornerShape(17.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .height(34.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = label,
                fontSize = 13.sp,
                color = textColor
            )
            if (!detail.isNullOrBlank()) {
                Text(
                    text = detail,
                    fontSize = 11.sp,
                    color = ReelColors.Faint
                )
            }
        }
    }
}

@Composable
fun CinemaEmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 36.dp, vertical = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(bottom = 72.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .background(ReelColors.Ink2, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = ReelColors.Lamp.copy(alpha = 0.78f),
                    modifier = Modifier.size(28.dp)
                )
            }
            Spacer(Modifier.height(18.dp))
            Text(
                text = title,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 17.sp,
                color = ReelColors.Paper,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = subtitle,
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = ReelColors.Dim,
                textAlign = TextAlign.Center
            )
        }
    }
}
