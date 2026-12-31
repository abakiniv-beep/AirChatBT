package com.airchat.bt.ui

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.airchat.bt.ble.PermissionHelper
import com.airchat.bt.data.*
import com.airchat.bt.media.formatDuration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    peer: Peer,
    messages: List<ChatMessage>,
    wallpaper: ChatWallpaper,
    defaultTtlSec: Int,
    online: Boolean,
    typingMode: TypingMode,
    transferProgress: Map<String, Float>,
    isRecording: Boolean,
    recordElapsedMs: Long,
    recordLevels: List<Float>,
    playingVoiceId: String?,
    voiceProgress: Float,
    voiceSpeed: Float,
    onBack: () -> Unit,
    onSendText: (String, String?, Int) -> Unit,
    onSendMedia: (Uri, Boolean, String?, Int) -> Unit,
    onStartVoice: () -> Unit,
    onFinishVoice: (String?, Int) -> Unit,
    onCancelVoice: () -> Unit,
    onToggleVoicePlay: (String, String) -> Unit,
    onCycleVoiceSpeed: () -> Unit,
    onSendWave: () -> Unit,
    onReact: (String, String) -> Unit,
    onEdit: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onPin: (String?) -> Unit,
    onTypingChanged: (TypingMode) -> Unit,
    onRetry: (ChatMessage) -> Unit,
    onReconnect: () -> Unit,
    onClearChat: () -> Unit
) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val accent = LocalAccent.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var draft by remember { mutableStateOf("") }
    var lastTypingAt by remember { mutableLongStateOf(0L) }
    var replyTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var editTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var menuTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var ttlSec by remember(peer.peerId, defaultTtlSec) { mutableIntStateOf(defaultTtlSec) }
    var showTtlMenu by remember { mutableStateOf(false) }
    var showAttachSheet by remember { mutableStateOf(false) }
    var showInfoDialog by remember { mutableStateOf(false) }
    var fullscreenImagePath by remember { mutableStateOf<String?>(null) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val hasExpiring = remember(messages) { messages.any { it.expiresAt > 0L } }
    LaunchedEffect(hasExpiring) {
        while (hasExpiring) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    val filtered = remember(messages, searchQuery) {
        if (searchQuery.isBlank()) messages
        else messages.filter { !it.isDeleted && it.text.contains(searchQuery.trim(), ignoreCase = true) }
    }
    val msgIndexById = remember(filtered) { filtered.mapIndexed { i, m -> m.id to i }.toMap() }
    val byId = remember(messages) { messages.associateBy { it.id } }
    val pinnedMsg = remember(messages) { messages.lastOrNull { it.isPinned && !it.isDeleted } }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) { onSendMedia(uri, true, replyTarget?.id, ttlSec); replyTarget = null }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { onSendMedia(uri, false, replyTarget?.id, ttlSec); replyTarget = null }
    }
    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onStartVoice() else Toast.makeText(ctx, "Нужен доступ к микрофону", Toast.LENGTH_SHORT).show()
    }

    BackHandler {
        when {
            searchOpen -> { searchOpen = false; searchQuery = "" }
            isRecording -> onCancelVoice()
            else -> onBack()
        }
    }

    LaunchedEffect(filtered.size) {
        if (filtered.isNotEmpty() && !searchOpen) listState.animateScrollToItem(filtered.lastIndex)
    }

    Scaffold(
        containerColor = AppColors.Bg,
        topBar = {
            Column(modifier = Modifier.background(AppColors.Surface)) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = AppColors.Surface),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад", tint = AppColors.TextPrimary)
                        }
                    },
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { showInfoDialog = true }) {
                            UserAvatar(peer.emoji, peer.colorIndex, 38.dp, online, true)
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(peer.nickname, color = AppColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    when (typingMode) {
                                        TypingMode.TYPING -> {
                                            Text("печатает", color = accent, fontSize = 11.5.sp)
                                            Spacer(Modifier.width(5.dp))
                                            TypingDots(accent)
                                        }
                                        TypingMode.VOICE -> {
                                            Text("записывает голос", color = accent, fontSize = 11.5.sp)
                                            Spacer(Modifier.width(5.dp))
                                            TypingDots(accent)
                                        }
                                        TypingMode.OFF -> Text(
                                            text = if (online) "В сети • E2E 🔒" else "Офлайн • нажми ↻",
                                            color = if (online) accent else AppColors.TextMuted,
                                            fontSize = 11.5.sp
                                        )
                                    }
                                }
                            }
                        }
                    },
                    actions = {
                        Box {
                            IconButton(onClick = { showTtlMenu = true }) {
                                Icon(Icons.Rounded.Timer, "Таймер", tint = if (ttlSec > 0) accent else AppColors.TextSecondary)
                            }
                            DropdownMenu(expanded = showTtlMenu, onDismissRequest = { showTtlMenu = false }, containerColor = AppColors.Elevated) {
                                TtlOptions.forEach { (sec, label) ->
                                    DropdownMenuItem(
                                        text = { Text("Исчезновение: $label", color = if (sec == ttlSec) accent else AppColors.TextPrimary) },
                                        onClick = { ttlSec = sec; showTtlMenu = false }
                                    )
                                }
                            }
                        }
                        IconButton(onClick = { searchOpen = !searchOpen; if (!searchOpen) searchQuery = "" }) {
                            Icon(Icons.Rounded.Search, "Поиск", tint = if (searchOpen) accent else AppColors.TextSecondary)
                        }
                        if (!online) {
                            IconButton(onClick = onReconnect) { Icon(Icons.Rounded.Refresh, "Связь", tint = accent) }
                        }
                        IconButton(onClick = { showInfoDialog = true }) { Icon(Icons.Rounded.Info, "Инфо", tint = AppColors.TextSecondary) }
                    }
                )

                AnimatedVisibility(
                    visible = searchOpen,
                    enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                    exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Поиск по чату…", color = AppColors.TextMuted) },
                        singleLine = true,
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) IconButton(onClick = { searchQuery = "" }) { Icon(Icons.Rounded.Close, null, tint = AppColors.TextSecondary) }
                        },
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = AppColors.Border, focusedTextColor = AppColors.TextPrimary, unfocusedTextColor = AppColors.TextPrimary),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }

                AnimatedVisibility(
                    visible = pinnedMsg != null && !searchOpen,
                    enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(),
                    exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut()
                ) {
                    pinnedMsg?.let { pm ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(AppColors.Elevated.copy(alpha = 0.85f))
                                .clickable { msgIndexById[pm.id]?.let { i -> scope.launch { listState.animateScrollToItem(i) } } }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.PushPin, null, tint = accent, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Закреплённое сообщение", color = accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                Text(pm.text.ifEmpty { if (pm.type == MessageType.VOICE) "🎤 Голосовое" else "📎 Вложение" }, color = AppColors.TextSecondary, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = { onPin(null) }, modifier = Modifier.size(28.dp)) { Icon(Icons.Rounded.Close, null, tint = AppColors.TextMuted, modifier = Modifier.size(16.dp)) }
                        }
                    }
                }
            }
        },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth().background(AppColors.Surface).navigationBarsPadding().imePadding()) {
                HorizontalDivider(color = AppColors.Border, thickness = 1.dp)

                // Reply or Edit bar
                AnimatedVisibility(
                    visible = replyTarget != null || editTarget != null,
                    enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(),
                    exit = shrinkVertically(tween(160, easing = FastOutSlowInEasing)) + fadeOut()
                ) {
                    val target = editTarget ?: replyTarget
                    Row(
                        modifier = Modifier.fillMaxWidth().background(AppColors.Elevated.copy(alpha = 0.6f)).padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.width(3.dp).height(30.dp).clip(RoundedCornerShape(2.dp)).background(accent))
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(if (editTarget != null) "Редактирование" else "Ответ", color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = target?.text?.ifEmpty { if (target.type == MessageType.VOICE) "🎤 Голосовое" else "📎 Вложение" } ?: "",
                                color = AppColors.TextSecondary, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { replyTarget = null; editTarget = null; draft = "" }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.Close, null, tint = AppColors.TextMuted, modifier = Modifier.size(18.dp))
                        }
                    }
                }

                AnimatedContent(
                    targetState = isRecording,
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(150)) },
                    label = "input_mode"
                ) { recording ->
                    if (recording) {
                        val pulseInf = rememberInfiniteTransition(label = "rec")
                        val dotAlpha by pulseInf.animateFloat(0.25f, 1f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "rda")
                        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = onCancelVoice) { Icon(Icons.Rounded.DeleteOutline, "Отмена", tint = AppColors.Danger) }
                            Box(modifier = Modifier.size(10.dp).graphicsLayer { alpha = dotAlpha }.clip(CircleShape).background(AppColors.Danger))
                            Spacer(Modifier.width(8.dp))
                            Text(formatDuration(recordElapsedMs), color = AppColors.TextPrimary, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Spacer(Modifier.width(10.dp))
                            LiveMicWaveform(recordLevels, accent, modifier = Modifier.weight(1f))
                            Spacer(Modifier.width(10.dp))
                            Box(
                                modifier = Modifier.size(48.dp).clip(CircleShape).background(accent).clickable {
                                    onFinishVoice(replyTarget?.id, ttlSec); replyTarget = null
                                },
                                contentAlignment = Alignment.Center
                            ) { Icon(Icons.AutoMirrored.Rounded.Send, "Отправить", tint = Color(0xFF061314), modifier = Modifier.size(21.dp)) }
                        }
                    } else {
                        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom) {
                            IconButton(onClick = { showAttachSheet = true }) { Icon(Icons.Rounded.AttachFile, "Прикрепить", tint = AppColors.TextSecondary) }
                            OutlinedTextField(
                                value = draft,
                                onValueChange = { text ->
                                    draft = text
                                    val now = System.currentTimeMillis()
                                    if (text.isNotBlank() && now - lastTypingAt > 2000L) {
                                        lastTypingAt = now; onTypingChanged(TypingMode.TYPING)
                                    }
                                },
                                placeholder = { Text(if (ttlSec > 0) "Исчезнет (${TtlOptions.firstOrNull { it.first == ttlSec }?.second})…" else "Сообщение…", color = AppColors.TextMuted) },
                                maxLines = 4,
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                                shape = RoundedCornerShape(22.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = accent.copy(alpha = 0.65f),
                                    unfocusedBorderColor = AppColors.Border,
                                    focusedContainerColor = AppColors.Elevated,
                                    unfocusedContainerColor = AppColors.Elevated,
                                    focusedTextColor = AppColors.TextPrimary,
                                    unfocusedTextColor = AppColors.TextPrimary
                                ),
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            val sendMode = draft.isNotBlank() || editTarget != null
                            Box(
                                modifier = Modifier.size(48.dp).clip(CircleShape).background(if (sendMode) accent else AppColors.Elevated)
                                    .clickable {
                                        if (sendMode) {
                                            val text = draft.trim()
                                            if (text.isEmpty()) return@clickable
                                            editTarget?.let { et -> onEdit(et.id, text); editTarget = null }
                                                ?: run { onSendText(text, replyTarget?.id, ttlSec); replyTarget = null }
                                            draft = ""; onTypingChanged(TypingMode.OFF)
                                        } else {
                                            if (PermissionHelper.hasAudio(ctx)) onStartVoice()
                                            else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                AnimatedContent(
                                    targetState = sendMode,
                                    transitionSpec = { (scaleIn(spring(Spring.DampingRatioMediumBouncy)) + fadeIn()) togetherWith (scaleOut() + fadeOut()) },
                                    label = "btn_morph"
                                ) { isSend ->
                                    if (isSend) Icon(if (editTarget != null) Icons.Rounded.Check else Icons.AutoMirrored.Rounded.Send, "Отправить", tint = Color(0xFF061314), modifier = Modifier.size(21.dp))
                                    else Icon(Icons.Rounded.Mic, "Голосовое", tint = accent, modifier = Modifier.size(22.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            ChatWallpaperBackground(wallpaper, accent, modifier = Modifier.fillMaxSize())
            if (filtered.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Rounded.Lock, null, tint = accent, modifier = Modifier.size(30.dp))
                        Spacer(Modifier.height(10.dp))
                        Text(if (searchQuery.isNotEmpty()) "Ничего не найдено" else "Сквозное шифрование E2E", color = AppColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        if (searchQuery.isEmpty()) {
                            TextButton(onClick = onSendWave) { Text("👋 Помахать собеседнику", color = accent, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
                    contentPadding = PaddingValues(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    itemsIndexed(filtered, key = { _, m -> m.id }) { idx, msg ->
                        val showDay = idx == 0 || !sameDay(
                            Calendar.getInstance().apply { timeInMillis = filtered[idx - 1].timestamp },
                            Calendar.getInstance().apply { timeInMillis = msg.timestamp }
                        )
                        if (showDay) {
                            Box(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    formatDayHeader(msg.timestamp),
                                    color = AppColors.TextSecondary, fontSize = 11.5.sp,
                                    modifier = Modifier.clip(RoundedCornerShape(50)).background(AppColors.Surface.copy(alpha = 0.9f)).padding(horizontal = 12.dp, vertical = 4.dp)
                                )
                            }
                        }

                        SwipeableMessageRow(
                            msg = msg,
                            replyPreview = msg.replyToId?.let { byId[it] },
                            progress = transferProgress[msg.id],
                            isPlayingVoice = playingVoiceId == msg.id,
                            voiceProgress = if (playingVoiceId == msg.id) voiceProgress else 0f,
                            voiceSpeed = voiceSpeed,
                            nowMs = nowMs,
                            onSwipeReply = { if (!msg.isDeleted) replyTarget = msg },
                            onLongPress = { if (!msg.isDeleted) menuTarget = msg },
                            onReplyQuoteClick = { qid -> msgIndexById[qid]?.let { i -> scope.launch { listState.animateScrollToItem(i) } } },
                            onRetry = { onRetry(msg) },
                            onOpenImage = { fullscreenImagePath = it },
                            onOpenFile = { path, mime -> openFileExternally(ctx, path, mime) },
                            onToggleVoice = { path -> onToggleVoicePlay(msg.id, path) },
                            onCycleSpeed = onCycleVoiceSpeed,
                            modifier = Modifier.animateItem(fadeInSpec = tween(240), placementSpec = spring(stiffness = Spring.StiffnessMediumLow))
                        )
                    }
                }
            }
        }
    }

    // Long-press Reactions + Actions Overlay
    menuTarget?.let { target ->
        Dialog(onDismissRequest = { menuTarget = null }) {
            Column(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(AppColors.Surface).border(1.dp, AppColors.Border, RoundedCornerShape(22.dp)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(AppColors.Elevated).padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    ReactionChoices.forEach { emoji ->
                        Text(emoji, fontSize = 24.sp, modifier = Modifier.clip(CircleShape).clickable { onReact(target.id, emoji); menuTarget = null }.padding(6.dp))
                    }
                }
                MenuAction(Icons.AutoMirrored.Rounded.Reply, "Ответить") { replyTarget = target; menuTarget = null }
                MenuAction(Icons.Rounded.PushPin, if (target.isPinned) "Открепить" else "Закрепить") { onPin(if (target.isPinned) null else target.id); menuTarget = null }
                if (target.type == MessageType.TEXT && target.text.isNotEmpty()) {
                    MenuAction(Icons.Rounded.ContentCopy, "Копировать") { clipboard.setText(AnnotatedString(target.text)); Toast.makeText(ctx, "Скопировано", Toast.LENGTH_SHORT).show(); menuTarget = null }
                }
                if (target.isOutgoing && target.type == MessageType.TEXT) {
                    MenuAction(Icons.Rounded.Edit, "Редактировать") { editTarget = target; draft = target.text; menuTarget = null }
                }
                MenuAction(Icons.Rounded.DeleteOutline, "Удалить у обоих", AppColors.Danger) { onDelete(target.id); menuTarget = null }
            }
        }
    }

    if (showAttachSheet) {
        ModalBottomSheet(onDismissRequest = { showAttachSheet = false }, containerColor = AppColors.Surface) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Отправить по Bluetooth", color = AppColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                AttachRow(Icons.Rounded.Image, "Фотография", "Из галереи (сжатие до ~100 КБ)") { showAttachSheet = false; photoPicker.launch("image/*") }
                AttachRow(Icons.Rounded.Description, "Файл", "Документы, архивы до 5 МБ") { showAttachSheet = false; filePicker.launch(arrayOf("*/*")) }
                AttachRow(Icons.Rounded.WavingHand, "Помахать 👋", "Вибро-сигнал и пуш собеседнику") { showAttachSheet = false; onSendWave() }
            }
        }
    }

    if (showInfoDialog) {
        AlertDialog(
            onDismissRequest = { showInfoDialog = false },
            containerColor = AppColors.Surface,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    UserAvatar(peer.emoji, peer.colorIndex, 36.dp, online, true)
                    Spacer(Modifier.width(10.dp))
                    Text(peer.nickname, color = AppColors.TextPrimary, fontSize = 17.sp)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Код безопасности E2E (ECDH P-256 + AES-256-GCM):", color = AppColors.TextSecondary, fontSize = 12.5.sp)
                    Box(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AppColors.Elevated).border(1.dp, accent.copy(alpha = 0.4f), RoundedCornerShape(12.dp)).padding(12.dp), contentAlignment = Alignment.Center) {
                        Text(peer.safetyCode, color = accent, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    }
                    Text("Сверь этот код с собеседником для защиты от подмены.", color = AppColors.TextMuted, fontSize = 12.sp)
                }
            },
            confirmButton = { TextButton(onClick = { showInfoDialog = false }) { Text("Закрыть", color = accent) } },
            dismissButton = {
                TextButton(onClick = { showInfoDialog = false; onClearChat() }) {
                    Icon(Icons.Rounded.DeleteOutline, null, tint = AppColors.Danger, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Очистить чат", color = AppColors.Danger)
                }
            }
        )
    }

    fullscreenImagePath?.let { path -> FullscreenImageDialog(path) { fullscreenImagePath = null } }
}

@Composable
private fun MenuAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, color: Color = AppColors.TextPrimary, onClick: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = color, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, color = color, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun AttachRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    val accent = LocalAccent.current
    Row(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(AppColors.Elevated).clickable(onClick = onClick).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = accent, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, color = AppColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
            Text(subtitle, color = AppColors.TextSecondary, fontSize = 12.sp)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SwipeableMessageRow(
    msg: ChatMessage,
    replyPreview: ChatMessage?,
    progress: Float?,
    isPlayingVoice: Boolean,
    voiceProgress: Float,
    voiceSpeed: Float,
    nowMs: Long,
    onSwipeReply: () -> Unit,
    onLongPress: () -> Unit,
    onReplyQuoteClick: (String) -> Unit,
    onRetry: () -> Unit,
    onOpenImage: (String) -> Unit,
    onOpenFile: (String, String) -> Unit,
    onToggleVoice: (String) -> Unit,
    onCycleSpeed: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = LocalAccent.current
    val outBubble = LocalOutgoingBubble.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val offsetX = remember { Animatable(0f) }
    var hapticFired by remember { mutableStateOf(false) }
    val threshold = 130f

    Box(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(msg.id, msg.isDeleted) {
                if (msg.isDeleted) return@pointerInput
                detectHorizontalDragGestures(
                    onDragEnd = {
                        if (offsetX.value >= threshold) onSwipeReply()
                        hapticFired = false
                        scope.launch { offsetX.animateTo(0f, spring(dampingRatio = 0.68f, stiffness = 420f)) }
                    },
                    onDragCancel = {
                        hapticFired = false
                        scope.launch { offsetX.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 400f)) }
                    },
                    onHorizontalDrag = { _, drag ->
                        val next = (offsetX.value + drag * if (offsetX.value > threshold) 0.35f else 1f).coerceIn(0f, 185f)
                        if (next >= threshold && !hapticFired) {
                            hapticFired = true
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                        scope.launch { offsetX.snapTo(next) }
                    }
                )
            }
    ) {
        if (offsetX.value > 10f) {
            val frac = (offsetX.value / threshold).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 6.dp)
                    .size(32.dp)
                    .graphicsLayer { scaleX = 0.5f + frac * 0.5f; scaleY = 0.5f + frac * 0.5f; alpha = frac }
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.AutoMirrored.Rounded.Reply, null, tint = accent, modifier = Modifier.size(18.dp)) }
        }

        val outgoing = msg.isOutgoing
        val bigEmoji = !msg.isDeleted && msg.type == MessageType.TEXT && isBigEmojiText(msg.text)
        val waveMsg = msg.type == MessageType.WAVE

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) },
            horizontalAlignment = if (outgoing) Alignment.End else Alignment.Start
        ) {
            val bubbleShape = RoundedCornerShape(18.dp, 18.dp, if (outgoing) 4.dp else 18.dp, if (outgoing) 18.dp else 4.dp)

            if (bigEmoji || waveMsg) {
                Box(modifier = Modifier.combinedClickable(onClick = {}, onLongClick = onLongPress).padding(horizontal = 6.dp, vertical = 2.dp)) {
                    Text(if (waveMsg) "👋" else msg.text, fontSize = 52.sp)
                }
            } else {
                Column(
                    modifier = Modifier
                        .widthIn(max = 290.dp)
                        .clip(bubbleShape)
                        .background(if (msg.isDeleted) AppColors.Surface.copy(alpha = 0.6f) else if (outgoing) outBubble else AppColors.IncomingBubble)
                        .border(1.dp, if (msg.isDeleted) AppColors.Border else if (outgoing) accent.copy(alpha = 0.28f) else AppColors.Border, bubbleShape)
                        .combinedClickable(onClick = {}, onLongClick = onLongPress)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    if (replyPreview != null && !msg.isDeleted) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.2f)).clickable { onReplyQuoteClick(replyPreview.id) }.padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(modifier = Modifier.width(2.5.dp).height(22.dp).background(accent))
                            Spacer(Modifier.width(6.dp))
                            Text(replyPreview.text.ifEmpty { if (replyPreview.type == MessageType.VOICE) "🎤 Голосовое" else "📎 Вложение" }, color = AppColors.TextSecondary, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    if (msg.isDeleted) {
                        Text("Сообщение удалено", color = AppColors.TextMuted, fontStyle = FontStyle.Italic, fontSize = 13.5.sp)
                    } else when (msg.type) {
                        MessageType.TEXT -> Text(msg.text, color = AppColors.TextPrimary, fontSize = 15.sp, lineHeight = 20.sp)
                        MessageType.VOICE -> {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.widthIn(min = 210.dp)) {
                                Box(
                                    modifier = Modifier.size(38.dp).clip(CircleShape).background(accent).clickable(enabled = msg.filePath != null && progress == null) { onToggleVoice(msg.filePath!!) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    AnimatedContent(targetState = isPlayingVoice, label = "vp") { playing ->
                                        Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, tint = Color(0xFF061314), modifier = Modifier.size(22.dp))
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    VoiceWaveformBars(msg.waveform, if (isPlayingVoice) voiceProgress else 0f, accent, AppColors.TextMuted.copy(alpha = 0.45f), Modifier.fillMaxWidth())
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                        Text(formatDuration(msg.durationMs), color = AppColors.TextSecondary, fontSize = 11.sp)
                                        Text(
                                            text = if (voiceSpeed == 1f) "1x" else if (voiceSpeed == 1.5f) "1.5x" else "2x",
                                            color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { onCycleSpeed() }.padding(horizontal = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                        MessageType.IMAGE -> {
                            val path = msg.filePath
                            val bmp by produceState<Bitmap?>(initialValue = null, path, progress == null) {
                                if (path != null && progress == null) value = withContext(Dispatchers.IO) { loadThumb(path, 640) }
                            }
                            if (bmp != null) {
                                Image(bmp!!.asImageBitmap(), "Фото", contentScale = ContentScale.Crop, modifier = Modifier.widthIn(180.dp, 250.dp).heightIn(140.dp, 260.dp).clip(RoundedCornerShape(12.dp)).clickable { path?.let(onOpenImage) })
                            } else {
                                Box(modifier = Modifier.width(200.dp).height(120.dp).clip(RoundedCornerShape(12.dp)).background(AppColors.Elevated), contentAlignment = Alignment.Center) {
                                    Text(if (progress != null) "Передача ${(progress * 100).toInt()}%" else "Фото", color = AppColors.TextSecondary, fontSize = 12.sp)
                                }
                            }
                        }
                        MessageType.FILE -> {
                            Row(
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(AppColors.Bg.copy(alpha = 0.35f)).clickable(enabled = msg.filePath != null && progress == null) { onOpenFile(msg.filePath!!, msg.mimeType ?: "application/octet-stream") }.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Description, null, tint = accent, modifier = Modifier.size(26.dp))
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(msg.fileName ?: "Файл", color = AppColors.TextPrimary, fontWeight = FontWeight.Medium, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(if (progress != null) "${(progress * 100).toInt()}% • ${formatFileSize(msg.fileSize)}" else formatFileSize(msg.fileSize), color = AppColors.TextSecondary, fontSize = 11.sp)
                                }
                            }
                        }
                        MessageType.WAVE -> Unit
                    }

                    if (progress != null) {
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(progress = { progress }, color = accent, trackColor = AppColors.Bg.copy(alpha = 0.4f), modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)))
                    }

                    Spacer(Modifier.height(3.dp))
                    Row(modifier = Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (msg.expiresAt > 0L && !msg.isDeleted) {
                            val left = ((msg.expiresAt - nowMs) / 1000L).coerceAtLeast(0L)
                            Text("🔥${left}с", color = AppColors.Warning, fontSize = 10.sp)
                        }
                        if (msg.isEdited && !msg.isDeleted) Text("изм.", color = AppColors.TextMuted, fontSize = 10.sp)
                        Text(formatTime(msg.timestamp), color = AppColors.TextMuted, fontSize = 10.sp)
                        if (outgoing && !msg.isDeleted) {
                            when (msg.status) {
                                MessageStatus.SENDING -> Icon(Icons.Rounded.Schedule, null, tint = AppColors.TextMuted, modifier = Modifier.size(13.dp))
                                MessageStatus.SENT -> Icon(Icons.Rounded.Check, null, tint = AppColors.TextSecondary, modifier = Modifier.size(14.dp))
                                MessageStatus.DELIVERED -> Icon(Icons.Rounded.DoneAll, null, tint = AppColors.TextSecondary, modifier = Modifier.size(14.dp))
                                MessageStatus.READ -> Icon(Icons.Rounded.DoneAll, null, tint = accent, modifier = Modifier.size(14.dp))
                                MessageStatus.FAILED -> Icon(Icons.Rounded.ErrorOutline, "Повторить", tint = AppColors.Danger, modifier = Modifier.size(15.dp).clickable { onRetry() })
                            }
                        }
                    }
                }
            }

            // Reaction pills
            val grouped = msg.groupedReactions()
            if (grouped.isNotEmpty() && !msg.isDeleted) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 3.dp, start = 4.dp, end = 4.dp)) {
                    grouped.forEach { (emoji, cnt) ->
                        Box(
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(AppColors.Elevated).border(1.dp, accent.copy(alpha = 0.38f), RoundedCornerShape(50)).clickable { onLongPress() }.padding(horizontal = 7.dp, vertical = 2.dp)
                        ) { Text(if (cnt > 1) "$emoji $cnt" else emoji, fontSize = 12.sp, color = AppColors.TextPrimary) }
                    }
                }
            }
        }
    }
}

@Composable
private fun FullscreenImageDialog(path: String, onDismiss: () -> Unit) {
    val accent = LocalAccent.current
    val bmp by produceState<Bitmap?>(initialValue = null, path) { value = withContext(Dispatchers.IO) { loadThumb(path, 1600) } }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.96f)).clickable(onClick = onDismiss), contentAlignment = Alignment.Center) {
            if (bmp != null) Image(bmp!!.asImageBitmap(), "Фото", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(12.dp))
            else CircularProgressIndicator(color = accent)
            IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(16.dp)) { Icon(Icons.Rounded.Close, "Закрыть", tint = Color.White) }
        }
    }
}

private fun loadThumb(path: String, maxSize: Int): Bitmap? = runCatching {
    val f = File(path); if (!f.exists() || f.length() == 0L) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    var sample = 1
    while (bounds.outWidth / sample > maxSize * 2 || bounds.outHeight / sample > maxSize * 2) sample *= 2
    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()

private fun openFileExternally(ctx: android.content.Context, path: String, mime: String) {
    runCatching {
        val file = File(path)
        if (!file.exists()) { Toast.makeText(ctx, "Файл не найден", Toast.LENGTH_SHORT).show(); return }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).apply { setDataAndType(uri, mime); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }, "Открыть файл"))
    }.onFailure { Toast.makeText(ctx, "Нет приложения для открытия файла", Toast.LENGTH_SHORT).show() }
}
