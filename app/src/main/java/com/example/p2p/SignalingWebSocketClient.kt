package com.example.p2p

import com.example.crypto.KeystoreCryptoManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

enum class SignalingRelayStatus {
    DISABLED,
    CONNECTING,
    CONNECTED,
    DISCONNECTED
}

data class IncomingSignalEvent(
    val type: String, // "offer", "answer", "ice", "wake", "presence_ping", "peer_offline"
    val fromPeerId: String,
    val sdp: String? = null,
    val candidateJson: String? = null,
    val publicKeyBase64: String? = null,
    val displayName: String? = null
)

/**
 * Zero-Storage Ephemeral Internet Signaling Client.
 *
 * Supports TWO zero-storage modes:
 * 1. Built-in Ephemeral Relay (default, zero setup): Uses ntfy.sh WebSocket with `X-Cache: no`
 *    on opaque SHA-256 derived peer topics so ZERO bytes are ever cached on server disks.
 * 2. Custom Self-Hosted Cloudflare Worker: Uses user-provided `wss://.../signal?peerId=...`.
 *
 * STRICT PRIVACY GUARANTEE:
 * Strictly forwards ONLY ephemeral WebRTC SDP offers/answers, ICE candidates, and wake pings.
 * Message bodies, voice notes, images, videos, files, and E2EE keys NEVER pass through signaling.
 */
class SignalingWebSocketClient {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = OkHttpClient.Builder()
        .pingInterval(25, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var currentWsUrl: String = ""
    private var currentPeerId: String = ""
    private var usingBuiltInNtfy: Boolean = true
    private var listenerCallback: ((IncomingSignalEvent) -> Unit)? = null

    private val _status = MutableStateFlow(SignalingRelayStatus.DISABLED)
    val status: StateFlow<SignalingRelayStatus> = _status.asStateFlow()

    val isUsingCustomWorker: Boolean
        get() = !usingBuiltInNtfy

    fun connect(
        enabled: Boolean,
        customWorkerUrl: String,
        myPeerId: String,
        onSignalReceived: (IncomingSignalEvent) -> Unit
    ) {
        listenerCallback = onSignalReceived
        currentPeerId = myPeerId

        if (!enabled) {
            disconnect()
            _status.value = SignalingRelayStatus.DISABLED
            return
        }

        val cleanedCustom = customWorkerUrl.trim()
        val targetIsNtfy = cleanedCustom.isBlank()
        val wsUrl = if (targetIsNtfy) {
            val myTopic = KeystoreCryptoManager.deriveSignalingTopic(myPeerId)
            "wss://ntfy.sh/$myTopic/ws"
        } else {
            buildCustomWorkerWsUrl(cleanedCustom, myPeerId)
        }

        if (wsUrl == currentWsUrl &&
            (_status.value == SignalingRelayStatus.CONNECTED || _status.value == SignalingRelayStatus.CONNECTING)
        ) {
            return
        }

        disconnect()
        usingBuiltInNtfy = targetIsNtfy
        currentWsUrl = wsUrl
        openSocket(wsUrl)
    }

    private fun buildCustomWorkerWsUrl(baseUrl: String, peerId: String): String {
        val normalized = when {
            baseUrl.startsWith("wss://") || baseUrl.startsWith("ws://") -> baseUrl
            baseUrl.startsWith("https://") -> "wss://" + baseUrl.removePrefix("https://")
            baseUrl.startsWith("http://") -> "ws://" + baseUrl.removePrefix("http://")
            else -> "wss://$baseUrl"
        }.trimEnd('/')
        val pathUrl = if (normalized.endsWith("/signal")) normalized else "$normalized/signal"
        val encodedPeer = URLEncoder.encode(peerId, "UTF-8")
        return "$pathUrl?peerId=$encodedPeer"
    }

    private fun openSocket(wsUrl: String) {
        _status.value = SignalingRelayStatus.CONNECTING
        val req = Request.Builder().url(wsUrl).build()
        webSocket = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                _status.value = SignalingRelayStatus.CONNECTED
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val outer = JSONObject(text)
                    val frame: JSONObject = if (usingBuiltInNtfy) {
                        // ntfy.sh wraps messages in {"event":"message","message":"<payload>"}
                        if (outer.optString("event") != "message") return
                        val rawMsg = outer.optString("message")
                        if (rawMsg.isBlank()) return
                        val decodedStr = if (rawMsg.startsWith("z:")) {
                            decompressPayload(rawMsg.removePrefix("z:")) ?: return
                        } else {
                            rawMsg
                        }
                        JSONObject(decodedStr)
                    } else {
                        outer
                    }

                    val type = frame.optString("type")
                    val from = frame.optString("from", frame.optString("peerId"))
                    if (type.isBlank() || from.isBlank() || from == currentPeerId) return

                    if (type == "ice_batch") {
                        val arr = frame.optJSONArray("candidates") ?: return
                        for (i in 0 until arr.length()) {
                            val candStr = arr.optString(i)
                            if (candStr.isNotBlank()) {
                                listenerCallback?.invoke(
                                    IncomingSignalEvent(
                                        type = "ice",
                                        fromPeerId = from,
                                        candidateJson = candStr
                                    )
                                )
                            }
                        }
                        return
                    }

                    listenerCallback?.invoke(
                        IncomingSignalEvent(
                            type = type,
                            fromPeerId = from,
                            sdp = frame.optString("sdp").takeIf { it.isNotBlank() && it != "null" },
                            candidateJson = frame.optString("candidate").takeIf { it.isNotBlank() && it != "null" },
                            publicKeyBase64 = frame.optString("pubKey").takeIf { it.isNotBlank() && it != "null" },
                            displayName = frame.optString("displayName").takeIf { it.isNotBlank() && it != "null" }
                        )
                    )
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (_status.value != SignalingRelayStatus.DISABLED) {
                    _status.value = SignalingRelayStatus.DISCONNECTED
                    scheduleReconnect()
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (_status.value != SignalingRelayStatus.DISABLED) {
                    _status.value = SignalingRelayStatus.DISCONNECTED
                    scheduleReconnect()
                }
            }
        })
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        val url = currentWsUrl
        if (url.isBlank()) return
        reconnectJob = scope.launch {
            delay(4_000)
            if (_status.value == SignalingRelayStatus.DISCONNECTED && currentWsUrl == url) {
                openSocket(url)
            }
        }
    }

    fun sendOffer(toPeerId: String, sdp: String, myPubKey: String, myDisplayName: String): Boolean {
        return sendFrame(
            toPeerId = toPeerId,
            frame = JSONObject().apply {
                put("type", "offer")
                put("from", currentPeerId)
                put("to", toPeerId)
                put("sdp", sdp)
                put("pubKey", myPubKey)
                put("displayName", myDisplayName)
            }
        )
    }

    fun sendAnswer(toPeerId: String, sdp: String, myPubKey: String, myDisplayName: String): Boolean {
        return sendFrame(
            toPeerId = toPeerId,
            frame = JSONObject().apply {
                put("type", "answer")
                put("from", currentPeerId)
                put("to", toPeerId)
                put("sdp", sdp)
                put("pubKey", myPubKey)
                put("displayName", myDisplayName)
            }
        )
    }

    private val iceBatchQueues = java.util.concurrent.ConcurrentHashMap<String, MutableList<String>>()
    private val iceBatchJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()

    fun sendIceCandidate(toPeerId: String, sdpMid: String?, sdpMLineIndex: Int, candidate: String): Boolean {
        val candObj = JSONObject().apply {
            put("sdpMid", sdpMid ?: "")
            put("sdpMLineIndex", sdpMLineIndex)
            put("candidate", candidate)
        }.toString()

        if (!usingBuiltInNtfy) {
            return sendFrame(
                toPeerId = toPeerId,
                frame = JSONObject().apply {
                    put("type", "ice")
                    put("from", currentPeerId)
                    put("to", toPeerId)
                    put("candidate", candObj)
                }
            )
        }

        // Batch trickle ICE candidates over 250ms into a single ephemeral POST to avoid rate limits
        val queue = iceBatchQueues.getOrPut(toPeerId) { java.util.Collections.synchronizedList(mutableListOf()) }
        queue.add(candObj)
        if (iceBatchJobs[toPeerId]?.isActive != true) {
            iceBatchJobs[toPeerId] = scope.launch {
                delay(250)
                val snapshot = synchronized(queue) {
                    val copy = queue.toList()
                    queue.clear()
                    copy
                }
                if (snapshot.isNotEmpty()) {
                    val arr = org.json.JSONArray()
                    snapshot.forEach { arr.put(it) }
                    sendFrame(
                        toPeerId = toPeerId,
                        frame = JSONObject().apply {
                            put("type", "ice_batch")
                            put("from", currentPeerId)
                            put("to", toPeerId)
                            put("candidates", arr)
                        }
                    )
                }
            }
        }
        return true
    }

    fun sendWakePing(toPeerId: String): Boolean {
        return sendFrame(
            toPeerId = toPeerId,
            frame = JSONObject().apply {
                put("type", "wake")
                put("from", currentPeerId)
                put("to", toPeerId)
            }
        )
    }

    private fun sendFrame(toPeerId: String, frame: JSONObject): Boolean {
        if (_status.value == SignalingRelayStatus.DISABLED) return false
        return if (usingBuiltInNtfy) {
            // Publish ephemerally with X-Cache: no so ZERO signaling data is stored on disk
            val targetTopic = KeystoreCryptoManager.deriveSignalingTopic(toPeerId)
            val url = "https://ntfy.sh/$targetTopic"
            val rawJson = frame.toString()
            val wireText = if (rawJson.length > 1000) {
                "z:" + compressPayload(rawJson)
            } else {
                rawJson
            }
            val body = wireText.toRequestBody("text/plain; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url(url)
                .header("X-Cache", "no")
                .header("Cache", "no")
                .post(body)
                .build()
            scope.launch {
                runCatching {
                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful && resp.code >= 500) {
                            delay(600)
                            runCatching { httpClient.newCall(req).execute().close() }
                        }
                    }
                }
            }
            true
        } else {
            val ws = webSocket ?: return false
            runCatching { ws.send(frame.toString()) }.getOrDefault(false)
        }
    }

    private fun compressPayload(text: String): String {
        val baos = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(baos).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return android.util.Base64.encodeToString(
            baos.toByteArray(),
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        )
    }

    private fun decompressPayload(encoded: String): String? = runCatching {
        val bytes = android.util.Base64.decode(
            encoded,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        )
        java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(bytes)).use {
            it.readBytes().toString(Charsets.UTF_8)
        }
    }.getOrNull()

    fun disconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
        runCatching { webSocket?.close(1000, "closed") }
        webSocket = null
        currentWsUrl = ""
    }

    companion object {
        val CLOUDFLARE_WORKER_SOURCE = """
// Optional Self-Hosted Cloudflare Worker Signaling Relay
// (NOT needed by default — Rabit already includes a built-in zero-storage relay)
export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/signal") {
      const id = env.SIGNAL_HUB.idFromName("global-ephemeral-hub");
      return env.SIGNAL_HUB.get(id).fetch(request);
    }
    return new Response(JSON.stringify({ status: "ok", storage: "none" }), {
      headers: { "content-type": "application/json" }
    });
  }
};
export class SignalHub {
  constructor() { this.peers = new Map(); }
  async fetch(request) {
    const peerId = new URL(request.url).searchParams.get("peerId");
    if (!peerId) return new Response("Missing peerId", { status: 400 });
    const [client, server] = Object.values(new WebSocketPair());
    server.accept();
    this.peers.set(peerId, server);
    server.addEventListener("message", (e) => {
      try {
        const f = JSON.parse(e.data);
        if (!["offer","answer","ice","wake"].includes(f.type) || !f.to) return;
        const target = this.peers.get(f.to);
        if (target?.readyState === 1) {
          target.send(JSON.stringify({ ...f, from: peerId }));
        }
      } catch (_) {}
    });
    server.addEventListener("close", () => this.peers.delete(peerId));
    return new Response(null, { status: 101, webSocket: client });
  }
}
        """.trimIndent()
    }
}
