package com.phoneagent.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.phoneagent.R

/** Compose twin of the overlay's ListeningView: a mic orb that swells with [level] (0..1). */
@Composable
fun ListeningOrb(level: Float, modifier: Modifier = Modifier, size: Dp = 150.dp) {
    val color = MaterialTheme.colorScheme.primary
    val phase by rememberInfiniteTransition(label = "rings").animateFloat(
        0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart), label = "phase")
    val l by animateFloatAsState(level.coerceIn(0f, 1f), spring(stiffness = 300f), label = "level")

    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val maxR = this.size.minDimension / 2f
            val orbR = maxR * 0.34f
            for (i in 0 until 3) {
                val p = (phase + i / 3f) % 1f
                drawCircle(
                    color = color.copy(alpha = ((1f - p) * (0.45f + 0.45f * l)).coerceIn(0f, 1f)),
                    radius = orbR + (maxR - orbR) * p,
                    style = Stroke(width = (1.5f + 2.5f * l).dp.toPx()),
                )
            }
            drawCircle(color.copy(alpha = 0.16f + 0.28f * l), radius = orbR * (1.15f + 0.45f * l))
            drawCircle(color, radius = orbR * (1f + 0.12f * l))
        }
        Icon(painterResource(R.drawable.ic_mic), contentDescription = "Listening", tint = Color.White,
            modifier = Modifier.size(size * 0.24f * (1f + 0.12f * l)))
    }
}
