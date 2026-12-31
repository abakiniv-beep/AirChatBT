package com.airchat.bt.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.airchat.bt.data.AvatarPalette
import com.airchat.bt.data.NearbyDevice
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

fun avatarColor(index: Int): Color {
    val safe = ((index % AvatarPalette.size) + AvatarPalette.size) % AvatarPalette.size
    return Color(AvatarPalette[safe])
}

@Composable
fun UserAvatar(
    emoji: String,
    colorIndex: Int,
    size: Dp = 48.dp,
    online: Boolean = false,
    showStatusDot: Boolean = false
) {
    val base = avatarColor(colorIndex)
    Box(modifier = Modifier.size(size), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(base.copy(alpha = 0.2f))
                .border(1.5.dp, base.copy(alpha = 0.72f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(text = emoji, fontSize = (size.value * 0.44f).sp)
        }
        if (showStatusDot) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size((size.value * 0.27f).dp.coerceAtLeast(11.dp))
                    .clip(CircleShape)
                    .background(AppColors.Bg)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(if (online) AppColors.Online else AppColors.TextMuted)
            )
        }
    }
}

@Composable
fun SignalBars(rssi: Int, modifier: Modifier = Modifier) {
    val accent = LocalAccent.current
    val level = when { rssi >= -60 -> 4; rssi >= -72 -> 3; rssi >= -84 -> 2; else -> 1 }
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
        for (i in 1..4) {
            val active = i <= level
            val color = when { !active -> AppColors.Border; level >= 3 -> accent; level == 2 -> AppColors.Warning; else -> AppColors.Danger }
            Box(modifier = Modifier.width(3.5.dp).height((4 + i * 3).dp).clip(RoundedCornerShape(2.dp)).background(color))
        }
    }
}

fun rssiDistanceLabel(rssi: Int): String = when {
    rssi >= -58 -> "очень рядом"
    rssi >= -70 -> "~2–5 м"
    rssi >= -83 -> "~5–12 м"
    else -> "далеко"
}

@Composable
fun LiveRadarView(
    isScanning: Boolean,
    devices: List<NearbyDevice>,
    myEmoji: String,
    myColorIndex: Int,
    onDeviceClick: (NearbyDevice) -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = LocalAccent.current
    val infinite = rememberInfiniteTransition(label = "radar")
    val sweepAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(3800, easing = LinearEasing)),
        label = "sweep"
    )
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = FastOutSlowInEasing)),
        label = "pulse"
    )
    val breathe by infinite.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(tween(1500, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "breathe"
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(236.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(AppColors.Surface)
            .border(1.dp, AppColors.Border, RoundedCornerShape(22.dp)),
        contentAlignment = Alignment.Center
    ) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val maxRadiusPx = with(density) { (minOf(maxWidth, maxHeight) / 2f - 26.dp).toPx().coerceAtLeast(40f) }

        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = center
            if (isScanning) {
                rotate(degrees = sweepAngle, pivot = c) {
                    drawCircle(
                        brush = Brush.sweepGradient(
                            0.0f to Color.Transparent,
                            0.74f to Color.Transparent,
                            0.94f to accent.copy(alpha = 0.22f),
                            1.0f to accent.copy(alpha = 0.02f),
                            center = c
                        ),
                        radius = maxRadiusPx,
                        center = c
                    )
                }
                drawCircle(
                    color = accent.copy(alpha = (1f - pulse) * 0.42f),
                    radius = maxRadiusPx * (0.2f + pulse * 0.8f),
                    center = c,
                    style = Stroke(width = 2.5f)
                )
            }
            listOf(0.35f, 0.68f, 1.0f).forEach { frac ->
                drawCircle(color = accent.copy(alpha = 0.14f), radius = maxRadiusPx * frac, center = c, style = Stroke(width = 1.5f))
            }
            drawLine(accent.copy(alpha = 0.09f), Offset(c.x - maxRadiusPx, c.y), Offset(c.x + maxRadiusPx, c.y), 1f)
            drawLine(accent.copy(alpha = 0.09f), Offset(c.x, c.y - maxRadiusPx), Offset(c.x, c.y + maxRadiusPx), 1f)
        }

        // Center self avatar
        Box(
            modifier = Modifier.graphicsLayer { scaleX = if (isScanning) breathe else 1f; scaleY = if (isScanning) breathe else 1f }
        ) {
            UserAvatar(emoji = myEmoji, colorIndex = myColorIndex, size = 46.dp, online = isScanning, showStatusDot = true)
        }

        // Smoothly positioned AirChat peer nodes
        devices.take(8).forEachIndexed { idx, dev ->
            val rawAngle = (((dev.address.hashCode() and 0x7FFFFFFF) % 360) + idx * 17) % 360
            val rad = rawAngle * (PI / 180.0)
            val normDist = ((-dev.rssi - 45).toFloat() / 48f).coerceIn(0.32f, 0.90f)
            val targetR by animateFloatAsState(
                targetValue = normDist * maxRadiusPx,
                animationSpec = spring(dampingRatio = 0.82f, stiffness = 120f),
                label = "r_$idx"
            )
            val ox = (cos(rad) * targetR).roundToInt()
            val oy = (sin(rad) * targetR).roundToInt()

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .offset { IntOffset(ox, oy) }
                    .clickable { onDeviceClick(dev) }
            ) {
                UserAvatar(
                    emoji = dev.emoji,
                    colorIndex = dev.colorIndex,
                    size = 36.dp,
                    online = dev.isConnected,
                    showStatusDot = true
                )
                Box(
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(AppColors.Bg.copy(alpha = 0.85f))
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = dev.displayName.take(10),
                        color = if (dev.isConnected) accent else AppColors.TextPrimary,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
fun TypingDots(color: Color, modifier: Modifier = Modifier) {
    val inf = rememberInfiniteTransition(label = "dots")
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { i ->
            val phase by inf.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(720, delayMillis = i * 160, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                label = "dot_$i"
            )
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .graphicsLayer {
                        translationY = -phase * 5f
                        alpha = 0.4f + phase * 0.6f
                    }
                    .clip(CircleShape)
                    .background(color)
            )
        }
    }
}

@Composable
fun VoiceWaveformBars(
    waveform: String,
    progress: Float,
    activeColor: Color,
    inactiveColor: Color,
    modifier: Modifier = Modifier
) {
    val animProg by animateFloatAsState(progress.coerceIn(0f, 1f), tween(55, easing = LinearEasing), label = "wf")
    val bars = remember(waveform) {
        val src = waveform.ifEmpty { "3456435764534564354654345434" }
        src.take(28).map { ch -> ((ch - '0').coerceIn(1, 9) / 9f) }
    }
    Canvas(modifier = modifier.height(26.dp)) {
        if (bars.isEmpty()) return@Canvas
        val slot = size.width / bars.size
        val barW = (slot * 0.56f).coerceAtLeast(2.5f)
        bars.forEachIndexed { idx, amp ->
            val x = idx * slot + slot / 2f
            val h = (size.height * (0.2f + amp * 0.78f))
            val top = (size.height - h) / 2f
            val filled = (idx.toFloat() / bars.size) <= animProg
            drawLine(
                color = if (filled) activeColor else inactiveColor,
                start = Offset(x, top),
                end = Offset(x, top + h),
                strokeWidth = barW,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
fun LiveMicWaveform(levels: List<Float>, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.height(24.dp)) {
        val count = 24
        val slot = size.width / count
        val padded = List(count) { i -> levels.getOrNull(levels.size - count + i) ?: 0.14f }
        padded.forEachIndexed { idx, lvl ->
            val x = idx * slot + slot / 2f
            val h = (size.height * lvl.coerceIn(0.14f, 1f))
            val top = (size.height - h) / 2f
            drawLine(color, Offset(x, top), Offset(x, top + h), strokeWidth = (slot * 0.5f).coerceAtLeast(2.5f), cap = StrokeCap.Round)
        }
    }
}

@Composable
fun PinLockScreen(
    title: String = "Введи код-пароль",
    onVerify: (String) -> Boolean,
    onSuccess: () -> Unit
) {
    val accent = LocalAccent.current
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    val shake = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    fun pressDigit(d: String) {
        if (pin.length >= 4) return
        wrong = false
        pin += d
        if (pin.length == 4) {
            if (onVerify(pin)) {
                onSuccess()
            } else {
                wrong = true
                pin = ""
                scope.launch {
                    listOf(-22f, 22f, -16f, 16f, -8f, 8f, 0f).forEach {
                        shake.animateTo(it, tween(45))
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AppColors.Bg)
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Rounded.Lock, contentDescription = null, tint = accent, modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(14.dp))
        Text(title, color = AppColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (wrong) "Неверный PIN, попробуй снова" else "AirChat BT v3 защищён",
            color = if (wrong) AppColors.Danger else AppColors.TextSecondary,
            fontSize = 13.sp
        )
        Spacer(Modifier.height(26.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier.graphicsLayer { translationX = shake.value }
        ) {
            repeat(4) { i ->
                val filled = i < pin.length
                val scale by animateFloatAsState(if (filled) 1.2f else 1f, spring(Spring.DampingRatioMediumBouncy), label = "pd_$i")
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .graphicsLayer { scaleX = scale; scaleY = scale }
                        .clip(CircleShape)
                        .background(if (filled) accent else Color.Transparent)
                        .border(2.dp, if (wrong) AppColors.Danger else if (filled) accent else AppColors.Border, CircleShape)
                )
            }
        }
        Spacer(Modifier.height(34.dp))
        val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("", "0", "DEL"))
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(22.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                row.forEach { key ->
                    if (key.isEmpty()) {
                        Spacer(Modifier.size(72.dp))
                    } else {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .background(AppColors.Surface)
                                .border(1.dp, AppColors.Border, CircleShape)
                                .clickable {
                                    if (key == "DEL") { if (pin.isNotEmpty()) pin = pin.dropLast(1) }
                                    else pressDigit(key)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (key == "DEL") Icon(Icons.AutoMirrored.Rounded.Backspace, null, tint = AppColors.TextSecondary)
                            else Text(key, color = AppColors.TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }
}

fun formatTime(ts: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))

fun formatDayHeader(ts: Long): String {
    val cal = Calendar.getInstance().apply { timeInMillis = ts }
    val today = Calendar.getInstance()
    val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
    return when {
        sameDay(cal, today) -> "Сегодня"
        sameDay(cal, yesterday) -> "Вчера"
        else -> SimpleDateFormat("d MMMM", Locale("ru")).format(Date(ts))
    }
}

fun sameDay(a: Calendar, b: Calendar): Boolean =
    a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)

fun formatFileSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes Б"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f КБ", bytes / 1024f)
    else -> String.format(Locale.US, "%.2f МБ", bytes / (1024f * 1024f))
}

fun isBigEmojiText(text: String): Boolean {
    val t = text.trim()
    if (t.isEmpty() || t.length > 10) return false
    if (t.any { it.isLetterOrDigit() || it.isWhitespace() }) return false
    val cps = t.codePointCount(0, t.length)
    return cps in 1..3
}
