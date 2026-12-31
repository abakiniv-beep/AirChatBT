package com.airchat.bt.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import com.airchat.bt.data.ChatWallpaper
import com.airchat.bt.data.ThemeAccent
import kotlin.math.sin

object AppColors {
    val Bg = Color(0xFF0A0E13)
    val Surface = Color(0xFF121922)
    val Elevated = Color(0xFF1A2330)
    val Border = Color(0xFF223042)
    val IncomingBubble = Color(0xFF17202B)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
    val Online = Color(0xFF22C55E)
    val Danger = Color(0xFFF87171)
    val Warning = Color(0xFFFBBF24)
}

val LocalAccent = compositionLocalOf { Color(ThemeAccent.TEAL.hex) }
val LocalAccentDim = compositionLocalOf { Color(ThemeAccent.TEAL.dimHex) }
val LocalOutgoingBubble = compositionLocalOf { Color(ThemeAccent.TEAL.bubbleHex) }

@Composable
fun AirChatTheme(
    accent: ThemeAccent = ThemeAccent.TEAL,
    content: @Composable () -> Unit
) {
    val animAccent by animateColorAsState(Color(accent.hex), tween(380, easing = FastOutSlowInEasing), label = "accent")
    val animDim by animateColorAsState(Color(accent.dimHex), tween(380, easing = FastOutSlowInEasing), label = "dim")
    val animBubble by animateColorAsState(Color(accent.bubbleHex), tween(380, easing = FastOutSlowInEasing), label = "bubble")

    val scheme = darkColorScheme(
        primary = animAccent,
        onPrimary = Color(0xFF071314),
        secondary = animAccent,
        background = AppColors.Bg,
        onBackground = AppColors.TextPrimary,
        surface = AppColors.Surface,
        onSurface = AppColors.TextPrimary,
        surfaceVariant = AppColors.Elevated,
        onSurfaceVariant = AppColors.TextSecondary,
        error = AppColors.Danger,
        outline = AppColors.Border
    )

    CompositionLocalProvider(
        LocalAccent provides animAccent,
        LocalAccentDim provides animDim,
        LocalOutgoingBubble provides animBubble
    ) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

@Composable
fun ChatWallpaperBackground(
    wallpaper: ChatWallpaper,
    accent: Color,
    modifier: Modifier = Modifier
) {
    if (wallpaper == ChatWallpaper.NONE) return
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        when (wallpaper) {
            ChatWallpaper.NONE -> Unit
            ChatWallpaper.DOTS -> {
                val step = 44f
                val c = accent.copy(alpha = 0.08f)
                var y = step / 2f
                while (y < h) {
                    var x = step / 2f
                    while (x < w) {
                        drawCircle(c, radius = 2.4f, center = Offset(x, y))
                        x += step
                    }
                    y += step
                }
            }
            ChatWallpaper.GRID -> {
                val step = 56f
                val c = accent.copy(alpha = 0.055f)
                var x = 0f
                while (x < w) { drawLine(c, Offset(x, 0f), Offset(x, h), strokeWidth = 1.2f); x += step }
                var y = 0f
                while (y < h) { drawLine(c, Offset(0f, y), Offset(w, y), strokeWidth = 1.2f); y += step }
            }
            ChatWallpaper.STARS -> {
                val c1 = accent.copy(alpha = 0.12f)
                val c2 = Color.White.copy(alpha = 0.08f)
                for (i in 0 until 65) {
                    val sx = ((i * 7919 + 137) % 1000) / 1000f * w
                    val sy = ((i * 4241 + 911) % 1000) / 1000f * h
                    val r = if (i % 5 == 0) 3.4f else 1.8f
                    drawCircle(if (i % 3 == 0) c1 else c2, radius = r, center = Offset(sx, sy))
                }
            }
            ChatWallpaper.WAVES -> {
                val c = accent.copy(alpha = 0.07f)
                var yBase = 40f
                while (yBase < h + 40f) {
                    val path = Path().apply {
                        moveTo(0f, yBase)
                        var x = 0f
                        while (x <= w + 20f) {
                            lineTo(x, yBase + sin((x / 90f) + yBase * 0.02f) * 14f)
                            x += 20f
                        }
                    }
                    drawPath(path, c, style = Stroke(width = 1.6f))
                    yBase += 58f
                }
            }
        }
    }
}
