package com.example.feature.common

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class OrbVisualMode { IDLE, LISTENING, THINKING, SPEAKING, ERROR }

@Composable
fun JarvisOrb(
    mode: OrbVisualMode,
    rmsLevel: Float = 0f,
    size: Dp = 220.dp,
    icon: ImageVector? = null,
    contentDescriptionText: String = "JARVIS Core Orb",
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val errorColor = MaterialTheme.colorScheme.error

    val activeColor = when (mode) {
        OrbVisualMode.IDLE -> primary
        OrbVisualMode.LISTENING -> tertiary
        OrbVisualMode.THINKING -> primary
        OrbVisualMode.SPEAKING -> secondary
        OrbVisualMode.ERROR -> errorColor
    }

    val transition = rememberInfiniteTransition(label = "jarvisOrbHud")
    val pulse by transition.animateFloat(
        initialValue = 0.93f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbPulse"
    )
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (mode == OrbVisualMode.THINKING) 2800 else 9000, easing = LinearEasing)
        ),
        label = "orbRotation"
    )
    val reverseRotation by transition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12000, easing = LinearEasing)
        ),
        label = "orbReverseRotation"
    )
    val particlePhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 6500, easing = LinearEasing)
        ),
        label = "orbParticles"
    )

    val reactiveBoost = if (mode == OrbVisualMode.LISTENING || mode == OrbVisualMode.SPEAKING) {
        (rmsLevel.coerceIn(0f, 1f) * 0.24f) + if (mode == OrbVisualMode.SPEAKING) 0.06f else 0f
    } else 0f

    val boxModifier = modifier
        .size(size)
        .clip(CircleShape)
        .semantics { contentDescription = contentDescriptionText }
        .then(
            if (onClick != null) {
                Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(bounded = false),
                    onClick = onClick
                )
            } else Modifier
        )

    Box(modifier = boxModifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val scale = pulse + reactiveBoost
            val r = this.size.minDimension * 0.28f * scale
            val cx = center.x
            val cy = center.y

            // Deep ambient radial halo
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        activeColor.copy(alpha = 0.42f),
                        activeColor.copy(alpha = 0.14f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = r * 1.9f
                ),
                radius = r * 1.9f
            )

            // Subtle orbiting HUD particles
            val particleCount = 14
            for (i in 0 until particleCount) {
                val angle = particlePhase + (i * (2f * PI.toFloat() / particleCount))
                val dist = r * (1.42f + 0.12f * sin(angle * 3f + particlePhase))
                val px = cx + cos(angle) * dist
                val py = cy + sin(angle) * dist
                val alpha = 0.25f + 0.5f * ((sin(angle * 2f) + 1f) / 2f)
                drawCircle(
                    color = activeColor.copy(alpha = alpha),
                    radius = if (i % 3 == 0) 3.dp.toPx() else 1.8.dp.toPx(),
                    center = Offset(px, py)
                )
            }

            // Outer rotating segmented arc
            val outerR = r * 1.28f
            val outerTopLeft = Offset(cx - outerR, cy - outerR)
            val outerSize = Size(outerR * 2f, outerR * 2f)
            for (seg in 0 until 3) {
                drawArc(
                    color = activeColor.copy(alpha = 0.48f),
                    startAngle = rotation + seg * 120f,
                    sweepAngle = 72f,
                    useCenter = false,
                    topLeft = outerTopLeft,
                    size = outerSize,
                    style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // Audio-reactive radial waveform ticks
            val tickCount = 32
            for (i in 0 until tickCount) {
                val rad = (i * (360f / tickCount)) * (PI / 180.0)
                val waveFactor = if (mode == OrbVisualMode.LISTENING || mode == OrbVisualMode.SPEAKING) {
                    val base = (sin(particlePhase * 4f + i * 0.8f) + 1f) / 2f
                    0.06f + base * (0.12f + rmsLevel * 0.22f)
                } else {
                    0.04f
                }
                val startDist = r * 1.04f
                val endDist = r * (1.06f + waveFactor)
                drawLine(
                    color = activeColor.copy(alpha = 0.55f),
                    start = Offset(cx + (cos(rad) * startDist).toFloat(), cy + (sin(rad) * startDist).toFloat()),
                    end = Offset(cx + (cos(rad) * endDist).toFloat(), cy + (sin(rad) * endDist).toFloat()),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // Counter-rotating inner arc
            val innerR = r * 0.90f
            drawArc(
                color = activeColor.copy(alpha = 0.70f),
                startAngle = reverseRotation,
                sweepAngle = 210f,
                useCenter = false,
                topLeft = Offset(cx - innerR, cy - innerR),
                size = Size(innerR * 2f, innerR * 2f),
                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
            )

            // Primary luminous reactor ring
            drawCircle(
                color = activeColor,
                radius = r,
                style = Stroke(width = 4.dp.toPx())
            )

            // Translucent core disc
            drawCircle(
                color = activeColor.copy(alpha = 0.16f),
                radius = r * 0.80f
            )
        }

        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(size * 0.19f)
            )
        }
    }
}

@Composable
fun HudStatusPill(
    label: String,
    accentColor: Color,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        color = accentColor.copy(alpha = 0.14f),
        shape = RoundedCornerShape(50),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(6.dp))
            } else {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accentColor)
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = accentColor
            )
        }
    }
}
