package com.solis.sns.ui.splash

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Timing/shape policy for the in-app splash, kept pure for unit tests.
 * The system splash is minimised to a plain #111111 background (transparent
 * icon), so this overlay is the only logo animation: the launcher-icon ring
 * is drawn as a line, the centre dot fades/scales in, then the whole overlay
 * fades out. Content composes underneath, so startup is never delayed.
 */
object SplashAnimationPolicy {
    const val DRAW_DURATION_MS = 650
    const val HOLD_DURATION_MS = 120
    const val FADE_DURATION_MS = 230
    const val TOTAL_DURATION_MS = DRAW_DURATION_MS + HOLD_DURATION_MS + FADE_DURATION_MS

    /** Ring sweep in degrees for draw progress in [0, 1]. */
    fun ringSweepDegrees(progress: Float): Float = 360f * progress.coerceIn(0f, 1f)

    /** Centre dot appears over the second half of the draw. */
    fun dotProgress(progress: Float): Float =
        ((progress.coerceIn(0f, 1f) - 0.5f) * 2f).coerceIn(0f, 1f)
}

@Composable
fun SplashOverlay() {
    var visible by remember { mutableStateOf(true) }
    if (!visible) return

    val drawProgress = remember { Animatable(0f) }
    val overlayAlpha = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        drawProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(SplashAnimationPolicy.DRAW_DURATION_MS, easing = FastOutSlowInEasing),
        )
        delay(SplashAnimationPolicy.HOLD_DURATION_MS.toLong())
        overlayAlpha.animateTo(
            targetValue = 0f,
            animationSpec = tween(SplashAnimationPolicy.FADE_DURATION_MS, easing = FastOutSlowInEasing),
        )
        visible = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF111111).copy(alpha = overlayAlpha.value))
            .pointerInput(Unit) { detectTapGestures { } },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(120.dp)) {
            val strokeWidth = size.minDimension * 0.09f
            val ringSize = Size(size.width - strokeWidth, size.height - strokeWidth)
            val topLeft = Offset(strokeWidth / 2f, strokeWidth / 2f)
            val alpha = overlayAlpha.value
            drawArc(
                color = Color.White.copy(alpha = alpha),
                startAngle = -90f,
                sweepAngle = SplashAnimationPolicy.ringSweepDegrees(drawProgress.value),
                useCenter = false,
                topLeft = topLeft,
                size = ringSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
            )
            val dot = SplashAnimationPolicy.dotProgress(drawProgress.value)
            if (dot > 0f) {
                drawCircle(
                    color = Color.White.copy(alpha = alpha * dot),
                    radius = size.minDimension * 0.075f * dot,
                    center = center,
                )
            }
        }
    }
}
