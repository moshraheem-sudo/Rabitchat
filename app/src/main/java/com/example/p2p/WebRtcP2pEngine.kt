package com.example.p2p

import android.content.Context
import android.media.AudioManager
import android.util.Base64
import com.example.data.local.UserSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

enum class PeerLinkState {
    OFFLINE,
    CONNECTING,
    ONLINE_P2P,
    ONLINE_LAN
}

enum class CallPhase {
    IDLE,
    OUTGOING,
    INCOMING,
    CONNECTED
}

data class ActiveCallState(
    val phase: CallPhase = CallPhase.IDLE,
    val peerId: String? = null,
    val peerName: String = "",
    val isVideo: Boolean = false,
    val isMuted: Boolean = false,
    val isSpeakerOn: Boolean = false,
    val isVideoEnabled: Boolean = false,
    val startedAt: Long = 0L
)

/**
 * Full real WebRTC Peer-to-Peer engine powered by io.getstream:stream-webrtc-android.
 * - Clean DataChannel-only SDP for fast, lightweight messaging & file connections
 * - Full STUN + OpenRelay TURN (4G+/Symmetric NAT traversal)
 * - Pending ICE candidate buffering (drains cleanly once remote description is set)
 * - Automatic DIRECT_SESSION re-keying for manual serverless Offer/Answer handshakes
 * - Direct P2P Audio & Video tracks for live encrypted voice and video calls
 */
class WebRtcP2pEngine(private val context: Context) {

    companion object {
        const val DIRECT_SESSION_KEY = "DIRECT_SESSION"
    }

    interface Listener {
        fun onDataChannelOpen(peerId: String)
        fun onDataChannelMessage(peerId: String, payloadJson: String)
        fun onPeerLinkChanged(peerId: String, state: PeerLinkState)
        fun onLocalIceCandidate(peerId: String, candidate: IceCandidate)
        fun onRenegotiationOffer(peerId: String, sdp: String)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var listener: Listener? = null

    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var isInitialized = false

    private val peerConnections = ConcurrentHashMap<String, PeerConnection>()
    private val dataChannels = ConcurrentHashMap<String, DataChannel>()
    private val iceGatheringWaiters = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val remoteDescReady = ConcurrentHashMap<String, Boolean>()
    private val pendingIceCandidates = ConcurrentHashMap<String, CopyOnWriteArrayList<IceCandidate>>()

    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var videoCapturer: CameraVideoCapturer? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var videoSource: VideoSource? = null

    private val _localVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val localVideoTrack: StateFlow<VideoTrack?> = _localVideoTrack.asStateFlow()

    private val _remoteVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val remoteVideoTrack: StateFlow<VideoTrack?> = _remoteVideoTrack.asStateFlow()

    private val _peerStates = MutableStateFlow<Map<String, PeerLinkState>>(emptyMap())
    val peerStates: StateFlow<Map<String, PeerLinkState>> = _peerStates.asStateFlow()

    private val _callState = MutableStateFlow(ActiveCallState())
    val callState: StateFlow<ActiveCallState> = _callState.asStateFlow()

    private val _fileTransferProgress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val fileTransferProgress: StateFlow<Map<String, Float>> = _fileTransferProgress.asStateFlow()

    @Volatile
    private var currentSettings: UserSettings = UserSettings()

    fun setListener(l: Listener) {
        listener = l
    }

    fun updateSettings(settings: UserSettings) {
        currentSettings = settings
    }

    fun getEglBaseContext(): EglBase.Context? {
        ensureInitialized()
        return eglBase?.eglBaseContext
    }

    @Synchronized
    private fun ensureInitialized(): Boolean {
        if (isInitialized && factory != null) return true
        return runCatching {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
            )
            val egl = EglBase.create()
            eglBase = egl
            val encoderFactory = DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)
            val decoderFactory = DefaultVideoDecoderFactory(egl.eglBaseContext)
            factory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(encoderFactory)
                .setVideoDecoderFactory(decoderFactory)
                .createPeerConnectionFactory()
            isInitialized = true
            true
        }.getOrDefault(false)
    }

    private fun buildIceServers(): List<PeerConnection.IceServer> {
        val list = mutableListOf<PeerConnection.IceServer>()
        val s = currentSettings
        if (s.stunServerUrl.isNotBlank()) {
            list.add(PeerConnection.IceServer.builder(s.stunServerUrl).createIceServer())
        }
        if (s.secondaryStunUrl.isNotBlank()) {
            list.add(PeerConnection.IceServer.builder(s.secondaryStunUrl).createIceServer())
        }
        list.add(PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer())

        if (s.turnServerUrl.isNotBlank()) {
            val urls = mutableListOf(s.turnServerUrl)
            // If using OpenRelay default, add TCP/80 and TLS/443 fallback ports for strict 4G+ carriers
            if (s.turnServerUrl.contains("openrelay.metered.ca")) {
                urls.add("turn:openrelay.metered.ca:80")
                urls.add("turns:openrelay.metered.ca:443")
            }
            val b = PeerConnection.IceServer.builder(urls.distinct())
            if (s.turnUsername.isNotBlank()) b.setUsername(s.turnUsername)
            if (s.turnCredential.isNotBlank()) b.setPassword(s.turnCredential)
            list.add(b.createIceServer())
        }
        return list
    }

    private fun createFreshPeerConnection(peerId: String, isLan: Boolean = false): PeerConnection? {
        closePeer(peerId, notifyOffline = false)
        if (!ensureInitialized()) return null
        val pcf = factory ?: return null

        val rtcConfig = PeerConnection.RTCConfiguration(buildIceServers()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            iceTransportsType = PeerConnection.IceTransportsType.ALL
        }

        // Mutable holder so DIRECT_SESSION can be re-keyed cleanly to the real peerId upon Answer
        val keyRef = arrayOf(peerId)

        val pc = pcf.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                val activeId = keyRef[0]
                val mapped = when (state) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> if (isLan) PeerLinkState.ONLINE_LAN else PeerLinkState.ONLINE_P2P
                    PeerConnection.IceConnectionState.CHECKING -> PeerLinkState.CONNECTING
                    PeerConnection.IceConnectionState.DISCONNECTED,
                    PeerConnection.IceConnectionState.FAILED,
                    PeerConnection.IceConnectionState.CLOSED -> PeerLinkState.OFFLINE
                    else -> PeerLinkState.CONNECTING
                }
                if (activeId != DIRECT_SESSION_KEY) {
                    updatePeerState(activeId, mapped)
                }
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit

            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
                if (state == PeerConnection.IceGatheringState.COMPLETE) {
                    iceGatheringWaiters[keyRef[0]]?.complete(Unit)
                    iceGatheringWaiters[peerId]?.complete(Unit)
                }
            }

            override fun onIceCandidate(candidate: IceCandidate) {
                val activeId = keyRef[0]
                if (activeId != DIRECT_SESSION_KEY) {
                    listener?.onLocalIceCandidate(activeId, candidate)
                }
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit

            override fun onAddStream(stream: MediaStream) {
                stream.audioTracks?.forEach { it.setEnabled(true) }
                stream.videoTracks?.firstOrNull()?.let {
                    it.setEnabled(true)
                    _remoteVideoTrack.value = it
                }
            }

            override fun onRemoveStream(stream: MediaStream) {
                _remoteVideoTrack.value = null
            }

            override fun onTrack(transceiver: RtpTransceiver?) {
                val track = transceiver?.receiver?.track()
                when (track) {
                    is AudioTrack -> track.setEnabled(true)
                    is VideoTrack -> {
                        track.setEnabled(true)
                        _remoteVideoTrack.value = track
                    }
                }
            }

            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                val track = receiver?.track()
                when (track) {
                    is AudioTrack -> track.setEnabled(true)
                    is VideoTrack -> {
                        track.setEnabled(true)
                        _remoteVideoTrack.value = track
                    }
                }
            }

            override fun onDataChannel(dc: DataChannel) {
                attachDataChannel(keyRef, dc)
            }

            override fun onRenegotiationNeeded() = Unit
        }) ?: return null

        peerConnections[peerId] = pc
        peerKeyRefs[peerId] = keyRef
        remoteDescReady[peerId] = false
        pendingIceCandidates.remove(peerId)
        if (peerId != DIRECT_SESSION_KEY) {
            updatePeerState(peerId, PeerLinkState.CONNECTING)
        }
        return pc
    }

    private val peerKeyRefs = ConcurrentHashMap<String, Array<String>>()

    private fun attachDataChannel(keyRef: Array<String>, dc: DataChannel) {
        dataChannels[keyRef[0]] = dc
        dc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit

            override fun onStateChange() {
                val activeId = keyRef[0]
                if (activeId == DIRECT_SESSION_KEY) return
                when (dc.state()) {
                    DataChannel.State.OPEN -> {
                        val current = _peerStates.value[activeId]
                        if (current != PeerLinkState.ONLINE_LAN) {
                            updatePeerState(activeId, PeerLinkState.ONLINE_P2P)
                        }
                        listener?.onDataChannelOpen(activeId)
                    }
                    DataChannel.State.CLOSED, DataChannel.State.CLOSING -> {
                        updatePeerState(activeId, PeerLinkState.OFFLINE)
                    }
                    else -> Unit
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                val activeId = keyRef[0]
                if (activeId == DIRECT_SESSION_KEY) return
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                val text = String(bytes, Charsets.UTF_8)
                listener?.onDataChannelMessage(activeId, text)
            }
        })
    }

    fun hasPendingLocalOffer(peerId: String): Boolean {
        val pc = peerConnections[peerId] ?: return false
        return pc.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER
    }

    /**
     * Creates a lightweight DataChannel-only WebRTC Offer (6x shorter than media SDP!).
     * When waitForIceGathering=true, awaits full ICE candidates for serverless QR/LAN exchange.
     */
    suspend fun createOfferSdp(
        peerId: String,
        waitForIceGathering: Boolean,
        isLan: Boolean = false
    ): String? {
        val pc = createFreshPeerConnection(peerId, isLan = isLan) ?: return null
        val keyRef = peerKeyRefs[peerId] ?: arrayOf(peerId)
        val init = DataChannel.Init().apply {
            ordered = true
            negotiated = false
        }
        val dc = pc.createDataChannel("rabit-e2ee", init) ?: return null
        attachDataChannel(keyRef, dc)

        val gatheringDeferred = CompletableDeferred<Unit>()
        iceGatheringWaiters[peerId] = gatheringDeferred

        val offerSdp = awaitCreateOffer(pc, includeMedia = false) ?: return null
        val setOk = awaitSetLocalDescription(pc, offerSdp)
        if (!setOk) return null

        if (waitForIceGathering) {
            withTimeoutOrNull(4_500L) { gatheringDeferred.await() }
        }
        return pc.localDescription?.description ?: offerSdp.description
    }

    /**
     * Accepts a remote WebRTC Offer on a FRESH PeerConnection (prevents "have-local-offer"
     * state failures that caused "Failed to build WebRTC Answer"!).
     */
    suspend fun acceptOfferAndCreateAnswer(
        peerId: String,
        remoteOfferSdp: String,
        waitForIceGathering: Boolean,
        isLan: Boolean = false
    ): String? {
        val existingPc = peerConnections[peerId]
        val isRenegotiation = existingPc != null &&
            existingPc.signalingState() == PeerConnection.SignalingState.STABLE &&
            dataChannels[peerId]?.state() == DataChannel.State.OPEN &&
            (remoteOfferSdp.contains("m=audio") || remoteOfferSdp.contains("m=video"))

        val pc = if (isRenegotiation) existingPc else createFreshPeerConnection(peerId, isLan = isLan)
        if (pc == null) return null

        val remoteSet = awaitSetRemoteDescription(
            pc,
            SessionDescription(SessionDescription.Type.OFFER, remoteOfferSdp)
        )
        if (!remoteSet) return null
        remoteDescReady[peerId] = true
        drainPendingIceCandidates(peerId, pc)

        val gatheringDeferred = CompletableDeferred<Unit>()
        iceGatheringWaiters[peerId] = gatheringDeferred

        val answerSdp = awaitCreateAnswer(pc) ?: return null
        val localSet = awaitSetLocalDescription(pc, answerSdp)
        if (!localSet) return null

        if (waitForIceGathering) {
            withTimeoutOrNull(4_500L) { gatheringDeferred.await() }
        }
        return pc.localDescription?.description ?: answerSdp.description
    }

    /**
     * Accepts a remote WebRTC Answer. If the Offer was initiated under DIRECT_SESSION,
     * seamlessly re-keys the PeerConnection and DataChannel to the peer's real Peer ID!
     */
    suspend fun acceptRemoteAnswer(peerId: String, remoteAnswerSdp: String): Boolean {
        var pc = peerConnections[peerId]
        if (pc == null && peerConnections.containsKey(DIRECT_SESSION_KEY)) {
            pc = peerConnections.remove(DIRECT_SESSION_KEY)
            if (pc != null) {
                peerConnections[peerId] = pc
                peerKeyRefs.remove(DIRECT_SESSION_KEY)?.let { ref ->
                    ref[0] = peerId
                    peerKeyRefs[peerId] = ref
                }
                dataChannels.remove(DIRECT_SESSION_KEY)?.let { dc ->
                    dataChannels[peerId] = dc
                }
                updatePeerState(peerId, PeerLinkState.CONNECTING)
            }
        }
        if (pc == null) return false
        if (pc.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
            return false
        }
        val ok = awaitSetRemoteDescription(
            pc,
            SessionDescription(SessionDescription.Type.ANSWER, remoteAnswerSdp)
        )
        if (ok) {
            remoteDescReady[peerId] = true
            drainPendingIceCandidates(peerId, pc)
        }
        return ok
    }

    fun addRemoteIceCandidate(peerId: String, candidateJson: String) {
        runCatching {
            val obj = JSONObject(candidateJson)
            val cand = IceCandidate(
                obj.optString("sdpMid", ""),
                obj.optInt("sdpMLineIndex", 0),
                obj.getString("candidate")
            )
            val pc = peerConnections[peerId]
            if (pc != null && remoteDescReady[peerId] == true) {
                pc.addIceCandidate(cand)
            } else {
                pendingIceCandidates.getOrPut(peerId) { CopyOnWriteArrayList() }.add(cand)
            }
        }
    }

    private fun drainPendingIceCandidates(peerId: String, pc: PeerConnection) {
        val queued = pendingIceCandidates.remove(peerId) ?: return
        queued.forEach { cand -> runCatching { pc.addIceCandidate(cand) } }
    }

    fun isPeerConnected(peerId: String): Boolean {
        val dc = dataChannels[peerId]
        return dc != null && dc.state() == DataChannel.State.OPEN
    }

    fun sendPacket(peerId: String, packetJson: String): Boolean {
        val dc = dataChannels[peerId] ?: return false
        if (dc.state() != DataChannel.State.OPEN) return false
        return runCatching {
            val bytes = packetJson.toByteArray(Charsets.UTF_8)
            val buf = DataChannel.Buffer(ByteBuffer.wrap(bytes), false)
            dc.send(buf)
        }.getOrDefault(false)
    }

    suspend fun sendFileChunks(
        peerId: String,
        transferId: String,
        file: File,
        chunkPacketBuilder: (chunkIndex: Int, totalChunks: Int, chunkBase64: String) -> String
    ): Boolean {
        val dc = dataChannels[peerId] ?: return false
        if (dc.state() != DataChannel.State.OPEN || !file.exists()) return false

        // 32KB raw chunk (~44KB base64+JSON) is well under WebRTC SCTP 64KB safe limit and ~2.7x faster
        val chunkSize = 32 * 1024
        val totalSize = file.length().coerceAtLeast(1L)
        val totalChunks = ((totalSize + chunkSize - 1) / chunkSize).toInt().coerceAtLeast(1)

        return runCatching {
            FileInputStream(file).use { fis ->
                val buffer = ByteArray(chunkSize)
                var index = 0
                while (true) {
                    val read = fis.read(buffer)
                    if (read <= 0) break
                    while (dc.bufferedAmount() > 1_048_576L && dc.state() == DataChannel.State.OPEN) {
                        kotlinx.coroutines.delay(15)
                    }
                    if (dc.state() != DataChannel.State.OPEN) return@runCatching false
                    val slice = if (read == buffer.size) buffer else buffer.copyOf(read)
                    val b64 = Base64.encodeToString(slice, Base64.NO_WRAP)
                    val packet = chunkPacketBuilder(index, totalChunks, b64)
                    if (!sendPacket(peerId, packet)) return@runCatching false
                    index++
                    _fileTransferProgress.update { it + (transferId to (index.toFloat() / totalChunks)) }
                }
            }
            _fileTransferProgress.update { it - transferId }
            true
        }.getOrElse {
            _fileTransferProgress.update { it - transferId }
            false
        }
    }

    fun updateTransferProgress(transferId: String, progress: Float?) {
        _fileTransferProgress.update { current ->
            if (progress == null) current - transferId else current + (transferId to progress.coerceIn(0f, 1f))
        }
    }

    // ==================== Direct P2P Voice & Video Calls ====================

    private var audioSender: org.webrtc.RtpSender? = null
    private var videoSender: org.webrtc.RtpSender? = null
    private var callPeerConnectionId: String? = null

    fun startOutgoingCall(peerId: String, peerName: String, withVideo: Boolean) {
        if (!ensureInitialized()) return
        val pc = peerConnections[peerId] ?: createFreshPeerConnection(peerId) ?: return
        callPeerConnectionId = peerId

        // Update state FIRST so audio routing switches cleanly to MODE_IN_COMMUNICATION
        _callState.value = ActiveCallState(
            phase = CallPhase.OUTGOING,
            peerId = peerId,
            peerName = peerName,
            isVideo = withVideo,
            isMuted = false,
            isSpeakerOn = withVideo,
            isVideoEnabled = withVideo,
            startedAt = System.currentTimeMillis()
        )
        configureAudioRouting(inCall = true, speakerOn = withVideo)
        attachLocalMediaTracks(pc, withVideo)
    }

    fun onIncomingCallRing(peerId: String, peerName: String, withVideo: Boolean) {
        if (_callState.value.phase != CallPhase.IDLE) return
        callPeerConnectionId = peerId
        _callState.value = ActiveCallState(
            phase = CallPhase.INCOMING,
            peerId = peerId,
            peerName = peerName,
            isVideo = withVideo,
            isMuted = false,
            isSpeakerOn = withVideo,
            isVideoEnabled = withVideo,
            startedAt = System.currentTimeMillis()
        )
    }

    /**
     * Called when Callee taps Accept (after mic/camera permissions are granted).
     * Attaches Callee's local audio/video tracks BEFORE sending CALL_ACCEPT so when Caller's
     * media SDP Offer arrives milliseconds later, Callee immediately answers with live sendrecv media!
     */
    fun acceptIncomingCall() {
        val current = _callState.value
        val peerId = current.peerId ?: return
        if (!ensureInitialized()) return
        val pc = peerConnections[peerId] ?: createFreshPeerConnection(peerId)
        callPeerConnectionId = peerId

        _callState.value = current.copy(
            phase = CallPhase.CONNECTED,
            isSpeakerOn = current.isVideo,
            isVideoEnabled = current.isVideo,
            startedAt = System.currentTimeMillis()
        )
        configureAudioRouting(inCall = true, speakerOn = current.isVideo)
        if (pc != null) {
            attachLocalMediaTracks(pc, current.isVideo)
        }
    }

    fun markCallConnected() {
        val cur = _callState.value
        if (cur.phase == CallPhase.OUTGOING) {
            _callState.value = cur.copy(
                phase = CallPhase.CONNECTED,
                startedAt = System.currentTimeMillis()
            )
            configureAudioRouting(inCall = true, speakerOn = cur.isSpeakerOn)
        }
    }

    /**
     * Step 1 of live call media setup (runs on Caller right after receiving CALL_ACCEPT):
     * Builds a fresh Media Offer with Caller's attached audio/video tracks to send over P2P DataChannel!
     */
    suspend fun createCallRenegotiationOffer(peerId: String): String? {
        if (!ensureInitialized()) return null
        val pc = peerConnections[peerId] ?: createFreshPeerConnection(peerId) ?: return null
        val isVideo = _callState.value.isVideo
        attachLocalMediaTracks(pc, isVideo)

        val offer = awaitCreateOffer(pc, includeMedia = true, includeVideo = isVideo) ?: return null
        if (!awaitSetLocalDescription(pc, offer)) return null
        return pc.localDescription?.description ?: offer.description
    }

    /**
     * Step 2 of live call media setup (runs on Callee upon receiving CALL_SDP_OFFER):
     * Ensures Callee's tracks are attached, applies Caller's Offer, and returns Callee's sendrecv Answer!
     */
    suspend fun acceptCallRenegotiationOffer(peerId: String, remoteOfferSdp: String): String? {
        if (!ensureInitialized()) return null
        val pc = peerConnections[peerId] ?: createFreshPeerConnection(peerId) ?: return null
        val isVideo = _callState.value.isVideo || remoteOfferSdp.contains("m=video")
        attachLocalMediaTracks(pc, isVideo)

        val remoteOk = awaitSetRemoteDescription(
            pc,
            SessionDescription(SessionDescription.Type.OFFER, remoteOfferSdp)
        )
        if (!remoteOk) return null
        remoteDescReady[peerId] = true
        drainPendingIceCandidates(peerId, pc)

        val answer = awaitCreateAnswer(pc) ?: return null
        if (!awaitSetLocalDescription(pc, answer)) return null
        return pc.localDescription?.description ?: answer.description
    }

    /**
     * Step 3 of live call media setup (runs on Caller upon receiving CALL_SDP_ANSWER):
     * Completes two-way DTLS-SRTP media handshake!
     */
    suspend fun acceptCallRenegotiationAnswer(peerId: String, remoteAnswerSdp: String): Boolean {
        val pc = peerConnections[peerId] ?: return false
        val ok = awaitSetRemoteDescription(
            pc,
            SessionDescription(SessionDescription.Type.ANSWER, remoteAnswerSdp)
        )
        if (ok) {
            remoteDescReady[peerId] = true
            drainPendingIceCandidates(peerId, pc)
        }
        return ok
    }

    fun toggleMute() {
        val next = !_callState.value.isMuted
        localAudioTrack?.setEnabled(!next)
        _callState.update { it.copy(isMuted = next) }
    }

    fun toggleSpeaker() {
        val next = !_callState.value.isSpeakerOn
        configureAudioRouting(inCall = _callState.value.phase != CallPhase.IDLE, speakerOn = next)
        _callState.update { it.copy(isSpeakerOn = next) }
    }

    fun toggleLocalVideo() {
        val next = !_callState.value.isVideoEnabled
        _localVideoTrack.value?.setEnabled(next)
        _callState.update { it.copy(isVideoEnabled = next) }
    }

    fun switchCamera() {
        runCatching { videoCapturer?.switchCamera(null) }
    }

    fun endCall() {
        val activePc = callPeerConnectionId?.let { peerConnections[it] }
        audioSender?.let { sender -> runCatching { activePc?.removeTrack(sender) } }
        videoSender?.let { sender -> runCatching { activePc?.removeTrack(sender) } }
        audioSender = null
        videoSender = null
        callPeerConnectionId = null

        runCatching { videoCapturer?.stopCapture() }
        runCatching { videoCapturer?.dispose() }
        videoCapturer = null
        runCatching { surfaceTextureHelper?.dispose() }
        surfaceTextureHelper = null
        runCatching { _localVideoTrack.value?.dispose() }
        _localVideoTrack.value = null
        _remoteVideoTrack.value = null
        runCatching { videoSource?.dispose() }
        videoSource = null
        runCatching { localAudioTrack?.dispose() }
        localAudioTrack = null
        runCatching { audioSource?.dispose() }
        audioSource = null
        _callState.value = ActiveCallState()
        configureAudioRouting(inCall = false, speakerOn = false)
    }

    private fun attachLocalMediaTracks(pc: PeerConnection, withVideo: Boolean) {
        val pcf = factory ?: return
        runCatching {
            if (localAudioTrack == null) {
                val audioConstraints = MediaConstraints().apply {
                    mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                    mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                    mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
                }
                audioSource = pcf.createAudioSource(audioConstraints)
                localAudioTrack = pcf.createAudioTrack("rabit_audio_${System.currentTimeMillis()}", audioSource)
                localAudioTrack?.setEnabled(!_callState.value.isMuted)
                localAudioTrack?.let { audioSender = pc.addTrack(it, listOf("rabit_stream")) }
            }
            if (withVideo && _localVideoTrack.value == null) {
                val enumerator = Camera2Enumerator(context)
                val deviceName = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
                    ?: enumerator.deviceNames.firstOrNull()
                if (deviceName != null) {
                    val capturer = enumerator.createCapturer(deviceName, null)
                    if (capturer != null) {
                        val sth = SurfaceTextureHelper.create("RabitCaptureThread", eglBase?.eglBaseContext)
                        val vs = pcf.createVideoSource(capturer.isScreencast)
                        capturer.initialize(sth, context.applicationContext, vs.capturerObserver)
                        capturer.startCapture(640, 480, 24)
                        val vt = pcf.createVideoTrack("rabit_video_${System.currentTimeMillis()}", vs)
                        vt.setEnabled(_callState.value.isVideoEnabled)
                        videoSender = pc.addTrack(vt, listOf("rabit_stream"))
                        videoCapturer = capturer
                        surfaceTextureHelper = sth
                        videoSource = vs
                        _localVideoTrack.value = vt
                    }
                }
            }
        }
    }

    private fun configureAudioRouting(inCall: Boolean, speakerOn: Boolean) {
        runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            am.mode = if (inCall) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                if (inCall) {
                    val targetType = if (speakerOn) {
                        android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    } else {
                        android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                    }
                    val device = am.availableCommunicationDevices.firstOrNull { it.type == targetType }
                    if (device != null) {
                        am.setCommunicationDevice(device)
                    }
                } else {
                    am.clearCommunicationDevice()
                }
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = inCall && speakerOn
            }
        }
    }

    private fun updatePeerState(peerId: String, state: PeerLinkState) {
        _peerStates.update { it + (peerId to state) }
        listener?.onPeerLinkChanged(peerId, state)
    }

    fun closePeer(peerId: String, notifyOffline: Boolean = true) {
        runCatching { dataChannels.remove(peerId)?.close() }
        runCatching { peerConnections.remove(peerId)?.close() }
        peerKeyRefs.remove(peerId)
        remoteDescReady.remove(peerId)
        pendingIceCandidates.remove(peerId)
        iceGatheringWaiters.remove(peerId)
        if (notifyOffline && peerId != DIRECT_SESSION_KEY) {
            updatePeerState(peerId, PeerLinkState.OFFLINE)
        }
    }

    fun shutdown() {
        endCall()
        peerConnections.keys.toList().forEach { closePeer(it) }
        runCatching { factory?.dispose() }
        factory = null
        runCatching { eglBase?.release() }
        eglBase = null
        isInitialized = false
    }

    private suspend fun awaitCreateOffer(
        pc: PeerConnection,
        includeMedia: Boolean,
        includeVideo: Boolean = includeMedia
    ): SessionDescription? {
        val deferred = CompletableDeferred<SessionDescription?>()
        val constraints = MediaConstraints().apply {
            if (includeMedia) {
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", if (includeVideo) "true" else "false"))
            }
        }
        pc.createOffer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription) { deferred.complete(sdp) }
            override fun onSetSuccess() = Unit
            override fun onCreateFailure(error: String?) { deferred.complete(null) }
            override fun onSetFailure(error: String?) = Unit
        }, constraints)
        return withTimeoutOrNull(8_000L) { deferred.await() }
    }

    private suspend fun awaitCreateAnswer(pc: PeerConnection): SessionDescription? {
        val deferred = CompletableDeferred<SessionDescription?>()
        pc.createAnswer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription) { deferred.complete(sdp) }
            override fun onSetSuccess() = Unit
            override fun onCreateFailure(error: String?) { deferred.complete(null) }
            override fun onSetFailure(error: String?) = Unit
        }, MediaConstraints())
        return withTimeoutOrNull(8_000L) { deferred.await() }
    }

    private suspend fun awaitSetLocalDescription(pc: PeerConnection, sdp: SessionDescription): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pc.setLocalDescription(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription) = Unit
            override fun onSetSuccess() { deferred.complete(true) }
            override fun onCreateFailure(error: String?) = Unit
            override fun onSetFailure(error: String?) { deferred.complete(false) }
        }, sdp)
        return withTimeoutOrNull(6_000L) { deferred.await() } ?: false
    }

    private suspend fun awaitSetRemoteDescription(pc: PeerConnection, sdp: SessionDescription): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pc.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription) = Unit
            override fun onSetSuccess() { deferred.complete(true) }
            override fun onCreateFailure(error: String?) = Unit
            override fun onSetFailure(error: String?) { deferred.complete(false) }
        }, sdp)
        return withTimeoutOrNull(6_000L) { deferred.await() } ?: false
    }
}
