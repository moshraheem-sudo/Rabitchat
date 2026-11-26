package com.example.data.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class ProfileDto(
    val id: String,
    val username: String? = null,
    @SerialName("display_name") val displayName: String,
    val bio: String = "",
    @SerialName("avatar_path") val avatarPath: String? = null,
    @SerialName("peer_id") val peerId: String,
    @SerialName("public_key_b64") val publicKeyB64: String,
    val fingerprint: String,
    @SerialName("is_online") val isOnline: Boolean = false,
    @SerialName("last_seen_at") val lastSeenAt: String? = null
)

@Serializable
data class UserContactDto(
    @SerialName("owner_id") val ownerId: String,
    @SerialName("contact_user_id") val contactUserId: String? = null,
    @SerialName("peer_id") val peerId: String,
    @SerialName("display_name") val displayName: String,
    val bio: String = "",
    @SerialName("public_key_b64") val publicKeyB64: String,
    val fingerprint: String,
    val verified: Boolean = false,
    val blocked: Boolean = false
)

@Serializable
data class ConversationDto(
    val id: String,
    @SerialName("client_conv_id") val clientConvId: String,
    @SerialName("is_group") val isGroup: Boolean = false,
    val title: String = "",
    @SerialName("avatar_path") val avatarPath: String? = null,
    @SerialName("created_by") val createdBy: String? = null,
    @SerialName("disappearing_seconds") val disappearingSeconds: Long = 0L,
    @SerialName("pinned_message_client_id") val pinnedMessageClientId: String? = null,
    @SerialName("last_message_at") val lastMessageAt: String? = null
)

@Serializable
data class ConversationMemberDto(
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("user_id") val userId: String,
    val role: String = "member",
    @SerialName("encrypted_group_key") val encryptedGroupKey: String? = null,
    @SerialName("key_sender_public_key_b64") val keySenderPublicKeyB64: String? = null,
    val pinned: Boolean = false,
    val muted: Boolean = false,
    @SerialName("last_read_at") val lastReadAt: String? = null
)

@Serializable
data class MessageDto(
    val id: String? = null,
    @SerialName("client_msg_id") val clientMsgId: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("sender_id") val senderId: String,
    @SerialName("sender_peer_id") val senderPeerId: String,
    @SerialName("sender_name") val senderName: String,
    @SerialName("msg_type") val msgType: String = "TEXT",
    @SerialName("encrypted_content") val encryptedContent: String,
    @SerialName("encrypted_file_meta") val encryptedFileMeta: String? = null,
    @SerialName("storage_path") val storagePath: String? = null,
    @SerialName("reply_to_client_msg_id") val replyToClientMsgId: String? = null,
    @SerialName("reactions_json") val reactionsJson: String = "{}",
    val status: String = "SENT",
    @SerialName("is_edited") val isEdited: Boolean = false,
    @SerialName("is_deleted") val isDeleted: Boolean = false,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("client_timestamp_ms") val clientTimestampMs: Long,
    @SerialName("created_at") val createdAt: String? = null
)

@Serializable
data class MessageReceiptDto(
    @SerialName("message_id") val messageId: String,
    @SerialName("user_id") val userId: String,
    @SerialName("delivered_at") val deliveredAt: String? = null,
    @SerialName("read_at") val readAt: String? = null
)

@Serializable
data class CallLogDto(
    val id: String? = null,
    @SerialName("call_id") val callId: String,
    @SerialName("conversation_id") val conversationId: String? = null,
    @SerialName("caller_id") val callerId: String,
    @SerialName("callee_id") val calleeId: String,
    @SerialName("call_type") val callType: String,
    val status: String = "initiated",
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("ended_at") val endedAt: String? = null,
    @SerialName("duration_seconds") val durationSeconds: Int = 0
)

@Serializable
data class CreateDirectConvParams(
    @SerialName("p_other_user_id") val otherUserId: String
)

@Serializable
data class CreateGroupConvParams(
    @SerialName("p_client_conv_id") val clientConvId: String,
    @SerialName("p_title") val title: String,
    @SerialName("p_member_ids") val memberIds: List<String>,
    @SerialName("p_encrypted_keys") val encryptedKeys: Map<String, String>,
    @SerialName("p_sender_pub_key") val senderPubKey: String
)

@Serializable
data class SearchProfilesParams(
    @SerialName("p_query") val query: String
)

@Serializable
data class MarkReadParams(
    @SerialName("p_conversation_id") val conversationId: String
)

@Serializable
data class SignalingBroadcastDto(
    val type: String,
    @SerialName("from_user_id") val fromUserId: String,
    @SerialName("from_peer_id") val fromPeerId: String,
    @SerialName("from_name") val fromName: String = "",
    @SerialName("from_pub_key") val fromPubKey: String = "",
    @SerialName("to_user_id") val toUserId: String,
    val sdp: String? = null,
    val candidate: String? = null,
    @SerialName("call_id") val callId: String? = null,
    val video: Boolean = false,
    val ts: Long = System.currentTimeMillis()
)

@Serializable
data class TypingBroadcastDto(
    @SerialName("conversation_uuid") val conversationUuid: String,
    @SerialName("client_conv_id") val clientConvId: String,
    @SerialName("sender_user_id") val senderUserId: String,
    @SerialName("sender_peer_id") val senderPeerId: String,
    @SerialName("is_typing") val isTyping: Boolean
)

@Serializable
data class PresenceStateDto(
    @SerialName("user_id") val userId: String,
    @SerialName("peer_id") val peerId: String = "",
    @SerialName("online_at") val onlineAt: Long = System.currentTimeMillis()
)

/**
 * Client-side E2EE cloud payload envelope stored inside messages.encrypted_content.
 * Supabase PostgreSQL never stores plaintext text or encryption keys.
 */
@Serializable
data class E2eeCloudEnvelope(
    val v: Int = 1,
    val mode: String, // "ecdh" for 1-on-1, "group_sym" for groups
    val ct: String,   // Base64 AES-256-GCM ciphertext
    val sig: String = "",
    @SerialName("sender_pub") val senderPub: String = "",
    @SerialName("media_key_b64") val mediaKeyB64: String? = null // optional per-attachment random AES-256 key wrapped inside ct
)

@Serializable
data class MessageEditPatch(
    @SerialName("encrypted_content") val encryptedContent: String,
    @SerialName("is_edited") val isEdited: Boolean = true
)

@Serializable
data class MessageDeletePatch(
    @SerialName("is_deleted") val isDeleted: Boolean = true,
    @SerialName("encrypted_content") val encryptedContent: String = "",
    @SerialName("encrypted_file_meta") val encryptedFileMeta: String? = null,
    @SerialName("storage_path") val storagePath: String? = null
)

@Serializable
data class MessageReactionsPatch(
    @SerialName("reactions_json") val reactionsJson: String
)

@Serializable
data class ProfilePresencePatch(
    @SerialName("is_online") val isOnline: Boolean,
    @SerialName("last_seen_at") val lastSeenAt: String
)

@Serializable
data class ProfileUpdatePatch(
    @SerialName("display_name") val displayName: String,
    val bio: String,
    val username: String? = null,
    @SerialName("avatar_path") val avatarPath: String? = null,
    @SerialName("peer_id") val peerId: String,
    @SerialName("public_key_b64") val publicKeyB64: String,
    val fingerprint: String
)

@Serializable
data class CallLogUpdatePatch(
    val status: String,
    @SerialName("ended_at") val endedAt: String? = null,
    @SerialName("duration_seconds") val durationSeconds: Int? = null
)

@Serializable
data class PurgeExpiredResponse(
    val purged: Int = 0
)

typealias JsonMap = Map<String, JsonElement>
