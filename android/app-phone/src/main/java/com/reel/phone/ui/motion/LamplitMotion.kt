package com.reel.phone.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Lamplit Cinema Motion System — calm, weighted, GPU-only motion tokens & tactile modifiers.
 * Designed around warm cinema projection physics: crisp response, silky deceleration, zero rubbery bounce.
 */
object LamplitMotion {
    /** Luxury cinema ease-out (fast intent, velvety settle) */
    val CinemaEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    /** Standard exit easing */
    val ExitEasing = CubicBezierEasing(0.4f, 0f, 1f, 1f)

    /** Tactile press-release spring (snappy, zero overshoot jank) */
    val TactileSpring = spring<Float>(
        dampingRatio = 0.74f,
        stiffness = 540f
    )

    /** Smooth gentle spring for badges, icons, and sliding pills */
    val GentleSpring = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 340f
    )

    const val TAB_CROSSFADE_MS = 180
    const val SCREEN_PUSH_MS = 260
    const val SCREEN_POP_MS = 220
    const val HERO_CROSSFADE_MS = 420

    fun <T> cinemaTween(durationMs: Int = SCREEN_PUSH_MS) = tween<T>(
        durationMillis = durationMs,
        easing = CinemaEasing
    )
}

/**
 * Tactile GPU-accelerated press scale + subtle alpha feedback for cards, buttons, and tiles.
 * Uses only `graphicsLayer` so layout/recomposition cost is zero during press animations.
 */
fun Modifier.lamplitPressable(
    scaleDown: Float = 0.96f,
    dimOnPress: Float = 0.92f,
    hapticOnClick: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) scaleDown else 1f,
        animationSpec = LamplitMotion.TactileSpring,
        label = "lamplit_press_scale"
    )
    val alpha by animateFloatAsState(
        targetValue = if (isPressed && enabled) dimOnPress else 1f,
        animationSpec = tween(durationMillis = 90),
        label = "lamplit_press_alpha"
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            this.alpha = alpha
        }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            onClick = {
                if (hapticOnClick) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                onClick()
            }
        )
}

/**
 * Subtle staggered cinema entrance (upward glide + fade-in) for list/settings items.
 * GPU-only via `graphicsLayer`; runs once on entry and caps delay so long lists stay snappy.
 */
fun Modifier.lamplitStaggeredEntrance(
    index: Int,
    offsetPx: Float = 26f,
    stepDelayMs: Long = 28L
): Modifier = composed {
    val alphaAnim = remember { Animatable(0f) }
    val translateAnim = remember { Animatable(offsetPx) }
    LaunchedEffect(Unit) {
        val wait = (index.coerceIn(0, 7)) * stepDelayMs
        if (wait > 0L) delay(wait)
        launch {
            alphaAnim.animateTo(1f, tween(220, easing = LamplitMotion.CinemaEasing))
        }
        launch {
            translateAnim.animateTo(0f, tween(260, easing = LamplitMotion.CinemaEasing))
        }
    }
    this.graphicsLayer {
        alpha = alphaAnim.value
        translationY = translateAnim.value
    }
}
