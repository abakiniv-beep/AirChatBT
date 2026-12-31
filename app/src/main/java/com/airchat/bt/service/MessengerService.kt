package com.airchat.bt.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.airchat.bt.MainActivity
import com.airchat.bt.ble.BleManager
import com.airchat.bt.ble.PermissionHelper
import com.airchat.bt.data.ChatMessage
import com.airchat.bt.data.MeshMessage
import com.airchat.bt.data.MessageType
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

class MessengerService : Service() {
    private lateinit var ble: BleManager
    private lateinit var notifManager: NotificationManager
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                ble.refreshBluetoothState()
                when (state) {
                    BluetoothAdapter.STATE_ON -> ble.startAll()
                    BluetoothAdapter.STATE_OFF -> ble.stopAll()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        notifManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createChannels()
        ble = BleManager.getInstance(this)
        ble.onIncomingMessage = { msg, senderName ->
            if (isAppInForeground && activePeerId == msg.peerId) {
                ble.sendReadAck(msg.peerId, msg.id)
            } else {
                showIncomingNotification(msg, senderName)
            }
        }
        ble.onWaveReceived = { peerId, senderName ->
            vibrateBurst()
            if (!isAppInForeground || activePeerId != peerId) {
                showSimpleNotification(peerId.hashCode() + 7, senderName, "👋 Помахал(а) тебе!", peerId)
            }
        }
        ble.onMeshReceived = { mesh ->
            if (!isAppInForeground || activeTab != 1) {
                val hopText = if (mesh.hops > 0) " (через ${mesh.hops} уз.)" else ""
                showSimpleNotification(9001, "📡 Эфир • ${mesh.nickname}$hopText", mesh.text, null)
            }
        }

        ContextCompat.registerReceiver(this, btReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)

        serviceScope.launch {
            ble.connectedPeerIds.collectLatest { connected -> updateServiceNotification(connected.size) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ble.stopAll(); ble.relay.stop(); stopSelf(); return START_NOT_STICKY
        }
        promoteToForeground(ble.connectedPeerIds.value.size)
        ble.startAll()
        ble.startRelayIfEnabled()
        return START_STICKY
    }

    private fun promoteToForeground(onlineCount: Int) {
        val notif = buildServiceNotification(onlineCount)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && PermissionHelper.hasConnect(this)) {
                startForeground(SERVICE_NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else startForeground(SERVICE_NOTIF_ID, notif)
        }
    }

    private fun updateServiceNotification(onlineCount: Int) {
        if (!PermissionHelper.hasNotifications(this)) return
        notifManager.notify(SERVICE_NOTIF_ID, buildServiceNotification(onlineCount))
    }

    private fun buildServiceNotification(onlineCount: Int) = NotificationCompat.Builder(this, CHANNEL_SERVICE)
        .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
        .setContentTitle("AirChat BT v3 активен")
        .setContentText(if (onlineCount > 0) "В сети: $onlineCount • Mesh + E2E 🔒" else "Радар и Эфир работают…")
        .setOngoing(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setContentIntent(openAppIntent(null))
        .build()

    private fun showIncomingNotification(msg: ChatMessage, senderName: String) {
        val preview = when (msg.type) {
            MessageType.IMAGE -> "📷 Фотография"
            MessageType.VOICE -> "🎤 Голосовое сообщение"
            MessageType.WAVE -> "👋 Помахал(а) вам!"
            MessageType.FILE -> "📎 ${msg.fileName ?: "Файл"}"
            MessageType.TEXT -> msg.text
        }
        showSimpleNotification(msg.peerId.hashCode(), senderName, preview, msg.peerId)
    }

    private fun showSimpleNotification(id: Int, title: String, text: String, peerId: String?) {
        if (!PermissionHelper.hasNotifications(this)) return
        val notif = NotificationCompat.Builder(this, CHANNEL_MESSAGES)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setContentIntent(openAppIntent(peerId))
            .build()
        notifManager.notify(id, notif)
    }

    private fun vibrateBurst() {
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 90, 70, 140), -1))
        }
    }

    private fun openAppIntent(peerId: String?): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (peerId != null) putExtra(EXTRA_PEER_ID, peerId)
        }
        return PendingIntent.getActivity(this, peerId?.hashCode() ?: 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun createChannels() {
        notifManager.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, "Фоновая работа Bluetooth", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
        )
        notifManager.createNotificationChannel(
            NotificationChannel(CHANNEL_MESSAGES, "Входящие сообщения", NotificationManager.IMPORTANCE_HIGH).apply { enableVibration(true) }
        )
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(btReceiver) }
        ble.onIncomingMessage = null
        ble.onWaveReceived = null
        ble.onMeshReceived = null
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_SERVICE = "airchat_service"
        const val CHANNEL_MESSAGES = "airchat_messages"
        const val SERVICE_NOTIF_ID = 101
        const val ACTION_STOP = "com.airchat.bt.STOP"
        const val EXTRA_PEER_ID = "extra_peer_id"

        @Volatile var isAppInForeground: Boolean = false
        @Volatile var activePeerId: String? = null
        @Volatile var activeTab: Int = 0

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, MessengerService::class.java))
        }
    }
}
