package com.example.data.remote

import com.example.crypto.KeystoreCryptoManager
import com.example.data.local.ConversationEntity
import com.example.data.local.LocalIdentityEntity
import com.example.data.local.MessageEntity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONObject

data class DecryptedCloudPayload(
    val text: String,
    val senderName: String,
    val replyToMessageId: String? = null,
    val replyToPreview: String? = null,
    val replyToSender: String? = null,
    val mediaKeyBase64: String? = null,
    val fileName: String? = null,
    val fileMimeType: String? = null,
    val fileSizeBytes: Long = 0L,
    val fileSha256: String? = null,
    val mediaDurationMs: Long = 0L
)

/**
 * Pure client-side E2EE codec for messages stored in Supabase PostgreSQL & Storage.
 * Guarantees Supabase never sees message plaintext, file metadata, or media encryption keys.
 */
object SupabaseE2eeCodec {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encryptMessageForCloud(
        cryptoManager: KeystoreCryptoManager,
        myId: LocalIdentityEntity,
        conv: ConversationEntity,
        remotePeerPublicKeyBase64: String?,
        msg: MessageEntity,
        mediaKeyBase64: String?
    ): Pair<String, String?>? {
        val innerJson = JSONObject().apply {
            put("text", msg.textContent)
            put("senderName", msg.senderName)
            if (msg.replyToMessageId != null) {
                put("replyId", msg.replyToMessageId)
                put("replyPreview", msg.replyToPreview ?: "")
                put("replySender", msg.replyToSender ?: "")
            }
            if (!mediaKeyBase64.isNullOrBlank()) {
                put("mediaKey", mediaKeyBase64)
            }
        }.toString()

        val metaJson = if (msg.fileName != null || msg.fileMimeType != null) {
            JSONObject().apply {
                put("msgType", msg.type)
                put("fileName", msg.fileName ?: "attachment")
                put("mimeType", msg.fileMimeType ?: "application/octet-stream")
                put("sizeBytes", msg.fileSizeBytes)
                put("sha256", msg.fileSha256 ?: "")
                put("durationMs", msg.mediaDurationMs)
                if (!mediaKeyBase64.isNullOrBlank()) {
                    put("mediaKey", mediaKeyBase64)
                }
            }.toString()
        } else null

        val (mode, ct, ctMeta) = if (!conv.isGroup) {
            val peerPub = remotePeerPublicKeyBase64 ?: return null
            val cipher = runCatching { cryptoManager.encryptForPeer(innerJson, peerPub) }.getOrNull() ?: return null
            val cipherMeta = metaJson?.let {
                runCatching { cryptoManager.encryptForPeer(it, peerPub) }.getOrNull()
            }
            Triple("ecdh", cipher, cipherMeta)
        } else {
            val gKey = conv.groupKeyBase64 ?: return null
            val cipher = runCatching { cryptoManager.encryptWithSymmetricKey(innerJson, gKey) }.getOrNull() ?: return null
            val cipherMeta = metaJson?.let {
                runCatching { cryptoManager.encryptWithSymmetricKey(it, gKey) }.getOrNull()
            }
            Triple("group_sym", cipher, cipherMeta)
        }

        val sig = runCatching {
            cryptoManager.signPayload(ct.toByteArray(Charsets.UTF_8))
        }.getOrDefault("")

        val envelope = E2eeCloudEnvelope(
            v = 1,
            mode = mode,
            ct = ct,
            sig = sig,
            senderPub = myId.publicKeyBase64
        )
        return json.encodeToString(envelope) to ctMeta
    }

    fun encryptEditedTextForCloud(
        cryptoManager: KeystoreCryptoManager,
        myId: LocalIdentityEntity,
        conv: ConversationEntity,
        remotePeerPublicKeyBase64: String?,
        newText: String,
        existingMsg: MessageEntity
    ): String? {
        val updatedMsg = existingMsg.copy(textContent = newText)
        return encryptMessageForCloud(
            cryptoManager = cryptoManager,
            myId = myId,
            conv = conv,
            remotePeerPublicKeyBase64 = remotePeerPublicKeyBase64,
            msg = updatedMsg,
            mediaKeyBase64 = null
        )?.first
    }

    fun decryptMessageFromCloud(
        cryptoManager: KeystoreCryptoManager,
        dto: MessageDto,
        conv: ConversationEntity?,
        fallbackPeerPublicKeyBase64: String?,
        myPeerId: String
    ): DecryptedCloudPayload? {
        if (dto.isDeleted) {
            return DecryptedCloudPayload(text = "", senderName = dto.senderName)
        }
        val envelope = runCatching {
            json.decodeFromString<E2eeCloudEnvelope>(dto.encryptedContent)
        }.getOrNull() ?: return null

        val verifyKey = envelope.senderPub.ifBlank { fallbackPeerPublicKeyBase64.orEmpty() }
        if (envelope.sig.isNotBlank() && verifyKey.isNotBlank()) {
            val valid = cryptoManager.verifySignature(
                envelope.ct.toByteArray(Charsets.UTF_8),
                envelope.sig,
                verifyKey
            )
            if (!valid) return null
        }

        val plainInner = when (envelope.mode) {
            "ecdh" -> {
                // If outgoing message from our own account on this device, decrypt with the peer's public key
                val peerKey = if (dto.senderPeerId == myPeerId) {
                    fallbackPeerPublicKeyBase64
                } else {
                    envelope.senderPub.ifBlank { fallbackPeerPublicKeyBase64 }
                } ?: return null
                runCatching { cryptoManager.decryptFromPeer(envelope.ct, peerKey) }.getOrNull()
            }
            "group_sym" -> {
                val gKey = conv?.groupKeyBase64 ?: return null
                runCatching { cryptoManager.decryptWithSymmetricKey(envelope.ct, gKey) }.getOrNull()
            }
            else -> null
        } ?: return null

        val innerObj = runCatching { JSONObject(plainInner) }.getOrNull() ?: return null

        var mediaKey = innerObj.optString("mediaKey").takeIf { it.isNotBlank() }
        var fileName: String? = null
        var fileMime: String? = null
        var fileSize = 0L
        var fileSha: String? = null
        var durationMs = 0L

        if (!dto.encryptedFileMeta.isNullOrBlank()) {
            val metaPlain = when (envelope.mode) {
                "ecdh" -> {
                    val peerKey = if (dto.senderPeerId == myPeerId) fallbackPeerPublicKeyBase64
                    else envelope.senderPub.ifBlank { fallbackPeerPublicKeyBase64 }
                    peerKey?.let { pk -> runCatching { cryptoManager.decryptFromPeer(dto.encryptedFileMeta, pk) }.getOrNull() }
                }
                "group_sym" -> {
                    conv?.groupKeyBase64?.let { gk ->
                        runCatching { cryptoManager.decryptWithSymmetricKey(dto.encryptedFileMeta, gk) }.getOrNull()
                    }
                }
                else -> null
            }
            if (!metaPlain.isNullOrBlank()) {
                runCatching {
                    val m = JSONObject(metaPlain)
                    fileName = m.optString("fileName").takeIf { it.isNotBlank() }
                    fileMime = m.optString("mimeType").takeIf { it.isNotBlank() }
                    fileSize = m.optLong("sizeBytes", 0L)
                    fileSha = m.optString("sha256").takeIf { it.isNotBlank() }
                    durationMs = m.optLong("durationMs", 0L)
                    if (mediaKey.isNullOrBlank()) {
                        mediaKey = m.optString("mediaKey").takeIf { it.isNotBlank() }
                    }
                }
            }
        }

        return DecryptedCloudPayload(
            text = innerObj.optString("text", ""),
            senderName = innerObj.optString("senderName", dto.senderName),
            replyToMessageId = innerObj.optString("replyId").takeIf { it.isNotBlank() },
            replyToPreview = innerObj.optString("replyPreview").takeIf { it.isNotBlank() },
            replyToSender = innerObj.optString("replySender").takeIf { it.isNotBlank() },
            mediaKeyBase64 = mediaKey,
            fileName = fileName,
            fileMimeType = fileMime,
            fileSizeBytes = fileSize,
            fileSha256 = fileSha,
            mediaDurationMs = durationMs
        )
    }

    fun wrapGroupKeyForMember(
        cryptoManager: KeystoreCryptoManager,
        groupKeyBase64: String,
        memberPublicKeyBase64: String
    ): String? {
        return runCatching {
            cryptoManager.encryptForPeer(groupKeyBase64, memberPublicKeyBase64)
        }.getOrNull()
    }

    fun unwrapGroupKeyFromMember(
        cryptoManager: KeystoreCryptoManager,
        encryptedGroupKey: String,
        senderPublicKeyBase64: String
    ): String? {
        return runCatching {
            cryptoManager.decryptFromPeer(encryptedGroupKey, senderPublicKeyBase64)
        }.getOrNull()
    }
}
