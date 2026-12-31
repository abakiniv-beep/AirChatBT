package com.airchat.bt.data

import java.util.UUID

object BleConstants {
    val SERVICE_UUID: UUID = UUID.fromString("d9a40001-7c2e-4f1b-9a8d-3e5c7b1f02a4")
    val RX_CHAR_UUID: UUID = UUID.fromString("d9a40002-7c2e-4f1b-9a8d-3e5c7b1f02a4")
    val TX_CHAR_UUID: UUID = UUID.fromString("d9a40003-7c2e-4f1b-9a8d-3e5c7b1f02a4")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    val SERVICE_DATA_UUID: UUID = UUID.fromString("0000f2b1-0000-1000-8000-00805f9b34fb")
    const val PROTO_VERSION = 2
    const val MAX_FILE_BYTES = 5L * 1024L * 1024L
    const val FILE_CHUNK_SIZE = 4096
    const val MESH_MAX_HOPS = 4
}

enum class MessageType { TEXT, IMAGE, FILE, VOICE, WAVE }

enum class MessageStatus { SENDING, SENT, DELIVERED, READ, FAILED }

enum class TypingMode { OFF, TYPING, VOICE }

enum class ThemeAccent(val label: String, val hex: Long, val dimHex: Long, val bubbleHex: Long) {
    TEAL("Бирюза", 0xFF2DD4BF, 0xFF115E59, 0xFF114650),
    VIOLET("Фиолет", 0xFFA78BFA, 0xFF4C1D95, 0xFF2C1F52),
    BLUE("Неон", 0xFF38BDF8, 0xFF0C4A6E, 0xFF133A54),
    PINK("Розовый", 0xFFF472B6, 0xFF831843, 0xFF4B1E38),
    AMBER("Янтарь", 0xFFFBBF24, 0xFF78350F, 0xFF463013)
}

enum class ChatWallpaper(val label: String) {
    NONE("Чистый"),
    DOTS("Точки"),
    GRID("Сетка"),
    STARS("Звёзды"),
    WAVES("Волны")
}

data class AppSettings(
    val theme: ThemeAccent = ThemeAccent.TEAL,
    val wallpaper: ChatWallpaper = ChatWallpaper.DOTS,
    val pinHash: String? = null,
    val defaultTtlSec: Int = 0
)

data class UserProfile(
    val peerId: String,
    val nickname: String,
    val colorIndex: Int,
    val emoji: String,
    val configured: Boolean
)

data class Peer(
    val peerId: String,
    val nickname: String,
    val colorIndex: Int,
    val emoji: String,
    val pubKeyB64: String,
    val safetyCode: String,
    val lastSeen: Long,
    val unreadCount: Int = 0,
    val lastMessage: String = "",
    val lastMessageTime: Long = 0L
)

data class ChatMessage(
    val id: String,
    val peerId: String,
    val isOutgoing: Boolean,
    val type: MessageType,
    val text: String,
    val filePath: String? = null,
    val fileName: String? = null,
    val mimeType: String? = null,
    val fileSize: Long = 0L,
    val timestamp: Long = System.currentTimeMillis(),
    val status: MessageStatus = MessageStatus.SENDING,
    val replyToId: String? = null,
    val reactions: Map<String, String> = emptyMap(),
    val isEdited: Boolean = false,
    val isDeleted: Boolean = false,
    val durationMs: Long = 0L,
    val waveform: String = "",
    val expiresAt: Long = 0L,
    val isPinned: Boolean = false
) {
    fun groupedReactions(): List<Pair<String, Int>> {
        val counts = LinkedHashMap<String, Int>()
        reactions.values.forEach { e -> counts[e] = (counts[e] ?: 0) + 1 }
        return counts.entries.map { it.key to it.value }
    }
}

data class MeshMessage(
    val id: String,
    val originId: String,
    val nickname: String,
    val colorIndex: Int,
    val emoji: String,
    val text: String,
    val timestamp: Long,
    val hops: Int,
    val isMine: Boolean
)

data class NearbyDevice(
    val address: String,
    val displayName: String,
    val peerId: String? = null,
    val colorIndex: Int = 0,
    val emoji: String = "⚡",
    val rssi: Int = -100,
    val isAirChatPeer: Boolean = false,
    val isBonded: Boolean = false,
    val isConnected: Boolean = false,
    val deviceHint: String = "Bluetooth",
    val lastSeen: Long = System.currentTimeMillis()
)

val AvatarPalette: List<Long> = listOf(
    0xFF2DD4BF, 0xFF3B82F6, 0xFFA78BFA, 0xFFF472B6,
    0xFFFBBF24, 0xFF10B981, 0xFFF43F5E, 0xFF38BDF8
)

val AvatarEmojis: List<String> = listOf(
    "⚡", "🦊", "🐺", "🚀", "🎧", "🔥", "🌙", "👾", "🎯", "🐻", "🌊", "🛡️"
)

val ReactionChoices: List<String> = listOf("🔥", "❤️", "👍", "😂", "🤯", "👎")

val TtlOptions: List<Pair<Int, String>> = listOf(
    0 to "Выкл",
    10 to "10с",
    60 to "1м",
    3600 to "1ч"
)
