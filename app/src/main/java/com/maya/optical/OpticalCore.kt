package com.maya.optical

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun OpticalCore(
    accentColor: Color,
    isMangekyo: Boolean,
    voiceLevel: Float,
    shockTrigger: Int,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    sizeDp: Dp = 320.dp
) {
    val loop = rememberInfiniteTransition(label = "optical")

    val rotCW by loop.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(22000, easing = LinearEasing), RepeatMode.Restart),
        label = "cw"
    )
    val rotCCW by loop.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(15000, easing = LinearEasing), RepeatMode.Restart),
        label = "ccw"
    )
    val irisSpin by loop.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            tween(if (isMangekyo) 10000 else 18000, easing = LinearEasing),
            RepeatMode.Restart
        ),
        label = "iris_spin"
    )

    val smoothColor by animateColorAsState(accentColor, tween(550), label = "col")
    val smoothLevel by animateFloatAsState(voiceLevel.coerceIn(0f, 1f), spring(dampingRatio = 0.6f, stiffness = 400f), label = "lvl")
    val morph by animateFloatAsState(
        targetValue = if (isMangekyo) 1f else 0f,
        animationSpec = tween(720, easing = FastOutSlowInEasing),
        label = "morph"
    )

    var shockProgress by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(shockTrigger) {
        shockProgress = 0f
        androidx.compose.animation.core.animate(0f, 1f, animationSpec = tween(780, easing = FastOutSlowInEasing)) { value, _ ->
            shockProgress = value
        }
    }

    Box(
        modifier = modifier
            .size(sizeDp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTap
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val s = 1f + smoothLevel * 0.055f
                    scaleX = s
                    scaleY = s
                }
        ) {
            val w = size.width
            val cx = w / 2f
            val cy = size.height / 2f
            val r = w * 0.30f

            // Volumetric radial bloom
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        smoothColor.copy(alpha = 0.42f + smoothLevel * 0.25f),
                        smoothColor.copy(alpha = 0.14f),
                        Color.Transparent
                    ),
                    center = Offset(cx, cy),
                    radius = w * (0.48f + smoothLevel * 0.08f)
                ),
                radius = w * (0.48f + smoothLevel * 0.08f),
                center = Offset(cx, cy)
            )

            // Shockwave pulse ring on morph / boot
            if (shockProgress < 0.99f) {
                val sr = r * (0.9f + shockProgress * 1.15f)
                drawCircle(
                    color = smoothColor.copy(alpha = (1f - shockProgress) * 0.85f),
                    radius = sr,
                    center = Offset(cx, cy),
                    style = Stroke(width = 3.5f * (1f - shockProgress) + 0.5f)
                )
            }

            // Outer gyroscopic calibration arcs
            val outerR = w * 0.44f
            rotate(rotCW, Offset(cx, cy)) {
                drawArc(
                    color = smoothColor.copy(alpha = 0.82f),
                    startAngle = -90f,
                    sweepAngle = 105f,
                    useCenter = false,
                    topLeft = Offset(cx - outerR, cy - outerR),
                    size = Size(outerR * 2f, outerR * 2f),
                    style = Stroke(width = 3f, cap = StrokeCap.Round)
                )
                drawArc(
                    color = smoothColor.copy(alpha = 0.82f),
                    startAngle = 90f,
                    sweepAngle = 105f,
                    useCenter = false,
                    topLeft = Offset(cx - outerR, cy - outerR),
                    size = Size(outerR * 2f, outerR * 2f),
                    style = Stroke(width = 3f, cap = StrokeCap.Round)
                )
            }

            // Counter-rotating dashed halo
            val midR = w * 0.37f
            rotate(rotCCW, Offset(cx, cy)) {
                for (i in 0 until 24) {
                    val deg = i * 15f
                    drawArc(
                        color = Color.White.copy(alpha = if (i % 3 == 0) 0.38f else 0.16f),
                        startAngle = deg,
                        sweepAngle = 6f,
                        useCenter = false,
                        topLeft = Offset(cx - midR, cy - midR),
                        size = Size(midR * 2f, midR * 2f),
                        style = Stroke(width = 2f, cap = StrokeCap.Round)
                    )
                }
            }

            // Audio-reactive plasma ring around iris
            if (smoothLevel > 0.03f) {
                drawCircle(
                    color = smoothColor.copy(alpha = (smoothLevel * 0.9f).coerceAtMost(0.95f)),
                    radius = r + smoothLevel * w * 0.09f,
                    center = Offset(cx, cy),
                    style = Stroke(width = 2f + smoothLevel * 5f)
                )
            }

            // Main sculpted iris sphere
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF04050A), smoothColor.copy(alpha = 0.25f), smoothColor, Color(0xFF09050B)),
                    center = Offset(cx, cy),
                    radius = r
                ),
                radius = r,
                center = Offset(cx, cy)
            )
            drawCircle(
                color = Color(0xFF05060B),
                radius = r,
                center = Offset(cx, cy),
                style = Stroke(width = r * 0.055f)
            )

            // Morphing Three-Tomoe Sharingan <-> Itachi Mangekyo
            if (morph < 0.98f) {
                rotate(irisSpin, Offset(cx, cy)) {
                    drawThreeTomoe(cx, cy, r, alpha = (1f - morph).coerceIn(0f, 1f))
                }
            }
            if (morph > 0.02f) {
                rotate(irisSpin, Offset(cx, cy)) {
                    drawMangekyo(cx, cy, r, smoothColor, alpha = morph.coerceIn(0f, 1f))
                }
            }

            // Crisp specular lens gloss
            drawOval(
                color = Color.White.copy(alpha = 0.24f),
                topLeft = Offset(cx - r * 0.50f, cy - r * 0.56f),
                size = Size(r * 0.42f, r * 0.16f)
            )
        }
    }
}

private fun DrawScope.drawThreeTomoe(cx: Float, cy: Float, r: Float, alpha: Float) {
    val ink = Color(0xFF06070C).copy(alpha = alpha)
    val trackR = r * 0.61f
    drawCircle(ink, radius = trackR, center = Offset(cx, cy), style = Stroke(width = r * 0.032f))
    drawCircle(ink, radius = r * 0.19f, center = Offset(cx, cy))

    for (i in 0 until 3) {
        val angle = (-PI / 2.0) + i * (2.0 * PI / 3.0)
        val tx = cx + (cos(angle) * trackR).toFloat()
        val ty = cy + (sin(angle) * trackR).toFloat()
        drawCircle(ink, radius = r * 0.105f, center = Offset(tx, ty))
        rotate(degrees = (i * 120f) + 22f, pivot = Offset(tx, ty)) {
            val tail = Path().apply {
                moveTo(tx, ty - r * 0.105f)
                cubicTo(tx + r * 0.15f, ty - r * 0.08f, tx + r * 0.18f, ty + r * 0.05f, tx + r * 0.08f, ty + r * 0.14f)
                cubicTo(tx + r * 0.11f, ty + r * 0.04f, tx + r * 0.06f, ty - r * 0.02f, tx, ty - r * 0.02f)
                close()
            }
            drawPath(tail, ink)
        }
    }
}

private fun DrawScope.drawMangekyo(cx: Float, cy: Float, r: Float, accent: Color, alpha: Float) {
    val ink = Color(0xFF05060A).copy(alpha = alpha)
    for (i in 0 until 3) {
        rotate(degrees = i * 120f, pivot = Offset(cx, cy)) {
            val blade = Path().apply {
                moveTo(cx, cy)
                cubicTo(cx, cy - r * 0.46f, cx + r * 0.22f, cy - r * 0.80f, cx, cy - r * 0.98f)
                cubicTo(cx - r * 0.22f, cy - r * 0.80f, cx, cy - r * 0.46f, cx, cy)
                close()
            }
            drawPath(blade, ink)
            val sweep = Path().apply {
                moveTo(cx, cy - r * 0.64f)
                cubicTo(cx + r * 0.34f, cy - r * 0.56f, cx + r * 0.58f, cy - r * 0.22f, cx + r * 0.52f, cy + r * 0.14f)
                cubicTo(cx + r * 0.38f, cy - r * 0.20f, cx + r * 0.19f, cy - r * 0.36f, cx, cy - r * 0.32f)
                close()
            }
            drawPath(sweep, ink)
        }
    }
    drawCircle(accent.copy(alpha = alpha), radius = r * 0.16f, center = Offset(cx, cy))
    drawCircle(ink, radius = r * 0.085f, center = Offset(cx, cy))
}
