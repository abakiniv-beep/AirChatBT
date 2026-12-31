package com.airchat.bt.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.airchat.bt.data.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    profile: UserProfile,
    settings: AppSettings,
    nearbyDevices: List<NearbyDevice>,
    peers: List<Peer>,
    meshMessages: List<MeshMessage>,
    connectedPeerIds: Set<String>,
    connectingAddresses: Set<String>,
    bluetoothEnabled: Boolean,
    permissionsGranted: Boolean,
    isScanning: Boolean,
    onTabChanged: (Int) -> Unit,
    onRequestPermissions: () -> Unit,
    onEnableBluetooth: () -> Unit,
    onRefresh: () -> Unit,
    onDeviceClick: (NearbyDevice) -> Unit,
    onWavePeer: (String) -> Unit,
    onPeerClick: (Peer) -> Unit,
    onSendMesh: (String) -> Unit,
    onClearMesh: () -> Unit,
    onSaveProfile: (String, Int, String) -> Unit,
    onThemeChange: (ThemeAccent) -> Unit,
    onWallpaperChange: (ChatWallpaper) -> Unit,
    onDefaultTtlChange: (Int) -> Unit,
    onSetPin: (String?) -> Unit,
    onWipeAll: () -> Unit,
    relayOnline: Boolean = false,
    onRelayToggle: (Boolean) -> Unit = {},
    onRelayUrlChange: (String) -> Unit = {},
    relayOnline: Boolean = false,
    myInviteCode: String = "",
    onAddByInvite: (String) -> Boolean = { false },
    onRelayToggle: (Boolean) -> Unit = {},
    onRelayUrlChange: (String) -> Unit = {}
) {
    val accent = LocalAccent.current
    var tab by remember { mutableIntStateOf(0) }
    var showAllDevices by remember { mutableStateOf(false) }
    var showProfileSheet by remember { mutableStateOf(!profile.configured) }
    var showSettingsSheet by remember { mutableStateOf(false) }

    val airChatDevices = remember(nearbyDevices) { nearbyDevices.filter { it.isAirChatPeer } }
    val displayedDevices = if (showAllDevices) nearbyDevices else airChatDevices
    val totalUnread = remember(peers) { peers.sumOf { it.unreadCount } }

    LaunchedEffect(tab) { onTabChanged(tab) }

    Scaffold(
        containerColor = AppColors.Bg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AppColors.Bg),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(accent.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Bluetooth, null, tint = accent, modifier = Modifier.size(20.dp))
                        }
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text("AirChat BT v3", color = AppColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            Text(
                                text = buildString { append(if (connectedPeerIds.isNotEmpty()) "BT: ${connectedPeerIds.size}" else "BT готов"); if (relayOnline) append(" • 🌐 Онлайн") else if (settings.relayEnabled) append(" • Сеть…") },
                                color = if (connectedPeerIds.isNotEmpty()) accent else AppColors.TextMuted,
                                fontSize = 11.5.sp
                            )
                        }
                    }
                },
                actions = {
                    if (tab == 0) {
                        IconButton(onClick = onRefresh) {
                            Icon(Icons.Rounded.Refresh, "Обновить", tint = AppColors.TextSecondary)
                        }
                    } else if (tab == 1 && meshMessages.isNotEmpty()) {
                        IconButton(onClick = onClearMesh) {
                            Icon(Icons.Rounded.DeleteOutline, "Очистить эфир", tint = AppColors.TextSecondary)
                        }
                    }
                    IconButton(onClick = { showSettingsSheet = true }) {
                        Icon(Icons.Rounded.Settings, "Настройки", tint = AppColors.TextSecondary)
                    }
                    Box(modifier = Modifier.padding(end = 12.dp).clickable { showProfileSheet = true }) {
                        UserAvatar(profile.emoji, profile.colorIndex, size = 34.dp, online = bluetoothEnabled && permissionsGranted, showStatusDot = true)
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(containerColor = AppColors.Surface, tonalElevation = 0.dp) {
                val navColors = NavigationBarItemDefaults.colors(
                    selectedIconColor = accent,
                    selectedTextColor = accent,
                    indicatorColor = accent.copy(alpha = 0.15f),
                    unselectedIconColor = AppColors.TextMuted,
                    unselectedTextColor = AppColors.TextMuted
                )
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Icon(Icons.Rounded.Radar, null) }, label = { Text("Радар") }, colors = navColors)
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Icon(Icons.Rounded.Public, null) }, label = { Text("Эфир") }, colors = navColors)
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2 },
                    icon = {
                        BadgedBox(badge = {
                            if (totalUnread > 0) {
                                Badge(containerColor = accent, contentColor = Color(0xFF061314)) {
                                    Text(totalUnread.coerceAtMost(99).toString())
                                }
                            }
                        }) { Icon(Icons.Rounded.ChatBubbleOutline, null) }
                    },
                    label = { Text("Чаты") },
                    colors = navColors
                )
            }
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (!permissionsGranted) {
                Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    StatusBanner(Icons.Rounded.Shield, AppColors.Warning, "Нужны разрешения Bluetooth", "Без них телефон не найдёт людей рядом и не примет сообщения", "Разрешить", onRequestPermissions)
                }
            } else if (!bluetoothEnabled) {
                Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    StatusBanner(Icons.Rounded.BluetoothDisabled, AppColors.Danger, "Bluetooth выключен", "Включи Bluetooth для работы радара и мессенджера", "Включить", onEnableBluetooth)
                }
            }

            AnimatedContent(
                targetState = tab,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(tween(280, easing = FastOutSlowInEasing)) { it / 4 * dir } + fadeIn(tween(240))) togetherWith
                        (slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { -it / 4 * dir } + fadeOut(tween(180)))
                },
                label = "main_tabs",
                modifier = Modifier.fillMaxSize()
            ) { currentTab ->
                when (currentTab) {
                    0 -> RadarTab(
                        profile = profile,
                        airChatDevices = airChatDevices,
                        allDevices = nearbyDevices,
                        displayedDevices = displayedDevices,
                        connectingAddresses = connectingAddresses,
                        isScanning = isScanning,
                        showAllDevices = showAllDevices,
                        onFilterChange = { showAllDevices = it },
                        onDeviceClick = onDeviceClick,
                        onWavePeer = onWavePeer
                    )
                    1 -> MeshTab(
                        messages = meshMessages,
                        connectedCount = connectedPeerIds.size,
                        wallpaper = settings.wallpaper,
                        onSend = onSendMesh
                    )
                    else -> ChatsTab(peers = peers, connectedPeerIds = connectedPeerIds, myInviteCode = myInviteCode, onPeerClick = onPeerClick, onAddByInvite = onAddByInvite)
                }
            }
        }
    }

    if (showProfileSheet) {
        ProfileSheet(profile, onDismiss = { showProfileSheet = false }) { nick, color, emoji ->
            onSaveProfile(nick, color, emoji)
            showProfileSheet = false
        }
    }
    if (showSettingsSheet) {
        SettingsSheet(
            settings = settings,
            onDismiss = { showSettingsSheet = false },
            onThemeChange = onThemeChange,
            onWallpaperChange = onWallpaperChange,
            onDefaultTtlChange = onDefaultTtlChange,
            onSetPin = onSetPin,
            onWipeAll = { showSettingsSheet = false; onWipeAll() },
            relayOnline = relayOnline,
            onRelayToggle = onRelayToggle,
            onRelayUrlChange = onRelayUrlChange
        )
    }
}

@Composable
private fun RadarTab(
    profile: UserProfile,
    airChatDevices: List<NearbyDevice>,
    allDevices: List<NearbyDevice>,
    displayedDevices: List<NearbyDevice>,
    connectingAddresses: Set<String>,
    isScanning: Boolean,
    showAllDevices: Boolean,
    onFilterChange: (Boolean) -> Unit,
    onDeviceClick: (NearbyDevice) -> Unit,
    onWavePeer: (String) -> Unit
) {
    val accent = LocalAccent.current
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            LiveRadarView(
                isScanning = isScanning,
                devices = airChatDevices,
                myEmoji = profile.emoji,
                myColorIndex = profile.colorIndex,
                onDeviceClick = onDeviceClick
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                FilterChip(
                    selected = !showAllDevices,
                    onClick = { onFilterChange(false) },
                    label = { Text("В AirChat (${airChatDevices.size})") },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = accent.copy(alpha = 0.18f), selectedLabelColor = accent, containerColor = AppColors.Surface, labelColor = AppColors.TextSecondary),
                    border = FilterChipDefaults.filterChipBorder(enabled = true, selected = !showAllDevices, borderColor = AppColors.Border, selectedBorderColor = accent.copy(alpha = 0.5f))
                )
                FilterChip(
                    selected = showAllDevices,
                    onClick = { onFilterChange(true) },
                    label = { Text("Все BT (${allDevices.size})") },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = accent.copy(alpha = 0.18f), selectedLabelColor = accent, containerColor = AppColors.Surface, labelColor = AppColors.TextSecondary),
                    border = FilterChipDefaults.filterChipBorder(enabled = true, selected = showAllDevices, borderColor = AppColors.Border, selectedBorderColor = accent.copy(alpha = 0.5f))
                )
            }
        }
        if (displayedDevices.isEmpty()) {
            item {
                EmptyBlock(
                    emoji = "📡",
                    title = if (showAllDevices) "Рядом пока тихо" else "Пока никого с AirChat",
                    subtitle = if (showAllDevices) "Убедись, что Bluetooth включён" else "Открой AirChat BT v3 на втором телефоне — он сразу всплывёт на радаре по нику"
                )
            }
        } else {
            items(displayedDevices, key = { it.address }) { dev ->
                DeviceCard(
                    device = dev,
                    isConnecting = dev.address in connectingAddresses,
                    onClick = { onDeviceClick(dev) },
                    onWave = dev.peerId?.takeIf { dev.isConnected }?.let { pid -> { onWavePeer(pid) } },
                    modifier = Modifier.animateItem()
                )
            }
        }
    }
}

@Composable
private fun MeshTab(
    messages: List<MeshMessage>,
    connectedCount: Int,
    wallpaper: ChatWallpaper,
    onSend: (String) -> Unit
) {
    val accent = LocalAccent.current
    val outBubble = LocalOutgoingBubble.current
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        ChatWallpaperBackground(wallpaper = wallpaper, accent = accent, modifier = Modifier.fillMaxSize())
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(AppColors.Surface.copy(alpha = 0.92f))
                    .border(1.dp, AppColors.Border, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Public, null, tint = accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (connectedCount > 0) "Эфир рядом • ретрансляция через $connectedCount уз. (до 4 прыжков)"
                    else "Эфир рядом • ждём соседние телефоны…",
                    color = AppColors.TextSecondary,
                    fontSize = 12.sp
                )
            }

            if (messages.isEmpty()) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    EmptyBlock("🌐", "Общий канал пуст", "Напиши сюда — сообщение увидят все рядом и перешлют дальше по цепочке Mesh!")
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(messages, key = { it.id }) { m ->
                        Row(
                            modifier = Modifier.fillMaxWidth().animateItem(),
                            horizontalArrangement = if (m.isMine) Arrangement.End else Arrangement.Start,
                            verticalAlignment = Alignment.Bottom
                        ) {
                            if (!m.isMine) {
                                UserAvatar(m.emoji, m.colorIndex, size = 30.dp)
                                Spacer(Modifier.width(8.dp))
                            }
                            Column(
                                modifier = Modifier
                                    .widthIn(max = 270.dp)
                                    .clip(RoundedCornerShape(16.dp, 16.dp, if (m.isMine) 4.dp else 16.dp, if (m.isMine) 16.dp else 4.dp))
                                    .background(if (m.isMine) outBubble else AppColors.IncomingBubble)
                                    .border(1.dp, if (m.isMine) accent.copy(alpha = 0.28f) else AppColors.Border, RoundedCornerShape(16.dp))
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                if (!m.isMine) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(m.nickname, color = avatarColor(m.colorIndex), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                        if (m.hops > 0) {
                                            Text("через ${m.hops} уз.", color = AppColors.TextMuted, fontSize = 10.sp)
                                        }
                                    }
                                    Spacer(Modifier.height(2.dp))
                                }
                                Text(m.text, color = AppColors.TextPrimary, fontSize = 14.5.sp)
                                Text(
                                    formatTime(m.timestamp),
                                    color = AppColors.TextMuted,
                                    fontSize = 10.sp,
                                    modifier = Modifier.align(Alignment.End).padding(top = 2.dp)
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(AppColors.Surface)
                    .imePadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { if (it.length <= 280) draft = it },
                    placeholder = { Text("Кричать в эфир…", color = AppColors.TextMuted) },
                    maxLines = 3,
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
                val canSend = draft.isNotBlank()
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(if (canSend) accent else AppColors.Elevated)
                        .clickable(enabled = canSend) { onSend(draft.trim()); draft = "" },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Send, "Отправить", tint = if (canSend) Color(0xFF061314) else AppColors.TextMuted, modifier = Modifier.size(21.dp))
                }
            }
        }
    }
}

@Composable
private fun ChatsTab(peers: List<Peer>, connectedPeerIds: Set<String>, myInviteCode: String, onPeerClick: (Peer) -> Unit, onAddByInvite: (String) -> Boolean) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    val accent = LocalAccent.current
    var showAdd by remember { mutableStateOf(false) }
    var codeDraft by remember { mutableStateOf("") }
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            OutlinedButton(onClick = { clip.setText(androidx.compose.ui.text.AnnotatedString(myInviteCode)); android.widget.Toast.makeText(ctx, "Код скопирован! Отправь другу", android.widget.Toast.LENGTH_SHORT).show() }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) { Text("Мой код", color = accent, fontSize = 13.sp) }
            Button(onClick = { codeDraft = ""; showAdd = true }, colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF061314)), modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) { Text("+ По коду", fontWeight = FontWeight.Bold, fontSize = 13.sp) }
        }
        if (showAdd) {
            AlertDialog(onDismissRequest = { showAdd = false }, containerColor = AppColors.Surface, title = { Text("Добавить по коду", color = AppColors.TextPrimary) }, text = { OutlinedTextField(value = codeDraft, onValueChange = { codeDraft = it }, placeholder = { Text("airchat://…") }, maxLines = 4, modifier = Modifier.fillMaxWidth()) }, confirmButton = { TextButton(onClick = { if (onAddByInvite(codeDraft)) showAdd = false }) { Text("Добавить", color = accent) } }, dismissButton = { TextButton(onClick = { showAdd = false }) { Text("Отмена", color = AppColors.TextSecondary) } })
        }
        if (peers.isEmpty()) {
        EmptyBlock("💬", "Чатов пока нет", "Открой вкладку «Радар», найди человека рядом и нажми на него")
    } else {
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(peers, key = { it.peerId }) { peer ->
                ConversationRow(peer, peer.peerId in connectedPeerIds, onClick = { onPeerClick(peer) }, modifier = Modifier.animateItem())
            }
        }
    }
    }
}

@Composable
private fun StatusBanner(icon: ImageVector, color: Color, title: String, subtitle: String, actionLabel: String, onAction: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(color.copy(alpha = 0.1f))
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = color, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = AppColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp)
                Text(subtitle, color = AppColors.TextSecondary, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = onAction,
            colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = AppColors.Bg),
            shape = RoundedCornerShape(10.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            modifier = Modifier.align(Alignment.End).height(36.dp)
        ) { Text(actionLabel, fontWeight = FontWeight.Bold, fontSize = 13.sp) }
    }
}

@Composable
private fun DeviceCard(device: NearbyDevice, isConnecting: Boolean, onClick: () -> Unit, onWave: (() -> Unit)?, modifier: Modifier = Modifier) {
    val accent = LocalAccent.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(AppColors.Surface)
            .border(1.dp, if (device.isConnected) accent.copy(alpha = 0.45f) else if (device.isAirChatPeer) accent.copy(alpha = 0.2f) else AppColors.Border, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        UserAvatar(if (device.isAirChatPeer) device.emoji else if (device.isBonded) "🎧" else "📡", device.colorIndex, 44.dp, device.isConnected, device.isAirChatPeer)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(device.displayName, color = AppColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SignalBars(device.rssi)
                Spacer(Modifier.width(6.dp))
                Text("${device.deviceHint} • ${rssiDistanceLabel(device.rssi)}", color = if (device.isConnected) accent else AppColors.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (onWave != null) {
            IconButton(onClick = onWave, modifier = Modifier.size(36.dp)) {
                Text("👋", fontSize = 17.sp)
            }
        }
        if (isConnecting) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = accent)
        } else if (device.isAirChatPeer) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (device.isConnected) accent.copy(alpha = 0.2f) else AppColors.Elevated)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(if (device.isConnected) "Чат" else "Открыть", color = accent, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
            }
        } else {
            Text("${device.rssi} дБ", color = AppColors.TextMuted, fontSize = 11.5.sp)
        }
    }
}

@Composable
private fun ConversationRow(peer: Peer, online: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val accent = LocalAccent.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(AppColors.Surface)
            .border(1.dp, AppColors.Border, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        UserAvatar(peer.emoji, peer.colorIndex, 48.dp, online, true)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(peer.nickname, color = AppColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (peer.lastMessageTime > 0L) Text(formatTime(peer.lastMessageTime), color = if (peer.unreadCount > 0) accent else AppColors.TextMuted, fontSize = 12.sp)
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(peer.lastMessage.ifEmpty { if (online) "В сети • напиши первым" else "Офлайн • E2E 🔒" }, color = AppColors.TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (peer.unreadCount > 0) {
                    Spacer(Modifier.width(8.dp))
                    Box(modifier = Modifier.sizeIn(minWidth = 22.dp, minHeight = 22.dp).clip(CircleShape).background(accent).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                        Text(peer.unreadCount.coerceAtMost(99).toString(), color = Color(0xFF061314), fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyBlock(emoji: String, title: String, subtitle: String) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 36.dp, start = 24.dp, end = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(emoji, fontSize = 44.sp)
        Spacer(Modifier.height(12.dp))
        Text(title, color = AppColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.5.sp)
        Spacer(Modifier.height(6.dp))
        Text(subtitle, color = AppColors.TextSecondary, fontSize = 13.sp, lineHeight = 19.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileSheet(current: UserProfile, onDismiss: () -> Unit, onSave: (String, Int, String) -> Unit) {
    val accent = LocalAccent.current
    var nick by remember(current) { mutableStateOf(if (current.configured) current.nickname else "") }
    var colorIdx by remember(current) { mutableIntStateOf(current.colorIndex) }
    var emoji by remember(current) { mutableStateOf(current.emoji) }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = AppColors.Surface) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text("Твой профиль в эфире", color = AppColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AppColors.Elevated).border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(16.dp)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                UserAvatar(emoji, colorIdx, 48.dp, true, true)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(nick.trim().ifEmpty { "Твой никнейм" }, color = AppColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
                    Text("AirChat BT v3 • в сети", color = accent, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = nick, onValueChange = { if (it.length <= 20) nick = it }, label = { Text("Никнейм") }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = accent, unfocusedBorderColor = AppColors.Border, focusedTextColor = AppColors.TextPrimary, unfocusedTextColor = AppColors.TextPrimary),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AvatarPalette.indices.forEach { idx ->
                    Box(modifier = Modifier.size(30.dp).clip(CircleShape).background(avatarColor(idx)).border(if (idx == colorIdx) 2.5.dp else 0.dp, if (idx == colorIdx) Color.White else Color.Transparent, CircleShape).clickable { colorIdx = idx })
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { AvatarEmojis.take(6).forEach { e -> EmojiChoice(e, e == emoji) { emoji = e } } }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { AvatarEmojis.drop(6).forEach { e -> EmojiChoice(e, e == emoji) { emoji = e } } }
            Spacer(Modifier.height(18.dp))
            Button(
                onClick = { onSave(nick.trim().ifEmpty { "Пользователь" }, colorIdx, emoji) },
                colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF061314)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) { Text("Сохранить и выйти в эфир", fontWeight = FontWeight.Bold, fontSize = 15.sp) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(
    settings: AppSettings,
    onDismiss: () -> Unit,
    onThemeChange: (ThemeAccent) -> Unit,
    onWallpaperChange: (ChatWallpaper) -> Unit,
    onDefaultTtlChange: (Int) -> Unit,
    onSetPin: (String?) -> Unit,
    onWipeAll: () -> Unit
) {
    val accent = LocalAccent.current
    var showPinDialog by remember { mutableStateOf(false) }
    var showWipeConfirm by remember { mutableStateOf(false) }
    var newPin by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = AppColors.Surface) {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Оформление и приватность", color = AppColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)

            Text("Акцентный цвет", color = AppColors.TextSecondary, fontSize = 12.5.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ThemeAccent.entries.forEach { t ->
                    val sel = t == settings.theme
                    Box(
                        modifier = Modifier.size(38.dp).clip(CircleShape).background(Color(t.hex)).border(if (sel) 3.dp else 0.dp, if (sel) Color.White else Color.Transparent, CircleShape).clickable { onThemeChange(t) }
                    )
                }
            }

            Text("Фон чата", color = AppColors.TextSecondary, fontSize = 12.5.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChatWallpaper.entries.forEach { wp ->
                    val sel = wp == settings.wallpaper
                    Box(
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (sel) accent.copy(alpha = 0.2f) else AppColors.Elevated).border(1.dp, if (sel) accent else AppColors.Border, RoundedCornerShape(10.dp)).clickable { onWallpaperChange(wp) }.padding(horizontal = 10.dp, vertical = 7.dp)
                    ) { Text(wp.label, color = if (sel) accent else AppColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium) }
                }
            }

            Text("Таймер исчезновения (по умолчанию)", color = AppColors.TextSecondary, fontSize = 12.5.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TtlOptions.forEach { (sec, label) ->
                    val sel = sec == settings.defaultTtlSec
                    Box(
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (sel) accent.copy(alpha = 0.2f) else AppColors.Elevated).border(1.dp, if (sel) accent else AppColors.Border, RoundedCornerShape(10.dp)).clickable { onDefaultTtlChange(sec) }.padding(horizontal = 14.dp, vertical = 7.dp)
                    ) { Text(label, color = if (sel) accent else AppColors.TextSecondary, fontSize = 12.5.sp) }
                }
            }

            HorizontalDivider(color = AppColors.Border)
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Связь через интернет (ntfy.sh)", color = AppColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text(if (relayOnline) "Подключено • работает за 75+ км" else if (settings.relayEnabled) "Подключение к серверу…" else "Только Bluetooth / Mesh", color = if (relayOnline) accent else AppColors.TextMuted, fontSize = 12.sp)
                }
                Switch(checked = settings.relayEnabled, onCheckedChange = onRelayToggle)
            }
            var relayInput by remember(settings.relayUrl) { mutableStateOf(settings.relayUrl) }
            if (settings.relayEnabled) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = relayInput, onValueChange = { relayInput = it }, label = { Text("Relay URL") }, singleLine = true, modifier = Modifier.weight(1f))
                    TextButton(onClick = { onRelayUrlChange(relayInput) }) { Text("Ок", color = accent) }
                }
            }
            HorizontalDivider(color = AppColors.Border)

            Row(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(AppColors.Elevated).clickable {
                    if (settings.pinHash != null) onSetPin(null) else { newPin = ""; showPinDialog = true }
                }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Lock, null, tint = accent)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(if (settings.pinHash != null) "Отключить PIN-код" else "Установить PIN-код (4 цифры)", color = AppColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text("Защита входа в приложение", color = AppColors.TextMuted, fontSize = 12.sp)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(AppColors.Danger.copy(alpha = 0.12f)).border(1.dp, AppColors.Danger.copy(alpha = 0.35f), RoundedCornerShape(14.dp)).clickable { showWipeConfirm = true }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Warning, null, tint = AppColors.Danger)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Экстренная очистка", color = AppColors.Danger, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text("Мгновенно сотрёт все чаты, эфир и файлы", color = AppColors.TextSecondary, fontSize = 12.sp)
                }
            }
        }
    }

    if (showPinDialog) {
        AlertDialog(
            onDismissRequest = { showPinDialog = false },
            containerColor = AppColors.Surface,
            title = { Text("Новый PIN (4 цифры)", color = AppColors.TextPrimary) },
            text = {
                OutlinedTextField(
                    value = newPin,
                    onValueChange = { if (it.length <= 4 && it.all(Char::isDigit)) newPin = it },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    placeholder = { Text("Например, 1234") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(enabled = newPin.length == 4, onClick = { onSetPin(newPin); showPinDialog = false }) {
                    Text("Сохранить", color = accent)
                }
            },
            dismissButton = { TextButton(onClick = { showPinDialog = false }) { Text("Отмена", color = AppColors.TextSecondary) } }
        )
    }

    if (showWipeConfirm) {
        AlertDialog(
            onDismissRequest = { showWipeConfirm = false },
            containerColor = AppColors.Surface,
            title = { Text("Стереть вообще всё?", color = AppColors.Danger) },
            text = { Text("Все сообщения, фото, голосовые и история эфира будут удалены без восстановления.", color = AppColors.TextSecondary) },
            confirmButton = { TextButton(onClick = { showWipeConfirm = false; onWipeAll() }) { Text("Удалить всё", color = AppColors.Danger, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { showWipeConfirm = false }) { Text("Отмена", color = AppColors.TextSecondary) } }
        )
    }
}

@Composable
private fun EmojiChoice(emoji: String, selected: Boolean, onClick: () -> Unit) {
    val accent = LocalAccent.current
    Box(
        modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(if (selected) accent.copy(alpha = 0.2f) else AppColors.Elevated).border(1.dp, if (selected) accent else AppColors.Border, RoundedCornerShape(12.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Text(emoji, fontSize = 20.sp) }
}
