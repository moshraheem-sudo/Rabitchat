package com.example.media

import android.content.Context
import android.net.Uri
import com.example.crypto.KeystoreCryptoManager
import com.example.data.local.ConversationEntity
import com.example.data.local.GroupMemberEntity
import com.example.data.local.MessageEntity
import com.example.data.local.PeerContactEntity
import com.example.data.local.RabitDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class BackupSummary(
    val peerCount: Int,
    val conversationCount: Int,
    val messageCount: Int,
    val exportedAt: Long
)

/**
 * User-controlled local encrypted backup manager (.rabitbak).
 * Uses PBKDF2-HMAC-SHA256 + AES-256-GCM; user chooses destination via Storage Access Framework.
 * Zero cloud storage involvement.
 */
class EncryptedBackupManager(
    private val context: Context,
    private val database: RabitDatabase,
    private val cryptoManager: KeystoreCryptoManager
) {

    suspend fun exportBackupToUri(uri: Uri, passphrase: String): BackupSummary =
        withContext(Dispatchers.IO) {
            require(passphrase.length >= 6) { "Passphrase must be at least 6 characters" }
            val identity = database.identityDao().getIdentity()
            val peers = database.peerDao().getAllPeers()
            val conversations = database.conversationDao().getAllConversations()
            val members = database.groupMemberDao().getAllMembers()
            val messages = database.messageDao().getAllMessages()
            val now = System.currentTimeMillis()

            val root = JSONObject().apply {
                put("version", 1)
                put("exportedAt", now)
                if (identity != null) {
                    put("identity", JSONObject().apply {
                        put("peerId", identity.peerId)
                        put("displayName", identity.displayName)
                        put("bio", identity.bio)
                        put("publicKeyBase64", identity.publicKeyBase64)
                        put("fingerprint", identity.fingerprint)
                    })
                }
                put("peers", JSONArray().apply {
                    peers.forEach { p ->
                        put(JSONObject().apply {
                            put("peerId", p.peerId)
                            put("displayName", p.displayName)
                            put("bio", p.bio)
                            put("publicKeyBase64", p.publicKeyBase64)
                            put("fingerprint", p.fingerprint)
                            put("verified", p.verified)
                            put("lastSeenAt", p.lastSeenAt)
                            put("addedAt", p.addedAt)
                        })
                    }
                })
                put("conversations", JSONArray().apply {
                    conversations.forEach { c ->
                        put(JSONObject().apply {
                            put("conversationId", c.conversationId)
                            put("title", c.title)
                            put("isGroup", c.isGroup)
                            put("peerId", c.peerId ?: JSONObject.NULL)
                            put("groupKeyBase64", c.groupKeyBase64 ?: JSONObject.NULL)
                            put("lastMessagePreview", c.lastMessagePreview)
                            put("lastMessageTimestamp", c.lastMessageTimestamp)
                            put("pinned", c.pinned)
                        })
                    }
                })
                put("groupMembers", JSONArray().apply {
                    members.forEach { m ->
                        put(JSONObject().apply {
                            put("conversationId", m.conversationId)
                            put("peerId", m.peerId)
                            put("displayName", m.displayName)
                            put("isAdmin", m.isAdmin)
                            put("joinedAt", m.joinedAt)
                        })
                    }
                })
                put("messages", JSONArray().apply {
                    messages.forEach { msg ->
                        put(JSONObject().apply {
                            put("messageId", msg.messageId)
                            put("conversationId", msg.conversationId)
                            put("senderPeerId", msg.senderPeerId)
                            put("senderName", msg.senderName)
                            put("isOutgoing", msg.isOutgoing)
                            put("type", msg.type)
                            put("textContent", msg.textContent)
                            put("fileName", msg.fileName ?: JSONObject.NULL)
                            put("fileMimeType", msg.fileMimeType ?: JSONObject.NULL)
                            put("fileSizeBytes", msg.fileSizeBytes)
                            put("fileSha256", msg.fileSha256 ?: JSONObject.NULL)
                            put("mediaDurationMs", msg.mediaDurationMs)
                            put("replyToMessageId", msg.replyToMessageId ?: JSONObject.NULL)
                            put("replyToPreview", msg.replyToPreview ?: JSONObject.NULL)
                            put("replyToSender", msg.replyToSender ?: JSONObject.NULL)
                            put("reactionsJson", msg.reactionsJson)
                            put("status", msg.status)
                            put("isEdited", msg.isEdited)
                            put("isDeleted", msg.isDeleted)
                            put("timestamp", msg.timestamp)
                        })
                    }
                })
            }

            val encrypted = cryptoManager.encryptBackupArchive(
                root.toString().toByteArray(Charsets.UTF_8),
                passphrase
            )
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(encrypted)
            } ?: error("Unable to open backup destination")

            BackupSummary(
                peerCount = peers.size,
                conversationCount = conversations.size,
                messageCount = messages.size,
                exportedAt = now
            )
        }

    suspend fun importBackupFromUri(uri: Uri, passphrase: String): BackupSummary =
        withContext(Dispatchers.IO) {
            val archiveBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Unable to read backup file")
            val plainBytes = cryptoManager.decryptBackupArchive(archiveBytes, passphrase)
            val root = JSONObject(String(plainBytes, Charsets.UTF_8))

            val peersArr = root.optJSONArray("peers") ?: JSONArray()
            for (i in 0 until peersArr.length()) {
                val p = peersArr.getJSONObject(i)
                database.peerDao().upsertPeer(
                    PeerContactEntity(
                        peerId = p.getString("peerId"),
                        displayName = p.getString("displayName"),
                        bio = p.optString("bio", ""),
                        publicKeyBase64 = p.getString("publicKeyBase64"),
                        fingerprint = p.getString("fingerprint"),
                        verified = p.optBoolean("verified", false),
                        lastSeenAt = p.optLong("lastSeenAt", 0L),
                        addedAt = p.optLong("addedAt", System.currentTimeMillis())
                    )
                )
            }

            val convsArr = root.optJSONArray("conversations") ?: JSONArray()
            for (i in 0 until convsArr.length()) {
                val c = convsArr.getJSONObject(i)
                database.conversationDao().upsertConversation(
                    ConversationEntity(
                        conversationId = c.getString("conversationId"),
                        title = c.getString("title"),
                        isGroup = c.optBoolean("isGroup", false),
                        peerId = c.optString("peerId").takeIf { it.isNotBlank() && it != "null" },
                        groupKeyBase64 = c.optString("groupKeyBase64").takeIf { it.isNotBlank() && it != "null" },
                        lastMessagePreview = c.optString("lastMessagePreview", ""),
                        lastMessageTimestamp = c.optLong("lastMessageTimestamp", System.currentTimeMillis()),
                        pinned = c.optBoolean("pinned", false)
                    )
                )
            }

            val membersArr = root.optJSONArray("groupMembers") ?: JSONArray()
            for (i in 0 until membersArr.length()) {
                val m = membersArr.getJSONObject(i)
                database.groupMemberDao().upsertMember(
                    GroupMemberEntity(
                        conversationId = m.getString("conversationId"),
                        peerId = m.getString("peerId"),
                        displayName = m.getString("displayName"),
                        isAdmin = m.optBoolean("isAdmin", false),
                        joinedAt = m.optLong("joinedAt", System.currentTimeMillis())
                    )
                )
            }

            val msgsArr = root.optJSONArray("messages") ?: JSONArray()
            for (i in 0 until msgsArr.length()) {
                val msg = msgsArr.getJSONObject(i)
                database.messageDao().upsertMessage(
                    MessageEntity(
                        messageId = msg.getString("messageId"),
                        conversationId = msg.getString("conversationId"),
                        senderPeerId = msg.getString("senderPeerId"),
                        senderName = msg.getString("senderName"),
                        isOutgoing = msg.optBoolean("isOutgoing", false),
                        type = msg.optString("type", "TEXT"),
                        textContent = msg.optString("textContent", ""),
                        fileName = msg.optString("fileName").takeIf { it.isNotBlank() && it != "null" },
                        fileMimeType = msg.optString("fileMimeType").takeIf { it.isNotBlank() && it != "null" },
                        fileSizeBytes = msg.optLong("fileSizeBytes", 0L),
                        fileSha256 = msg.optString("fileSha256").takeIf { it.isNotBlank() && it != "null" },
                        mediaDurationMs = msg.optLong("mediaDurationMs", 0L),
                        replyToMessageId = msg.optString("replyToMessageId").takeIf { it.isNotBlank() && it != "null" },
                        replyToPreview = msg.optString("replyToPreview").takeIf { it.isNotBlank() && it != "null" },
                        replyToSender = msg.optString("replyToSender").takeIf { it.isNotBlank() && it != "null" },
                        reactionsJson = msg.optString("reactionsJson", "{}"),
                        status = msg.optString("status", "DELIVERED"),
                        isEdited = msg.optBoolean("isEdited", false),
                        isDeleted = msg.optBoolean("isDeleted", false),
                        timestamp = msg.optLong("timestamp", System.currentTimeMillis())
                    )
                )
            }

            BackupSummary(
                peerCount = peersArr.length(),
                conversationCount = convsArr.length(),
                messageCount = msgsArr.length(),
                exportedAt = root.optLong("exportedAt", System.currentTimeMillis())
            )
        }
}
