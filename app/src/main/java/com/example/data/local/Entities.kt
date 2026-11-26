package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "local_identity")
data class LocalIdentityEntity(
    @PrimaryKey val id: Int = 1,
    val peerId: String,
    val displayName: String,
    val bio: String = "",
    val publicKeyBase64: String,
    val fingerprint: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "peer_contacts")
data class PeerContactEntity(
    @PrimaryKey val peerId: String,
    val displayName: String,
    val bio: String = "",
    val publicKeyBase64: String,
    val fingerprint: String,
    val verified: Boolean = false,
    val lastSeenAt: Long = 0L,
    val addedAt: Long = System.currentTimeMillis(),
    val lastLanHost: String? = null,
    val lastLanPort: Int? = null
)

@Entity(
    tableName = "conversations",
    indices = [Index("lastMessageTimestamp")]
)
data class ConversationEntity(
    @PrimaryKey val conversationId: String, // peerId for 1-on-1, or "grp_..." for mesh group
    val title: String,
    val isGroup: Boolean = false,
    val peerId: String? = null, // non-null for direct 1-on-1
    val groupKeyBase64: String? = null, // AES-256 key distributed P2P for mesh groups
    val lastMessagePreview: String = "",
    val lastMessageTimestamp: Long = System.currentTimeMillis(),
    val unreadCount: Int = 0,
    val pinned: Boolean = false,
    val muted: Boolean = false
)

@Entity(
    tableName = "group_members",
    primaryKeys = ["conversationId", "peerId"]
)
data class GroupMemberEntity(
    val conversationId: String,
    val peerId: String,
    val displayName: String,
    val isAdmin: Boolean = false,
    val joinedAt: Long = System.currentTimeMillis()
)

object MessageType {
    const val TEXT = "TEXT"
    const val IMAGE = "IMAGE"
    const val VIDEO = "VIDEO"
    const val VOICE = "VOICE"
    const val FILE = "FILE"
    const val SYSTEM = "SYSTEM"
}

object MessageStatus {
    const val PENDING = "PENDING"       // Queued locally on sender device (peer offline)
    const val SENT = "SENT"             // Transmitted over P2P DataChannel
    const val DELIVERED = "DELIVERED"   // Peer verified receipt via DELIVERY_ACK
    const val READ = "READ"             // Peer opened conversation via READ_ACK
    const val FAILED = "FAILED"
}

@Entity(
    tableName = "messages",
    indices = [
        Index("conversationId"),
        Index("timestamp"),
        Index("status")
    ]
)
data class MessageEntity(
    @PrimaryKey val messageId: String,
    val conversationId: String,
    val senderPeerId: String,
    val senderName: String,
    val isOutgoing: Boolean,
    val type: String = MessageType.TEXT,
    val textContent: String = "",
    val localFilePath: String? = null,
    val fileName: String? = null,
    val fileMimeType: String? = null,
    val fileSizeBytes: Long = 0L,
    val fileSha256: String? = null,
    val mediaDurationMs: Long = 0L,
    val replyToMessageId: String? = null,
    val replyToPreview: String? = null,
    val replyToSender: String? = null,
    val reactionsJson: String = "{}", // JSON map: emoji -> list of peerIds
    val status: String = MessageStatus.PENDING,
    val isEdited: Boolean = false,
    val isDeleted: Boolean = false,
    val timestamp: Long = System.currentTimeMillis()
)
