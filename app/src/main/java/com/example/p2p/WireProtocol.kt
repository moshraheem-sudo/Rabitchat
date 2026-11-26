package com.example.p2p

import android.util.Base64
import com.example.crypto.KeystoreCryptoManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

data class PeerInvitePayload(
    val peerId: String,
    val displayName: String,
    val publicKeyBase64: String,
    val bio: String = ""
)

data class DirectHandshakePayload(
    val kind: String, // "offer" or "answer"
    val peerId: String,
    val displayName: String,
    val publicKeyBase64: String,
    val sdp: String,
    val bio: String = ""
)

sealed class ParsedRabitLink {
    data class Invite(val payload: PeerInvitePayload) : ParsedRabitLink()
    data class Offer(val payload: DirectHandshakePayload) : ParsedRabitLink()
    data class Answer(val payload: DirectHandshakePayload) : ParsedRabitLink()
}

object WirePacketType {
    const val HELLO = "HELLO"
    const val TEXT = "TEXT"
    const val EDIT = "EDIT"
    const val DELETE = "DELETE"
    const val REACTION = "REACTION"
    const val TYPING = "TYPING"
    const val DELIVERY_ACK = "DELIVERY_ACK"
    const val READ_ACK = "READ_ACK"
    const val FILE_META = "FILE_META"
    const val FILE_CHUNK = "FILE_CHUNK"
    const val FILE_DONE = "FILE_DONE"
    const val GROUP_INVITE = "GROUP_INVITE"
    const val GROUP_MSG = "GROUP_MSG"
    const val CALL_RING = "CALL_RING"
    const val CALL_ACCEPT = "CALL_ACCEPT"
    const val CALL_END = "CALL_END"
    const val CALL_SDP_OFFER = "CALL_SDP_OFFER"
    const val CALL_SDP_ANSWER = "CALL_SDP_ANSWER"
    const val DISAPPEARING_TIMER = "DISAPPEARING_TIMER"
}

object WireProtocol {
    const val PREFIX_SHORT_INVITE = "rabit://u/" // Ultra-compact ~68-char link (33-byte SEC1 pubkey + name)
    const val PREFIX_ID = "rabit://id/"          // Legacy compatible format
    const val PREFIX_OFFER = "rabit://o/"        // Compact serverless WebRTC offer
    const val PREFIX_OFFER_LEGACY = "rabit://offer/"
    const val PREFIX_ANSWER = "rabit://a/"       // Compact serverless WebRTC answer
    const val PREFIX_ANSWER_LEGACY = "rabit://answer/"

    /**
     * Produces an ultra-compact ~68-char invite link for large, instant-scan QR codes.
     * Binary layout: [33 bytes compressed EC P-256 pubkey][UTF-8 display name (max 24 bytes)]
     * Peer ID is derived deterministically from the decompressed public key!
     */
    fun encodeInvite(invite: PeerInvitePayload): String {
        return runCatching {
            val x509 = Base64.decode(invite.publicKeyBase64, Base64.NO_WRAP)
            val compressedKey = KeystoreCryptoManager.compressP256PublicKey(x509)
            val nameBytes = invite.displayName.trim().toByteArray(Charsets.UTF_8).take(24).toByteArray()
            val packed = ByteArray(compressedKey.size + nameBytes.size)
            System.arraycopy(compressedKey, 0, packed, 0, compressedKey.size)
            System.arraycopy(nameBytes, 0, packed, compressedKey.size, nameBytes.size)
            PREFIX_SHORT_INVITE + Base64.encodeToString(
                packed,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
        }.getOrElse {
            val json = JSONObject().apply {
                put("id", invite.peerId)
                put("n", invite.displayName)
                put("k", invite.publicKeyBase64)
            }.toString()
            PREFIX_ID + gzipBase64Url(json.toByteArray(Charsets.UTF_8))
        }
    }

    fun encodeHandshake(payload: DirectHandshakePayload): String {
        val compactKey = runCatching {
            val x509 = Base64.decode(payload.publicKeyBase64, Base64.NO_WRAP)
            Base64.encodeToString(
                KeystoreCryptoManager.compressP256PublicKey(x509),
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
        }.getOrElse { payload.publicKeyBase64 }

        val json = JSONObject().apply {
            put("n", payload.displayName.take(24))
            put("c", compactKey)
            put("s", payload.sdp)
        }.toString()
        val prefix = if (payload.kind == "offer") PREFIX_OFFER else PREFIX_ANSWER
        return prefix + gzipBase64Url(json.toByteArray(Charsets.UTF_8))
    }

    fun parseLink(rawInput: String): ParsedRabitLink? {
        val trimmed = rawInput.trim().replace("\n", "").replace("\r", "").replace(" ", "")
        return runCatching {
            when {
                trimmed.startsWith(PREFIX_SHORT_INVITE) -> {
                    val packed = Base64.decode(
                        trimmed.removePrefix(PREFIX_SHORT_INVITE),
                        Base64.URL_SAFE or Base64.NO_WRAP
                    )
                    require(packed.size >= 33) { "Short invite truncated" }
                    val compressedKey = packed.copyOfRange(0, 33)
                    val x509 = KeystoreCryptoManager.decompressP256PublicKeyToX509(compressedKey)
                    val peerId = KeystoreCryptoManager.derivePeerIdStatic(x509)
                    val pubB64 = Base64.encodeToString(x509, Base64.NO_WRAP)
                    val name = if (packed.size > 33) {
                        String(packed.copyOfRange(33, packed.size), Charsets.UTF_8).ifBlank { peerId.take(12) }
                    } else {
                        peerId.take(12)
                    }
                    ParsedRabitLink.Invite(
                        PeerInvitePayload(
                            peerId = peerId,
                            displayName = name,
                            publicKeyBase64 = pubB64
                        )
                    )
                }
                trimmed.startsWith(PREFIX_ID) -> {
                    val data = gunzipBase64Url(trimmed.removePrefix(PREFIX_ID))
                    val obj = JSONObject(String(data, Charsets.UTF_8))
                    ParsedRabitLink.Invite(
                        PeerInvitePayload(
                            peerId = obj.getString("id"),
                            displayName = obj.optString("n", "Peer"),
                            publicKeyBase64 = obj.getString("k"),
                            bio = obj.optString("b", "")
                        )
                    )
                }
                trimmed.startsWith(PREFIX_OFFER) -> parseCompactHandshake("offer", trimmed.removePrefix(PREFIX_OFFER))
                trimmed.startsWith(PREFIX_OFFER_LEGACY) -> parseLegacyHandshake("offer", trimmed.removePrefix(PREFIX_OFFER_LEGACY))
                trimmed.startsWith(PREFIX_ANSWER) -> parseCompactHandshake("answer", trimmed.removePrefix(PREFIX_ANSWER))
                trimmed.startsWith(PREFIX_ANSWER_LEGACY) -> parseLegacyHandshake("answer", trimmed.removePrefix(PREFIX_ANSWER_LEGACY))
                else -> null
            }
        }.getOrNull()
    }

    private fun parseCompactHandshake(kind: String, encoded: String): ParsedRabitLink {
        val data = gunzipBase64Url(encoded)
        val obj = JSONObject(String(data, Charsets.UTF_8))
        val compactKey = obj.getString("c")
        val compressed = Base64.decode(compactKey, Base64.URL_SAFE or Base64.NO_WRAP)
        val x509 = KeystoreCryptoManager.decompressP256PublicKeyToX509(compressed)
        val peerId = KeystoreCryptoManager.derivePeerIdStatic(x509)
        val pubB64 = Base64.encodeToString(x509, Base64.NO_WRAP)
        val payload = DirectHandshakePayload(
            kind = kind,
            peerId = peerId,
            displayName = obj.optString("n", peerId.take(12)),
            publicKeyBase64 = pubB64,
            sdp = obj.getString("s")
        )
        return if (kind == "offer") ParsedRabitLink.Offer(payload) else ParsedRabitLink.Answer(payload)
    }

    private fun parseLegacyHandshake(kind: String, encoded: String): ParsedRabitLink {
        val data = gunzipBase64Url(encoded)
        val obj = JSONObject(String(data, Charsets.UTF_8))
        val payload = DirectHandshakePayload(
            kind = kind,
            peerId = obj.getString("id"),
            displayName = obj.optString("n", "Peer"),
            publicKeyBase64 = obj.getString("k"),
            sdp = obj.getString("s"),
            bio = obj.optString("b", "")
        )
        return if (kind == "offer") ParsedRabitLink.Offer(payload) else ParsedRabitLink.Answer(payload)
    }

    fun gzipBase64Url(bytes: ByteArray): String {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(bytes) }
        return Base64.encodeToString(bos.toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    fun gunzipBase64Url(encoded: String): ByteArray {
        val compressed = Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_WRAP)
        GZIPInputStream(ByteArrayInputStream(compressed)).use { return it.readBytes() }
    }

    fun parseReactions(reactionsJson: String): Map<String, List<String>> {
        if (reactionsJson.isBlank() || reactionsJson == "{}") return emptyMap()
        return runCatching {
            val obj = JSONObject(reactionsJson)
            val result = linkedMapOf<String, List<String>>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val emoji = keys.next()
                val arr = obj.optJSONArray(emoji) ?: continue
                val peers = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    peers.add(arr.getString(i))
                }
                if (peers.isNotEmpty()) result[emoji] = peers
            }
            result
        }.getOrDefault(emptyMap())
    }

    fun toggleReaction(reactionsJson: String, emoji: String, actorPeerId: String): String {
        val map = parseReactions(reactionsJson).mapValues { it.value.toMutableList() }.toMutableMap()
        val list = map.getOrPut(emoji) { mutableListOf() }
        if (list.contains(actorPeerId)) {
            list.remove(actorPeerId)
            if (list.isEmpty()) map.remove(emoji)
        } else {
            list.add(actorPeerId)
        }
        val obj = JSONObject()
        map.forEach { (k, v) ->
            obj.put(k, JSONArray(v))
        }
        return obj.toString()
    }
}
