package com.airchat.bt

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.airchat.bt.ble.PermissionHelper
import com.airchat.bt.data.TypingMode
import com.airchat.bt.service.MessengerService
import com.airchat.bt.ui.AirChatTheme
import com.airchat.bt.ui.ChatScreen
import com.airchat.bt.ui.MainScreen
import com.airchat.bt.ui.PinLockScreen

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleNotificationIntent(intent)

        if (PermissionHelper.hasAllCore(this)) MessengerService.start(this)

        setContent {
            val settings by vm.settings.collectAsStateWithLifecycle()
            AirChatTheme(accent = settings.theme) {
                val profile by vm.profile.collectAsStateWithLifecycle()
                val peers by vm.peers.collectAsStateWithLifecycle()
                val messagesMap by vm.messages.collectAsStateWithLifecycle()
                val mesh by vm.meshMessages.collectAsStateWithLifecycle()
                val nearby by vm.nearbyDevices.collectAsStateWithLifecycle()
                val connected by vm.connectedPeerIds.collectAsStateWithLifecycle()
                val connecting by vm.connectingAddresses.collectAsStateWithLifecycle()
                val typingModes by vm.typingModes.collectAsStateWithLifecycle()
                val progress by vm.transferProgress.collectAsStateWithLifecycle()
                val btEnabled by vm.bluetoothEnabled.collectAsStateWithLifecycle()
                val permsGranted by vm.permissionsGranted.collectAsStateWithLifecycle()
                val isScanning by vm.isScanning.collectAsStateWithLifecycle()
                val relayOnline by vm.relayOnline.collectAsStateWithLifecycle()
                val selectedPeerId by vm.selectedPeerId.collectAsStateWithLifecycle()
                val toastMsg by vm.toastMessage.collectAsStateWithLifecycle()

                val isRec by vm.voiceRecorder.isRecording.collectAsStateWithLifecycle()
                val recMs by vm.voiceRecorder.elapsedMs.collectAsStateWithLifecycle()
                val recLevels by vm.voiceRecorder.liveLevels.collectAsStateWithLifecycle()
                val playingId by vm.voicePlayer.playingId.collectAsStateWithLifecycle()
                val voiceProg by vm.voicePlayer.progress.collectAsStateWithLifecycle()
                val voiceSpeed by vm.voicePlayer.speed.collectAsStateWithLifecycle()

                var unlocked by remember { mutableStateOf(false) }

                val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.onPermissionsUpdated() }
                val btLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.onPermissionsUpdated() }

                LaunchedEffect(toastMsg) {
                    toastMsg?.let { Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show(); vm.consumeToast() }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    val activePeer = selectedPeerId?.let { id -> peers.firstOrNull { it.peerId == id } }
                    AnimatedContent(
                        targetState = activePeer,
                        transitionSpec = {
                            if (targetState != null) {
                                (slideInHorizontally(tween(300, easing = FastOutSlowInEasing)) { it } + fadeIn(tween(240))) togetherWith
                                    (slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { -it / 4 } + fadeOut(tween(180)))
                            } else {
                                (slideInHorizontally(tween(280, easing = FastOutSlowInEasing)) { -it / 4 } + fadeIn(tween(220))) togetherWith
                                    (slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { it } + fadeOut(tween(180)))
                            }
                        },
                        label = "screen_nav"
                    ) { peer ->
                        if (peer != null) {
                            ChatScreen(
                                peer = peer,
                                messages = messagesMap[peer.peerId].orEmpty(),
                                wallpaper = settings.wallpaper,
                                defaultTtlSec = settings.defaultTtlSec,
                                online = peer.peerId in connected,
                                typingMode = typingModes[peer.peerId] ?: TypingMode.OFF,
                                transferProgress = progress,
                                isRecording = isRec,
                                recordElapsedMs = recMs,
                                recordLevels = recLevels,
                                playingVoiceId = playingId,
                                voiceProgress = voiceProg,
                                voiceSpeed = voiceSpeed,
                                onBack = { vm.closeChat() },
                                onSendText = { t, r, ttl -> vm.sendText(peer.peerId, t, r, ttl) },
                                onSendMedia = { uri, isImg, r, ttl -> vm.sendMedia(peer.peerId, uri, isImg, r, ttl) },
                                onStartVoice = { vm.startVoice(peer.peerId) },
                                onFinishVoice = { r, ttl -> vm.finishVoice(peer.peerId, r, ttl) },
                                onCancelVoice = { vm.cancelVoice(peer.peerId) },
                                onToggleVoicePlay = { id, path -> vm.voicePlayer.toggle(id, path) },
                                onCycleVoiceSpeed = { vm.voicePlayer.cycleSpeed() },
                                onSendWave = { vm.sendWave(peer.peerId) },
                                onReact = { id, em -> vm.sendReaction(peer.peerId, id, em) },
                                onEdit = { id, txt -> vm.sendEdit(peer.peerId, id, txt) },
                                onDelete = { id -> vm.sendDelete(peer.peerId, id) },
                                onPin = { id -> vm.sendPin(peer.peerId, id) },
                                onTypingChanged = { mode -> vm.sendTypingMode(peer.peerId, mode) },
                                onRetry = { vm.retryMessage(it) },
                                onReconnect = { vm.reconnectPeer(peer.peerId) },
                                onClearChat = { vm.clearChat(peer.peerId) }
                            )
                        } else {
                            MainScreen(
                                profile = profile,
                                settings = settings,
                                nearbyDevices = nearby,
                                peers = peers,
                                meshMessages = mesh,
                                connectedPeerIds = connected,
                                connectingAddresses = connecting,
                                bluetoothEnabled = btEnabled,
                                permissionsGranted = permsGranted,
                                isScanning = isScanning,
                                onTabChanged = { vm.setActiveTab(it) },
                                onRequestPermissions = { permLauncher.launch(PermissionHelper.requiredPermissions()) },
                                onEnableBluetooth = { runCatching { btLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) } },
                                onRefresh = { vm.refreshScan() },
                                onDeviceClick = { vm.onDeviceClicked(it) },
                                onWavePeer = { vm.sendWave(it) },
                                onPeerClick = { vm.openChat(it.peerId) },
                                onSendMesh = { vm.sendMesh(it) },
                                onClearMesh = { vm.clearMesh() },
                                onSaveProfile = { n, c, e -> vm.saveProfile(n, c, e) },
                                onThemeChange = { vm.updateTheme(it) },
                                onWallpaperChange = { vm.updateWallpaper(it) },
                                onDefaultTtlChange = { vm.updateDefaultTtl(it) },
                                onSetPin = { vm.setPin(it) },
                                onWipeAll = { vm.wipeAll() },
                                relayOnline = relayOnline,
                                myInviteCode = vm.myInviteCode(),
                                onAddByInvite = { vm.addContactByInvite(it) },
                                onRelayToggle = { vm.setRelayEnabled(it) },
                                onRelayUrlChange = { vm.setRelayUrl(it) }
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = settings.pinHash != null && !unlocked,
                        enter = fadeIn(tween(220)),
                        exit = fadeOut(tween(260))
                    ) {
                        PinLockScreen(onVerify = { vm.verifyPin(it) }, onSuccess = { unlocked = true })
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNotificationIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        MessengerService.isAppInForeground = true
        vm.onPermissionsUpdated()
    }

    override fun onStop() {
        MessengerService.isAppInForeground = false
        super.onStop()
    }

    private fun handleNotificationIntent(intent: Intent?) {
        intent?.getStringExtra(MessengerService.EXTRA_PEER_ID)?.let { vm.openChat(it) }
    }
}
