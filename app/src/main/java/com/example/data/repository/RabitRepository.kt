package com.example.data.repository

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.example.crypto.KeystoreCryptoManager
import com.example.data.local.AppPreferences
import com.example.data.local.ConversationEntity
import com.example.data.local.GroupMemberEntity
import com.example.data.local.LocalIdentityEntity
import com.example.data.local.MessageEntity
import com.example.data.local.MessageStatus
import com.example.data.local.MessageType
import com.example.data.local.PeerContactEntity
import com.example.data.local.RabitDatabase
import com.example.data.local.UserSettings
import com.example.data.remote.CloudSyncStatus
import com.example.data.remote.ConversationDto
import com.example.data.remote.MessageDto
import com.example.data.remote.ProfileDto
import com.example.data.remote.SignalingBroadcastDto
import com.example.data.remote.SupabaseAuthState
import com.example.data.remote.SupabaseConnectionStatus
import com.example.data.remote.SupabaseE2eeCodec
import com.example.data.remote.SupabaseRealtimeService
import com.example.data.remote.SupabaseRealtimeStatus
import com.example.data.remote.SupabaseSyncManager
import com.example.data.remote.TypingBroadcastDto
import com.example.media.BackupSummary
import com.example.media.EncryptedBackupManager
import com.example.media.ImportedMediaFile
import com.example.media.LocalNotificationHelper
import com.example.media.PlaybackState
import com.example.media.StorageBreakdown
import com.example.media.VaultMediaManager
import com.example.p2p.ActiveCallState
import com.example.p2p.DirectHandshakePayload
import com.example.p2p.DiscoveredLanPeer
import com.example.p2p.IncomingSignalEvent
import com.example.p2p.LanDiscoveryManager
import com.example.p2p.ParsedRabitLink
import com.example.p2p.PeerInvitePayload
import com.example.p2p.PeerLinkState
import com.example.p2p.SignalingRelayStatus
import com.example.p2p.SignalingWebSocketClient
import com.example.p2p.WebRtcP2pEngine
import com.example.p2p.WirePacketType
import com.example.p2p.WireProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.VideoTrack
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private data class IncomingFileAssembly(
    val messageId: String,
    val conversationId: String,
    val senderPeerId: String,
    val senderName: String,
    val messageType: String,
    val fileName: String,
    val mimeType: String,
    val expectedSize: Long,
    val expectedSha256: String,
    val durationMs: Long,
    val tempFile: File,
    val chunks: ConcurrentHashMap<Int, ByteArray> = ConcurrentHashMap(),
    var totalChunks: Int = 1
)

/**
 * Single source of truth coordinating:
 * - Encrypted local Room + SQLCipher storage protected by Android Keystore
 * - Direct WebRTC P2P engine (1-on-1, Mesh Groups, Chunked Files, Voice/Video Calls)
 * - Zero-server LAN mDNS discovery & Serverless Offer/Answer QR handshakes
 * - Optional stateless Cloudflare Worker signaling relay (never stores chat content)
 * - Sender-side offline message queue flushed automatically when peer reconnects
 */
class RabitRepository(
    private val context: Context,
    val cryptoManager: KeystoreCryptoManager,
    val database: RabitDatabase,
    val preferences: AppPreferences,
    val mediaManager: VaultMediaManager,
    val notificationHelper: LocalNotificationHelper,
    val backupManager: EncryptedBackupManager,
    val p2pEngine: WebRtcP2pEngine,
    val lanDiscovery: LanDiscoveryManager,
    val signalingClient: SignalingWebSocketClient,
    val supabaseSync: SupabaseSyncManager
) : WebRtcP2pEngine.Listener, SupabaseRealtimeService.Listener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val incomingFiles = ConcurrentHashMap<String, IncomingFileAssembly>()
    private val incomingPacketQueue = kotlinx.coroutines.channels.Channel<Pair<String, String>>(
        capacity = kotlinx.coroutines.channels.Channel.UNLIMITED
    )

    private val _typingPeers = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val typingPeers: StateFlow<Map<String, Boolean>> = _typingPeers.asStateFlow()

    private val _activeOpenConversationId = MutableStateFlow<String?>(null)
    private var activeCallId: String? = null

    val identityFlow: Flow<LocalIdentityEntity?> = database.identityDao().observeIdentity()
    val peersFlow: Flow<List<PeerContactEntity>> = database.peerDao().observeAllPeers()
    val conversationsFlow: Flow<List<ConversationEntity>> = database.conversationDao().observeAllConversations()
    val groupsFlow: Flow<List<ConversationEntity>> = database.conversationDao().observeGroups()
    val callLogsFlow = database.callLogDao().observeCallLogs()
    val settingsFlow: Flow<UserSettings> = preferences.settingsFlow
    val disappearingTimersFlow: Flow<Map<String, Long>> = preferences.disappearingTimersFlow
    val pinnedMessagesFlow: Flow<Map<String, String>> = preferences.pinnedMessagesFlow
    val totalMessageCountFlow: Flow<Int> = database.messageDao().observeTotalMessageCount()

    val peerLinkStates: StateFlow<Map<String, PeerLinkState>> = p2pEngine.peerStates
    val activeCallState: StateFlow<ActiveCallState> = p2pEngine.callState
    val localVideoTrack: StateFlow<VideoTrack?> = p2pEngine.localVideoTrack
    val remoteVideoTrack: StateFlow<VideoTrack?> = p2pEngine.remoteVideoTrack
    val fileTransferProgress: StateFlow<Map<String, Float>> = p2pEngine.fileTransferProgress
    val discoveredLanPeers: StateFlow<Map<String, DiscoveredLanPeer>> = lanDiscovery.discoveredPeers
    val lanDiscoveryActive: StateFlow<Boolean> = lanDiscovery.lanActive
    val signalingStatus: StateFlow<SignalingRelayStatus> = signalingClient.status
    val voicePlaybackState: StateFlow<PlaybackState> = mediaManager.playbackState
    val supabaseAuthState: StateFlow<SupabaseAuthState> = supabaseSync.authState
    val supabaseRealtimeStatus: StateFlow<SupabaseRealtimeStatus> = supabaseSync.realtimeStatus
    val supabaseSyncStatus: StateFlow<CloudSyncStatus> = supabaseSync.syncStatus
    val supabaseConnectionStatus: StateFlow<SupabaseConnectionStatus> = supabaseSync.connectionStatus
    val onlineSupabaseUsers: StateFlow<Set<String>> = supabaseSync.onlineUserIds

    init {
        p2pEngine.setListener(this)
        supabaseSync.realtimeService.setListener(this)
        supabaseSync.setIncomingMessageCallback { entity, settings ->
            if (_activeOpenConversationId.value == entity.conversationId) {
                if (settings.readReceiptsEnabled) {
                    database.conversationDao().getConversation(entity.conversationId)?.remoteConversationId?.let { uuid ->
                        supabaseSync.chatService.markConversationRead(uuid)
                    }
                }
            } else {
                database.conversationDao().incrementUnread(entity.conversationId)
                notificationHelper.showIncomingMessageNotification(
                    conversationId = entity.conversationId,
                    senderName = entity.senderName,
                    previewText = entity.textContent.ifBlank { entity.fileName ?: entity.type },
                    zeroContentMode = settings.zeroContentNotifications
                )
            }
        }
        observeRuntimeConfiguration()
        observeSupabaseSessionAndPresence()
        startOrderedPacketProcessor()
        startDisappearingMessageCleaner()
    }

    private fun observeSupabaseSessionAndPresence() {
        scope.launch {
            supabaseSync.authState.collect { auth ->
                when (auth) {
                    is SupabaseAuthState.SignedIn -> {
                        val id = database.identityDao().getIdentity()
                        if (id != null) {
                            supabaseSync.syncIdentityAndStartRealtime(
                                userId = auth.userId,
                                email = auth.email,
                                displayName = id.displayName,
                                bio = id.bio,
                                username = id.username
                            )
                        }
                    }
                    is SupabaseAuthState.SignedOut -> {
                        supabaseSync.realtimeService.stopSession()
                    }
                    else -> Unit
                }
            }
        }
        scope.launch {
            supabaseSync.onlineUserIds.collect { onlineIds ->
                val allPeers = database.peerDao().getAllPeers()
                allPeers.forEach { p ->
                    val uid = p.supabaseUserId ?: return@forEach
                    val nowOnline = onlineIds.contains(uid)
                    if (p.isOnline != nowOnline) {
                        database.peerDao().updateOnlineByUserId(uid, nowOnline)
                    }
                }
            }
        }
    }

    /**
     * Strictly FIFO single-consumer processor for incoming WebRTC DataChannel packets.
     * Guarantees FILE_META -> FILE_CHUNK[0..N] -> FILE_DONE execute in exact arrival order
     * so ZERO image bytes or trailing voice-note chunks are ever dropped by thread races!
     */
    private fun startOrderedPacketProcessor() {
        scope.launch {
            for ((peerId, payloadJson) in incomingPacketQueue) {
                processOrderedDataChannelPacket(peerId, payloadJson)
            }
        }
    }

    private fun startDisappearingMessageCleaner() {
        scope.launch {
            while (true) {
                delay(15_000L)
                runCatching {
                    val timers = disappearingTimersFlow.first()
                    val now = System.currentTimeMillis()
                    timers.forEach { (convId, seconds) ->
                        if (seconds > 0L) {
                            val cutoff = now - (seconds * 1000L)
                            val expired = database.messageDao().getExpiredMessages(convId, cutoff)
                            if (expired.isNotEmpty()) {
                                expired.forEach { msg ->
                                    msg.localFilePath?.let { runCatching { File(it).delete() } }
                                }
                                database.messageDao().deleteExpiredMessages(convId, cutoff)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun observeRuntimeConfiguration() {
        scope.launch {
            settingsFlow.collect { settings ->
                runCatching {
                    p2pEngine.updateSettings(settings)
                    val id = database.identityDao().getIdentity()
                    if (id != null) {
                        syncDiscoveryAndSignaling(id, settings)
                    }
                }
            }
        }
    }

    private fun syncDiscoveryAndSignaling(identity: LocalIdentityEntity, settings: UserSettings) {
        if (settings.lanDiscoveryEnabled) {
            if (!lanDiscovery.lanActive.value) {
                lanDiscovery.start(
                    peerId = identity.peerId,
                    displayName = identity.displayName,
                    publicKeyBase64 = identity.publicKeyBase64,
                    onIncomingLanOffer = { offer -> handleIncomingDirectOffer(offer, isLan = true) }
                )
            }
        } else {
            lanDiscovery.stop()
        }

        signalingClient.connect(
            enabled = settings.internetRelayEnabled,
            customWorkerUrl = settings.signalingWorkerUrl,
            myPeerId = identity.peerId,
            onSignalReceived = { event -> scope.launch { handleIncomingSignal(event) } }
        )
    }

    // ==================== Identity (Zero Phone Number) ====================

    suspend fun createLocalIdentity(displayName: String, bio: String): LocalIdentityEntity {
        val keys = cryptoManager.createOrLoadIdentityKeys()
        val entity = LocalIdentityEntity(
            id = 1,
            peerId = keys.peerId,
            displayName = displayName.trim(),
            bio = bio.trim(),
            publicKeyBase64 = keys.publicKeyBase64,
            fingerprint = keys.fingerprint,
            createdAt = System.currentTimeMillis()
        )
        database.identityDao().upsertIdentity(entity)
        val settings = settingsFlow.first()
        syncDiscoveryAndSignaling(entity, settings)
        return entity
    }

    suspend fun updateProfile(displayName: String, bio: String, username: String? = null) {
        val current = database.identityDao().getIdentity() ?: return
        val updated = current.copy(
            displayName = displayName.trim(),
            bio = bio.trim(),
            username = username?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: current.username
        )
        database.identityDao().upsertIdentity(updated)
        val uid = supabaseSync.authService.currentUserId()
        if (!uid.isNullOrBlank()) {
            supabaseSync.syncIdentityAndStartRealtime(
                userId = uid,
                email = updated.email,
                displayName = updated.displayName,
                bio = updated.bio,
                username = updated.username
            )
        }
        val settings = settingsFlow.first()
        if (settings.lanDiscoveryEnabled) {
            lanDiscovery.start(
                peerId = updated.peerId,
                displayName = updated.displayName,
                publicKeyBase64 = updated.publicKeyBase64,
                onIncomingLanOffer = { offer -> handleIncomingDirectOffer(offer, isLan = true) }
            )
        }
    }

    // ==================== Supabase Auth & Cloud Account ====================

    suspend fun supabaseSignUp(
        email: String,
        password: String,
        displayName: String,
        bio: String,
        username: String?
    ): Result<String?> {
        val local = database.identityDao().getIdentity() ?: createLocalIdentity(displayName, bio)
        val res = supabaseSync.authService.signUpWithEmail(
            email = email,
            password = password,
            displayName = displayName,
            username = username,
            peerId = local.peerId,
            publicKeyBase64 = local.publicKeyBase64,
            fingerprint = local.fingerprint
        )
        val userId = res.getOrNull()
        if (!userId.isNullOrBlank()) {
            supabaseSync.syncIdentityAndStartRealtime(
                userId = userId,
                email = email.trim(),
                displayName = displayName.trim(),
                bio = bio.trim(),
                username = username?.trim()?.lowercase()
            )
        }
        return res
    }

    suspend fun supabaseSignIn(email: String, password: String): Result<String> {
        val res = supabaseSync.authService.signInWithEmail(email, password)
        val userId = res.getOrNull()
        if (!userId.isNullOrBlank()) {
            val remoteProfile = supabaseSync.chatService.getProfileById(userId)
            val existing = database.identityDao().getIdentity()
            val name = remoteProfile?.displayName ?: existing?.displayName ?: email.substringBefore("@")
            val bio = remoteProfile?.bio ?: existing?.bio.orEmpty()
            val uname = remoteProfile?.username ?: existing?.username
            supabaseSync.syncIdentityAndStartRealtime(
                userId = userId,
                email = email.trim(),
                displayName = name,
                bio = bio,
                username = uname
            )
        }
        return res
    }

    suspend fun supabaseSendPasswordReset(email: String): Result<Unit> =
        supabaseSync.authService.sendPasswordReset(email)

    suspend fun supabaseSignOut(): Result<Unit> {
        val uid = supabaseSync.authService.currentUserId()
        if (!uid.isNullOrBlank()) {
            supabaseSync.chatService.updatePresence(uid, online = false)
        }
        supabaseSync.realtimeService.stopSession()
        val res = supabaseSync.authService.signOut()
        database.identityDao().getIdentity()?.let { id ->
            database.identityDao().upsertIdentity(
                id.copy(supabaseUserId = null, email = null)
            )
        }
        return res
    }

    suspend fun searchSupabaseProfiles(query: String): Result<List<ProfileDto>> =
        supabaseSync.chatService.searchProfiles(query)

    suspend fun addSupabaseProfileContact(profile: ProfileDto): ConversationEntity =
        supabaseSync.addRemoteProfileAsContact(profile)

    suspend fun syncSupabaseNow() {
        supabaseSync.syncAllFromServer()
        supabaseSync.syncUnsyncedOutgoingMessages()
    }

    suspend fun checkSupabaseConnection(): SupabaseConnectionStatus =
        supabaseSync.checkServerConnection()

    suspend fun uploadMyAvatar(uri: Uri): Result<String> {
        val uid = supabaseSync.authService.currentUserId()
            ?: return Result.failure(IllegalStateException("Sign in to upload avatar"))
        val imported = mediaManager.importFromUri(uri, "IMAGE")
        val bytes = File(imported.localPath).readBytes()
        val res = supabaseSync.storageService.uploadAvatar(uid, bytes)
        res.onSuccess { remotePath ->
            database.identityDao().getIdentity()?.let { id ->
                val updated = id.copy(avatarLocalPath = imported.localPath, avatarRemotePath = remotePath)
                database.identityDao().upsertIdentity(updated)
                supabaseSync.chatService.upsertOwnProfile(
                    ProfileDto(
                        id = uid,
                        username = updated.username,
                        displayName = updated.displayName,
                        bio = updated.bio,
                        avatarPath = remotePath,
                        peerId = updated.peerId,
                        publicKeyB64 = updated.publicKeyBase64,
                        fingerprint = updated.fingerprint,
                        isOnline = true
                    )
                )
            }
        }
        return res
    }

    suspend fun buildMyInviteLink(): String? {
        val id = database.identityDao().getIdentity() ?: return null
        return WireProtocol.encodeInvite(
            PeerInvitePayload(
                peerId = id.peerId,
                displayName = id.displayName,
                publicKeyBase64 = id.publicKeyBase64,
                bio = id.bio
            )
        )
    }

    // ==================== Contacts & Handshakes ====================

    suspend fun addOrUpdateContact(
        peerId: String,
        displayName: String,
        publicKeyBase64: String,
        bio: String = "",
        lanHost: String? = null,
        lanPort: Int? = null
    ): ConversationEntity {
        val fingerprint = cryptoManager.formatFingerprintFromBase64(publicKeyBase64)
        val existingPeer = database.peerDao().getPeer(peerId)
        val peer = PeerContactEntity(
            peerId = peerId,
            displayName = displayName.ifBlank { existingPeer?.displayName ?: peerId.take(12) },
            bio = bio.ifBlank { existingPeer?.bio ?: "" },
            publicKeyBase64 = publicKeyBase64,
            fingerprint = fingerprint,
            verified = existingPeer?.verified ?: false,
            lastSeenAt = existingPeer?.lastSeenAt ?: 0L,
            addedAt = existingPeer?.addedAt ?: System.currentTimeMillis(),
            lastLanHost = lanHost ?: existingPeer?.lastLanHost,
            lastLanPort = lanPort ?: existingPeer?.lastLanPort
        )
        database.peerDao().upsertPeer(peer)

        val existingConv = database.conversationDao().getConversation(peerId)
        val conv = existingConv?.copy(title = peer.displayName) ?: ConversationEntity(
            conversationId = peerId,
            title = peer.displayName,
            isGroup = false,
            peerId = peerId,
            lastMessagePreview = "",
            lastMessageTimestamp = System.currentTimeMillis()
        )
        database.conversationDao().upsertConversation(conv)
        return conv
    }

    suspend fun togglePeerVerified(peerId: String) {
        val peer = database.peerDao().getPeer(peerId) ?: return
        database.peerDao().setVerified(peerId, !peer.verified)
    }

    suspend fun processScannedOrPastedLink(rawLink: String): Result<String> {
        val parsed = WireProtocol.parseLink(rawLink)
            ?: return Result.failure(IllegalArgumentException("Invalid Rabit invite or handshake link"))
        val myId = database.identityDao().getIdentity()
            ?: return Result.failure(IllegalStateException("Identity not created"))

        return when (parsed) {
            is ParsedRabitLink.Invite -> {
                if (parsed.payload.peerId == myId.peerId) {
                    return Result.failure(IllegalArgumentException("Cannot add your own Peer ID"))
                }
                addOrUpdateContact(
                    peerId = parsed.payload.peerId,
                    displayName = parsed.payload.displayName,
                    publicKeyBase64 = parsed.payload.publicKeyBase64,
                    bio = parsed.payload.bio
                )
                // If signaling relay is connected, initiate automatic P2P WebRTC handshake right away
                if (signalingStatus.value == SignalingRelayStatus.CONNECTED) {
                    connectViaSignaling(parsed.payload.peerId)
                }
                Result.success("ADDED:${parsed.payload.peerId}")
            }
            is ParsedRabitLink.Offer -> {
                val answer = handleIncomingDirectOffer(parsed.payload, isLan = false)
                    ?: return Result.failure(IllegalStateException("Failed to build WebRTC Answer"))
                val encodedAnswer = WireProtocol.encodeHandshake(answer)
                Result.success("ANSWER:$encodedAnswer")
            }
            is ParsedRabitLink.Answer -> {
                addOrUpdateContact(
                    peerId = parsed.payload.peerId,
                    displayName = parsed.payload.displayName,
                    publicKeyBase64 = parsed.payload.publicKeyBase64,
                    bio = parsed.payload.bio
                )
                val ok = p2pEngine.acceptRemoteAnswer(parsed.payload.peerId, parsed.payload.sdp)
                if (ok) Result.success("CONNECTED:${parsed.payload.peerId}")
                else Result.failure(IllegalStateException("No matching local offer pending for this peer"))
            }
        }
    }

    /**
     * Serverless zero-infrastructure P2P Offer generation (contains full STUN+Host ICE candidates).
     */
    suspend fun createServerlessOfferForPeer(targetPeerId: String): String? {
        val myId = database.identityDao().getIdentity() ?: return null
        val sdp = p2pEngine.createOfferSdp(targetPeerId, waitForIceGathering = true, isLan = false)
            ?: return null
        return WireProtocol.encodeHandshake(
            DirectHandshakePayload(
                kind = "offer",
                peerId = myId.peerId,
                displayName = myId.displayName,
                publicKeyBase64 = myId.publicKeyBase64,
                sdp = sdp,
                bio = myId.bio
            )
        )
    }

    /**
     * Connects automatically to a peer discovered over local Wi-Fi / LAN using mDNS + local TCP SDP exchange.
     */
    suspend fun connectToLanPeer(lanPeer: DiscoveredLanPeer): Boolean {
        val myId = database.identityDao().getIdentity() ?: return false
        addOrUpdateContact(
            peerId = lanPeer.peerId,
            displayName = lanPeer.displayName,
            publicKeyBase64 = lanPeer.publicKeyBase64,
            lanHost = lanPeer.host,
            lanPort = lanPeer.port
        )
        val offerSdp = p2pEngine.createOfferSdp(lanPeer.peerId, waitForIceGathering = true, isLan = true)
            ?: return false
        val offerPayload = DirectHandshakePayload(
            kind = "offer",
            peerId = myId.peerId,
            displayName = myId.displayName,
            publicKeyBase64 = myId.publicKeyBase64,
            sdp = offerSdp,
            bio = myId.bio
        )
        val answer = lanDiscovery.exchangeOfferOverLan(lanPeer.host, lanPeer.port, offerPayload)
            ?: return false
        return p2pEngine.acceptRemoteAnswer(lanPeer.peerId, answer.sdp)
    }

    /**
     * Initiates P2P connection via Cloudflare Worker signaling relay AND/OR Supabase Realtime signaling.
     */
    suspend fun connectViaSignaling(targetPeerId: String): Boolean {
        val myId = database.identityDao().getIdentity() ?: return false
        val offerSdp = p2pEngine.createOfferSdp(targetPeerId, waitForIceGathering = false, isLan = false)
            ?: return false

        var sentAny = false
        if (signalingStatus.value == SignalingRelayStatus.CONNECTED) {
            sentAny = signalingClient.sendOffer(
                toPeerId = targetPeerId,
                sdp = offerSdp,
                myPubKey = myId.publicKeyBase64,
                myDisplayName = myId.displayName
            )
        }
        val peer = database.peerDao().getPeer(targetPeerId)
        val myUid = supabaseSync.authService.currentUserId()
        if (!myUid.isNullOrBlank() && !peer?.supabaseUserId.isNullOrBlank()) {
            val rtOk = supabaseSync.realtimeService.sendSignalingFrame(
                targetUserId = peer!!.supabaseUserId!!,
                frame = SignalingBroadcastDto(
                    type = "offer",
                    fromUserId = myUid,
                    fromPeerId = myId.peerId,
                    fromName = myId.displayName,
                    fromPubKey = myId.publicKeyBase64,
                    toUserId = peer.supabaseUserId!!,
                    sdp = offerSdp
                )
            )
            if (rtOk) sentAny = true
        }
        return sentAny
    }

    private suspend fun handleIncomingDirectOffer(
        offer: DirectHandshakePayload,
        isLan: Boolean
    ): DirectHandshakePayload? {
        val myId = database.identityDao().getIdentity() ?: return null
        addOrUpdateContact(
            peerId = offer.peerId,
            displayName = offer.displayName,
            publicKeyBase64 = offer.publicKeyBase64,
            bio = offer.bio
        )
        val answerSdp = p2pEngine.acceptOfferAndCreateAnswer(
            peerId = offer.peerId,
            remoteOfferSdp = offer.sdp,
            waitForIceGathering = true,
            isLan = isLan
        ) ?: return null
        return DirectHandshakePayload(
            kind = "answer",
            peerId = myId.peerId,
            displayName = myId.displayName,
            publicKeyBase64 = myId.publicKeyBase64,
            sdp = answerSdp,
            bio = myId.bio
        )
    }

    private suspend fun handleIncomingSignal(event: IncomingSignalEvent) {
        val myId = database.identityDao().getIdentity() ?: return
        when (event.type) {
            "offer" -> {
                val sdp = event.sdp ?: return
                if (!event.publicKeyBase64.isNullOrBlank()) {
                    addOrUpdateContact(
                        peerId = event.fromPeerId,
                        displayName = event.displayName ?: event.fromPeerId.take(12),
                        publicKeyBase64 = event.publicKeyBase64
                    )
                }
                // Deterministic WebRTC glare resolution: if BOTH phones sent an offer at the same instant,
                // the peer with lexicographically larger ID yields politely and answers; the other waits.
                if (p2pEngine.hasPendingLocalOffer(event.fromPeerId) && myId.peerId < event.fromPeerId) {
                    return
                }
                val answerSdp = p2pEngine.acceptOfferAndCreateAnswer(
                    peerId = event.fromPeerId,
                    remoteOfferSdp = sdp,
                    waitForIceGathering = false,
                    isLan = false
                ) ?: return
                signalingClient.sendAnswer(
                    toPeerId = event.fromPeerId,
                    sdp = answerSdp,
                    myPubKey = myId.publicKeyBase64,
                    myDisplayName = myId.displayName
                )
            }
            "answer" -> {
                val sdp = event.sdp ?: return
                p2pEngine.acceptRemoteAnswer(event.fromPeerId, sdp)
            }
            "ice" -> {
                val cand = event.candidateJson ?: return
                p2pEngine.addRemoteIceCandidate(event.fromPeerId, cand)
            }
            "wake" -> {
                val peer = database.peerDao().getPeer(event.fromPeerId)
                if (peer != null && !p2pEngine.isPeerConnected(event.fromPeerId)) {
                    connectViaSignaling(event.fromPeerId)
                }
            }
        }
    }

    // ==================== Decentralized Mesh Groups ====================

    suspend fun createMeshGroup(title: String, memberPeerIds: List<String>): ConversationEntity {
        val myId = database.identityDao().getIdentity() ?: error("Identity required")
        val groupId = "grp_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val groupKey = cryptoManager.generateRandomSymmetricKeyBase64()
        val now = System.currentTimeMillis()

        val conv = ConversationEntity(
            conversationId = groupId,
            title = title.trim(),
            isGroup = true,
            peerId = null,
            groupKeyBase64 = groupKey,
            lastMessagePreview = "",
            lastMessageTimestamp = now
        )
        database.conversationDao().upsertConversation(conv)

        val members = mutableListOf(
            GroupMemberEntity(
                conversationId = groupId,
                peerId = myId.peerId,
                displayName = myId.displayName,
                isAdmin = true,
                joinedAt = now
            )
        )
        memberPeerIds.distinct().forEach { pid ->
            val p = database.peerDao().getPeer(pid)
            if (p != null) {
                members.add(
                    GroupMemberEntity(
                        conversationId = groupId,
                        peerId = p.peerId,
                        displayName = p.displayName,
                        isAdmin = false,
                        joinedAt = now
                    )
                )
            }
        }
        database.groupMemberDao().upsertMembers(members)

        // Distribute encrypted group invite directly over each connected peer's E2EE channel
        val membersArray = JSONArray().apply {
            members.forEach { m ->
                put(JSONObject().apply {
                    put("peerId", m.peerId)
                    put("displayName", m.displayName)
                    put("isAdmin", m.isAdmin)
                })
            }
        }
        val inviteInner = JSONObject().apply {
            put("groupId", groupId)
            put("title", conv.title)
            put("groupKey", groupKey)
            put("members", membersArray)
        }.toString()

        members.filter { it.peerId != myId.peerId }.forEach { member ->
            sendEncryptedDirectPacket(
                targetPeerId = member.peerId,
                packetType = WirePacketType.GROUP_INVITE,
                messageId = UUID.randomUUID().toString(),
                conversationId = groupId,
                plainPayloadJson = inviteInner
            )
        }
        return conv
    }

    // ==================== Messaging (Text, Reply, Edit, Delete, Reactions, Media, Outbox) ====================

    fun observeConversation(conversationId: String): Flow<ConversationEntity?> =
        database.conversationDao().observeConversation(conversationId)

    fun observeMessages(conversationId: String): Flow<List<MessageEntity>> =
        database.messageDao().observeMessages(conversationId)

    fun observeGroupMembers(conversationId: String): Flow<List<GroupMemberEntity>> =
        database.groupMemberDao().observeMembers(conversationId)

    fun searchLocalMessages(query: String): Flow<List<MessageEntity>> =
        database.messageDao().searchMessages(query)

    fun setActiveConversation(conversationId: String?) {
        _activeOpenConversationId.value = conversationId
        if (conversationId != null) {
            scope.launch {
                database.conversationDao().clearUnread(conversationId)
                val settings = settingsFlow.first()
                val conv = database.conversationDao().getConversation(conversationId)
                if (conv != null) {
                    if (settings.readReceiptsEnabled && !conv.remoteConversationId.isNullOrBlank()) {
                        supabaseSync.chatService.markConversationRead(conv.remoteConversationId)
                        supabaseSync.realtimeService.joinConversationRoom(conv.remoteConversationId)
                    }
                    if (!conv.isGroup && conv.peerId != null) {
                        if (p2pEngine.isPeerConnected(conv.peerId)) {
                            if (settings.readReceiptsEnabled) {
                                sendEncryptedDirectPacket(
                                    targetPeerId = conv.peerId,
                                    packetType = WirePacketType.READ_ACK,
                                    messageId = UUID.randomUUID().toString(),
                                    conversationId = conversationId,
                                    plainPayloadJson = JSONObject().put("readAt", System.currentTimeMillis()).toString()
                                )
                            }
                        } else {
                            // Automatically establish direct P2P channel when opening chat
                            val lanPeer = discoveredLanPeers.value[conv.peerId]
                            if (lanPeer != null) {
                                connectToLanPeer(lanPeer)
                            } else if (signalingStatus.value == SignalingRelayStatus.CONNECTED ||
                                supabaseRealtimeStatus.value == SupabaseRealtimeStatus.CONNECTED
                            ) {
                                connectViaSignaling(conv.peerId)
                            }
                        }
                    }
                }
            }
        }
    }

    suspend fun sendTextMessage(
        conversationId: String,
        text: String,
        replyTo: MessageEntity? = null
    ) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        val myId = database.identityDao().getIdentity() ?: return
        val conv = database.conversationDao().getConversation(conversationId) ?: return
        val msgId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()

        val msg = MessageEntity(
            messageId = msgId,
            conversationId = conversationId,
            senderPeerId = myId.peerId,
            senderName = myId.displayName,
            isOutgoing = true,
            type = MessageType.TEXT,
            textContent = cleaned,
            replyToMessageId = replyTo?.messageId,
            replyToPreview = replyTo?.let { it.textContent.ifBlank { it.fileName ?: it.type } },
            replyToSender = replyTo?.senderName,
            status = MessageStatus.PENDING,
            timestamp = now
        )
        database.messageDao().upsertMessage(msg)
        database.conversationDao().updateLastMessage(conversationId, cleaned, now)

        deliverOutgoingMessage(conv, msg)
    }

    suspend fun sendMediaAttachment(
        conversationId: String,
        imported: ImportedMediaFile,
        messageType: String,
        caption: String = "",
        replyTo: MessageEntity? = null
    ) {
        val myId = database.identityDao().getIdentity() ?: return
        val conv = database.conversationDao().getConversation(conversationId) ?: return
        val file = File(imported.localPath)
        val sha = if (file.exists()) cryptoManager.sha256Hex(file.readBytes()) else null
        val msgId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()

        val msg = MessageEntity(
            messageId = msgId,
            conversationId = conversationId,
            senderPeerId = myId.peerId,
            senderName = myId.displayName,
            isOutgoing = true,
            type = messageType,
            textContent = caption,
            localFilePath = imported.localPath,
            fileName = imported.fileName,
            fileMimeType = imported.mimeType,
            fileSizeBytes = imported.sizeBytes,
            fileSha256 = sha,
            mediaDurationMs = imported.durationMs,
            replyToMessageId = replyTo?.messageId,
            replyToPreview = replyTo?.let { it.textContent.ifBlank { it.fileName ?: it.type } },
            replyToSender = replyTo?.senderName,
            status = MessageStatus.PENDING,
            timestamp = now
        )
        database.messageDao().upsertMessage(msg)
        val preview = when (messageType) {
            MessageType.IMAGE -> "📷 ${caption.ifBlank { imported.fileName }}"
            MessageType.VIDEO -> "🎥 ${caption.ifBlank { imported.fileName }}"
            MessageType.VOICE -> "🎤 ${formatDurationShort(imported.durationMs)}"
            else -> "📎 ${imported.fileName}"
        }
        database.conversationDao().updateLastMessage(conversationId, preview, now)

        deliverOutgoingMessage(conv, msg)
    }

    suspend fun importAndSendMedia(
        conversationId: String,
        uri: Uri,
        typeHint: String?,
        replyTo: MessageEntity? = null
    ) {
        val imported = mediaManager.importFromUri(uri, typeHint)
        val resolvedType = typeHint ?: when {
            imported.mimeType.startsWith("image/") -> MessageType.IMAGE
            imported.mimeType.startsWith("video/") -> MessageType.VIDEO
            imported.mimeType.startsWith("audio/") -> MessageType.VOICE
            else -> MessageType.FILE
        }
        sendMediaAttachment(conversationId, imported, resolvedType, replyTo = replyTo)
    }

    suspend fun editMessage(messageId: String, newText: String) {
        val cleaned = newText.trim()
        if (cleaned.isEmpty()) return
        val msg = database.messageDao().getMessage(messageId) ?: return
        if (!msg.isOutgoing) return
        database.messageDao().editMessageText(messageId, cleaned)
        val conv = database.conversationDao().getConversation(msg.conversationId) ?: return
        val payload = JSONObject().apply {
            put("targetMsgId", messageId)
            put("newText", cleaned)
        }.toString()
        fanOutControlPacket(conv, WirePacketType.EDIT, payload)

        if (!supabaseSync.authService.currentUserId().isNullOrBlank()) {
            val myId = database.identityDao().getIdentity()
            val peer = conv.peerId?.let { database.peerDao().getPeer(it) }
            if (myId != null) {
                val enc = SupabaseE2eeCodec.encryptEditedTextForCloud(
                    cryptoManager, myId, conv, peer?.publicKeyBase64, cleaned, msg
                )
                if (enc != null) {
                    supabaseSync.chatService.updateMessageEdit(messageId, enc)
                }
            }
        }
    }

    suspend fun deleteMessage(messageId: String) {
        val msg = database.messageDao().getMessage(messageId) ?: return
        msg.localFilePath?.let { runCatching { File(it).delete() } }
        database.messageDao().softDeleteMessage(messageId)
        val conv = database.conversationDao().getConversation(msg.conversationId) ?: return
        if (msg.isOutgoing) {
            val payload = JSONObject().put("targetMsgId", messageId).toString()
            fanOutControlPacket(conv, WirePacketType.DELETE, payload)
            if (!supabaseSync.authService.currentUserId().isNullOrBlank()) {
                supabaseSync.chatService.softDeleteMessage(messageId)
            }
        }
    }

    suspend fun toggleReaction(messageId: String, emoji: String) {
        val myId = database.identityDao().getIdentity() ?: return
        val msg = database.messageDao().getMessage(messageId) ?: return
        val updatedJson = WireProtocol.toggleReaction(msg.reactionsJson, emoji, myId.peerId)
        database.messageDao().updateReactions(messageId, updatedJson)
        val conv = database.conversationDao().getConversation(msg.conversationId) ?: return
        val payload = JSONObject().apply {
            put("targetMsgId", messageId)
            put("emoji", emoji)
        }.toString()
        fanOutControlPacket(conv, WirePacketType.REACTION, payload)
        if (!supabaseSync.authService.currentUserId().isNullOrBlank()) {
            supabaseSync.chatService.updateMessageReactions(messageId, updatedJson)
        }
    }

    fun sendTypingIndicator(conversationId: String, isTyping: Boolean) {
        scope.launch {
            val settings = settingsFlow.first()
            if (!settings.typingIndicatorsEnabled) return@launch
            val conv = database.conversationDao().getConversation(conversationId) ?: return@launch
            val payload = JSONObject().put("typing", isTyping).toString()
            fanOutControlPacket(conv, WirePacketType.TYPING, payload)

            val myUid = supabaseSync.authService.currentUserId()
            val myId = database.identityDao().getIdentity()
            val convUuid = conv.remoteConversationId
            if (!myUid.isNullOrBlank() && myId != null && !convUuid.isNullOrBlank()) {
                supabaseSync.realtimeService.sendTypingBroadcast(
                    TypingBroadcastDto(
                        conversationUuid = convUuid,
                        clientConvId = conv.conversationId,
                        senderUserId = myUid,
                        senderPeerId = myId.peerId,
                        isTyping = isTyping
                    )
                )
            }
        }
    }

    suspend fun togglePinConversation(conversationId: String) {
        val conv = database.conversationDao().getConversation(conversationId) ?: return
        database.conversationDao().setPinned(conversationId, !conv.pinned)
    }

    suspend fun deleteConversation(conversationId: String) {
        database.messageDao().deleteConversationMessages(conversationId)
        database.groupMemberDao().deleteGroupMembers(conversationId)
        database.conversationDao().deleteConversation(conversationId)
    }

    suspend fun setDisappearingTimer(conversationId: String, seconds: Long) {
        preferences.setDisappearingTimer(conversationId, seconds)
        val conv = database.conversationDao().getConversation(conversationId) ?: return
        fanOutControlPacket(
            conv = conv,
            type = WirePacketType.DISAPPEARING_TIMER,
            payloadJson = JSONObject().put("seconds", seconds).toString()
        )
    }

    suspend fun setPinnedMessage(conversationId: String, messageId: String?) {
        preferences.setPinnedMessage(conversationId, messageId)
    }

    suspend fun saveImageToGallery(localPath: String, displayName: String?): Boolean {
        return mediaManager.saveImageToGallery(localPath, displayName)
    }

    // ==================== Direct P2P Calls ====================

    fun startDirectCall(peerId: String, peerName: String, withVideo: Boolean) {
        val callId = UUID.randomUUID().toString()
        activeCallId = callId
        p2pEngine.startOutgoingCall(peerId, peerName, withVideo)
        scope.launch {
            supabaseSync.recordCallLog(
                callId = callId,
                conversationId = peerId,
                peerId = peerId,
                peerName = peerName,
                callType = if (withVideo) "video" else "audio",
                direction = "outgoing",
                status = "initiated"
            )
            if (!p2pEngine.isPeerConnected(peerId)) {
                connectViaSignaling(peerId)
                repeat(15) {
                    if (p2pEngine.isPeerConnected(peerId)) return@repeat
                    delay(200L)
                }
            }
            val sentP2p = sendEncryptedDirectPacket(
                targetPeerId = peerId,
                packetType = WirePacketType.CALL_RING,
                messageId = UUID.randomUUID().toString(),
                conversationId = peerId,
                plainPayloadJson = JSONObject().put("video", withVideo).put("callId", callId).toString()
            )
            // Also notify callee via Supabase Realtime private signaling channel
            val myUid = supabaseSync.authService.currentUserId()
            val myId = database.identityDao().getIdentity()
            val peerUid = database.peerDao().getPeer(peerId)?.supabaseUserId
            if (!myUid.isNullOrBlank() && myId != null && !peerUid.isNullOrBlank()) {
                supabaseSync.realtimeService.sendSignalingFrame(
                    targetUserId = peerUid,
                    frame = SignalingBroadcastDto(
                        type = "call_ring",
                        fromUserId = myUid,
                        fromPeerId = myId.peerId,
                        fromName = myId.displayName,
                        fromPubKey = myId.publicKeyBase64,
                        toUserId = peerUid,
                        callId = callId,
                        video = withVideo
                    )
                )
            }
            if (!sentP2p && peerUid.isNullOrBlank() && signalingStatus.value == SignalingRelayStatus.CONNECTED) {
                signalingClient.sendWakePing(peerId)
            }
        }
    }

    fun acceptDirectCall() {
        val peerId = activeCallState.value.peerId ?: return
        p2pEngine.acceptIncomingCall()
        scope.launch {
            activeCallId?.let { cid ->
                supabaseSync.chatService.updateCallLog(cid, status = "connected")
            }
            sendEncryptedDirectPacket(
                targetPeerId = peerId,
                packetType = WirePacketType.CALL_ACCEPT,
                messageId = UUID.randomUUID().toString(),
                conversationId = peerId,
                plainPayloadJson = JSONObject().put("accepted", true).toString()
            )
            val myUid = supabaseSync.authService.currentUserId()
            val myId = database.identityDao().getIdentity()
            val peerUid = database.peerDao().getPeer(peerId)?.supabaseUserId
            if (!myUid.isNullOrBlank() && myId != null && !peerUid.isNullOrBlank()) {
                supabaseSync.realtimeService.sendSignalingFrame(
                    targetUserId = peerUid,
                    frame = SignalingBroadcastDto(
                        type = "call_accept",
                        fromUserId = myUid,
                        fromPeerId = myId.peerId,
                        fromName = myId.displayName,
                        toUserId = peerUid,
                        callId = activeCallId
                    )
                )
            }
        }
    }

    fun endDirectCall() {
        val snapshot = activeCallState.value
        val peerId = snapshot.peerId
        val durationSec = if (snapshot.startedAt > 0L) {
            ((System.currentTimeMillis() - snapshot.startedAt) / 1000L).toInt().coerceAtLeast(0)
        } else 0
        val cid = activeCallId
        activeCallId = null
        p2pEngine.endCall()
        if (peerId != null) {
            scope.launch {
                if (cid != null) {
                    supabaseSync.chatService.updateCallLog(
                        callId = cid,
                        status = "ended",
                        endedAt = java.time.Instant.now().toString(),
                        durationSeconds = durationSec
                    )
                }
                sendEncryptedDirectPacket(
                    targetPeerId = peerId,
                    packetType = WirePacketType.CALL_END,
                    messageId = UUID.randomUUID().toString(),
                    conversationId = peerId,
                    plainPayloadJson = JSONObject().put("ended", true).toString()
                )
                val myUid = supabaseSync.authService.currentUserId()
                val myId = database.identityDao().getIdentity()
                val peerUid = database.peerDao().getPeer(peerId)?.supabaseUserId
                if (!myUid.isNullOrBlank() && myId != null && !peerUid.isNullOrBlank()) {
                    supabaseSync.realtimeService.sendSignalingFrame(
                        targetUserId = peerUid,
                        frame = SignalingBroadcastDto(
                            type = "call_end",
                            fromUserId = myUid,
                            fromPeerId = myId.peerId,
                            toUserId = peerUid,
                            callId = cid
                        )
                    )
                }
            }
        }
    }

    fun getEglBaseContext(): EglBase.Context? = p2pEngine.getEglBaseContext()

    // ==================== Delivery & Outbox Engine ====================

    private suspend fun deliverOutgoingMessage(conv: ConversationEntity, msg: MessageEntity) {
        // 1. Always push client-side encrypted copy to Supabase when authenticated (guarantees async delivery)
        val cloudSynced = if (!supabaseSync.authService.currentUserId().isNullOrBlank()) {
            supabaseSync.syncOutgoingMessage(conv, msg)
        } else false

        // 2. Also deliver directly over live P2P DataChannel when peer is connected
        if (!conv.isGroup) {
            val targetPeerId = conv.peerId ?: return
            if (!p2pEngine.isPeerConnected(targetPeerId)) {
                if (!cloudSynced) {
                    if (signalingClient.status.value == SignalingRelayStatus.CONNECTED &&
                        !p2pEngine.hasPendingLocalOffer(targetPeerId)
                    ) {
                        scope.launch { connectViaSignaling(targetPeerId) }
                    } else {
                        signalingClient.sendWakePing(targetPeerId)
                    }
                }
                return
            }
            val delivered = if (msg.type == MessageType.TEXT) {
                val payload = buildTextPayloadJson(msg)
                sendEncryptedDirectPacket(
                    targetPeerId = targetPeerId,
                    packetType = WirePacketType.TEXT,
                    messageId = msg.messageId,
                    conversationId = conv.conversationId,
                    plainPayloadJson = payload
                )
            } else {
                sendEncryptedFileDirect(targetPeerId, conv.conversationId, msg)
            }
            if (delivered) {
                database.messageDao().updateStatus(msg.messageId, MessageStatus.SENT)
            }
        } else {
            val myId = database.identityDao().getIdentity() ?: return
            val groupKey = conv.groupKeyBase64 ?: return
            val members = database.groupMemberDao().getMembers(conv.conversationId)
                .filter { it.peerId != myId.peerId }
            var anySent = false
            val innerText = buildTextPayloadJson(msg)
            val groupCipher = cryptoManager.encryptWithSymmetricKey(innerText, groupKey)
            val groupWrap = JSONObject().apply {
                put("groupId", conv.conversationId)
                put("senderName", msg.senderName)
                put("groupCipher", groupCipher)
            }.toString()

            members.forEach { member ->
                if (p2pEngine.isPeerConnected(member.peerId)) {
                    val sent = if (msg.type == MessageType.TEXT) {
                        sendEncryptedDirectPacket(
                            targetPeerId = member.peerId,
                            packetType = WirePacketType.GROUP_MSG,
                            messageId = msg.messageId,
                            conversationId = conv.conversationId,
                            plainPayloadJson = groupWrap
                        )
                    } else {
                        sendEncryptedFileDirect(member.peerId, conv.conversationId, msg)
                    }
                    if (sent) anySent = true
                }
            }
            if (anySent) {
                database.messageDao().updateStatus(msg.messageId, MessageStatus.SENT)
            }
        }
    }

    private suspend fun flushPendingOutboxForPeer(peerId: String) {
        val conv = database.conversationDao().getConversation(peerId)
        if (conv != null) {
            val pending = database.messageDao().getPendingOutgoingMessages(peerId)
            for (msg in pending) {
                deliverOutgoingMessage(conv, msg)
            }
        }
        // Also flush any pending group messages for groups this peer belongs to
        val allPending = database.messageDao().getAllPendingOutgoingMessages()
        for (msg in allPending) {
            if (msg.conversationId.startsWith("grp_")) {
                val members = database.groupMemberDao().getMembers(msg.conversationId)
                if (members.any { it.peerId == peerId }) {
                    val gConv = database.conversationDao().getConversation(msg.conversationId) ?: continue
                    deliverOutgoingMessage(gConv, msg)
                }
            }
        }
    }

    private suspend fun sendEncryptedDirectPacket(
        targetPeerId: String,
        packetType: String,
        messageId: String,
        conversationId: String,
        plainPayloadJson: String
    ): Boolean {
        val myId = database.identityDao().getIdentity() ?: return false
        val peer = database.peerDao().getPeer(targetPeerId) ?: return false
        if (!p2pEngine.isPeerConnected(targetPeerId)) return false

        val cipher = runCatching {
            cryptoManager.encryptForPeer(plainPayloadJson, peer.publicKeyBase64)
        }.getOrNull() ?: return false
        val sig = runCatching {
            cryptoManager.signPayload(cipher.toByteArray(Charsets.UTF_8))
        }.getOrDefault("")

        val envelope = JSONObject().apply {
            put("v", 1)
            put("type", packetType)
            put("msgId", messageId)
            put("convId", conversationId)
            put("from", myId.peerId)
            put("ts", System.currentTimeMillis())
            put("ct", cipher)
            put("sig", sig)
        }.toString()
        return p2pEngine.sendPacket(targetPeerId, envelope)
    }

    private suspend fun sendEncryptedFileDirect(
        targetPeerId: String,
        conversationId: String,
        msg: MessageEntity
    ): Boolean {
        val path = msg.localFilePath ?: return false
        val file = File(path)
        if (!file.exists()) return false
        val peer = database.peerDao().getPeer(targetPeerId) ?: return false

        val metaPayload = JSONObject().apply {
            put("msgType", msg.type)
            put("fileName", msg.fileName ?: file.name)
            put("mimeType", msg.fileMimeType ?: "application/octet-stream")
            put("sizeBytes", file.length())
            put("sha256", msg.fileSha256 ?: cryptoManager.sha256Hex(file.readBytes()))
            put("durationMs", msg.mediaDurationMs)
            put("caption", msg.textContent)
            put("senderName", msg.senderName)
        }.toString()

        val metaOk = sendEncryptedDirectPacket(
            targetPeerId = targetPeerId,
            packetType = WirePacketType.FILE_META,
            messageId = msg.messageId,
            conversationId = conversationId,
            plainPayloadJson = metaPayload
        )
        if (!metaOk) return false

        val sessionKey = cryptoManager.deriveSharedSessionKey(peer.publicKeyBase64)
        val myId = database.identityDao().getIdentity() ?: return false

        val chunksOk = p2pEngine.sendFileChunks(targetPeerId, msg.messageId, file) { idx, total, chunkB64 ->
            val plainChunk = JSONObject().apply {
                put("i", idx)
                put("t", total)
                put("d", chunkB64)
            }.toString()
            val ct = cryptoManager.encryptAesGcm(plainChunk.toByteArray(Charsets.UTF_8), sessionKey)
            JSONObject().apply {
                put("v", 1)
                put("type", WirePacketType.FILE_CHUNK)
                put("msgId", msg.messageId)
                put("convId", conversationId)
                put("from", myId.peerId)
                put("ts", System.currentTimeMillis())
                put("ct", ct)
            }.toString()
        }
        if (!chunksOk) return false

        return sendEncryptedDirectPacket(
            targetPeerId = targetPeerId,
            packetType = WirePacketType.FILE_DONE,
            messageId = msg.messageId,
            conversationId = conversationId,
            plainPayloadJson = JSONObject().put("done", true).toString()
        )
    }

    private suspend fun fanOutControlPacket(conv: ConversationEntity, type: String, payloadJson: String) {
        if (!conv.isGroup) {
            val pid = conv.peerId ?: return
            sendEncryptedDirectPacket(pid, type, UUID.randomUUID().toString(), conv.conversationId, payloadJson)
        } else {
            val myId = database.identityDao().getIdentity() ?: return
            database.groupMemberDao().getMembers(conv.conversationId)
                .filter { it.peerId != myId.peerId }
                .forEach { member ->
                    sendEncryptedDirectPacket(
                        member.peerId,
                        type,
                        UUID.randomUUID().toString(),
                        conv.conversationId,
                        payloadJson
                    )
                }
        }
    }

    private fun buildTextPayloadJson(msg: MessageEntity): String {
        return JSONObject().apply {
            put("text", msg.textContent)
            put("senderName", msg.senderName)
            if (msg.replyToMessageId != null) {
                put("replyId", msg.replyToMessageId)
                put("replyPreview", msg.replyToPreview ?: "")
                put("replySender", msg.replyToSender ?: "")
            }
        }.toString()
    }

    // ==================== WebRtcP2pEngine.Listener ====================

    override fun onDataChannelOpen(peerId: String) {
        scope.launch {
            database.peerDao().updateLastSeen(peerId, System.currentTimeMillis())
            val myId = database.identityDao().getIdentity()
            if (myId != null) {
                sendEncryptedDirectPacket(
                    targetPeerId = peerId,
                    packetType = WirePacketType.HELLO,
                    messageId = UUID.randomUUID().toString(),
                    conversationId = peerId,
                    plainPayloadJson = JSONObject().apply {
                        put("displayName", myId.displayName)
                        put("bio", myId.bio)
                    }.toString()
                )
            }
            flushPendingOutboxForPeer(peerId)
        }
    }

    override fun onPeerLinkChanged(peerId: String, state: PeerLinkState) {
        if (state == PeerLinkState.ONLINE_P2P || state == PeerLinkState.ONLINE_LAN) {
            scope.launch { database.peerDao().updateLastSeen(peerId, System.currentTimeMillis()) }
        }
    }

    override fun onLocalIceCandidate(peerId: String, candidate: IceCandidate) {
        if (signalingStatus.value == SignalingRelayStatus.CONNECTED) {
            signalingClient.sendIceCandidate(
                toPeerId = peerId,
                sdpMid = candidate.sdpMid,
                sdpMLineIndex = candidate.sdpMLineIndex,
                candidate = candidate.sdp
            )
        }
        scope.launch {
            val myUid = supabaseSync.authService.currentUserId() ?: return@launch
            val myId = database.identityDao().getIdentity() ?: return@launch
            val peerUid = database.peerDao().getPeer(peerId)?.supabaseUserId ?: return@launch
            val candJson = JSONObject().apply {
                put("sdpMid", candidate.sdpMid ?: "0")
                put("sdpMLineIndex", candidate.sdpMLineIndex)
                put("candidate", candidate.sdp)
            }.toString()
            supabaseSync.realtimeService.sendSignalingFrame(
                targetUserId = peerUid,
                frame = SignalingBroadcastDto(
                    type = "ice",
                    fromUserId = myUid,
                    fromPeerId = myId.peerId,
                    toUserId = peerUid,
                    candidate = candJson
                )
            )
        }
    }

    override fun onRenegotiationOffer(peerId: String, sdp: String) {
        scope.launch {
            val myId = database.identityDao().getIdentity() ?: return@launch
            if (signalingStatus.value == SignalingRelayStatus.CONNECTED) {
                signalingClient.sendOffer(peerId, sdp, myId.publicKeyBase64, myId.displayName)
            }
            val myUid = supabaseSync.authService.currentUserId()
            val peerUid = database.peerDao().getPeer(peerId)?.supabaseUserId
            if (!myUid.isNullOrBlank() && !peerUid.isNullOrBlank()) {
                supabaseSync.realtimeService.sendSignalingFrame(
                    targetUserId = peerUid,
                    frame = SignalingBroadcastDto(
                        type = "offer",
                        fromUserId = myUid,
                        fromPeerId = myId.peerId,
                        fromName = myId.displayName,
                        fromPubKey = myId.publicKeyBase64,
                        toUserId = peerUid,
                        sdp = sdp
                    )
                )
            }
        }
    }

    override fun onDataChannelMessage(peerId: String, payloadJson: String) {
        incomingPacketQueue.trySend(peerId to payloadJson)
    }

    private suspend fun processOrderedDataChannelPacket(peerId: String, payloadJson: String) {
        runCatching {
            val env = JSONObject(payloadJson)
            val type = env.getString("type")
            val msgId = env.getString("msgId")
            val convId = env.optString("convId", peerId)
            val ts = env.optLong("ts", System.currentTimeMillis())
            val cipherText = env.getString("ct")

            val peer = database.peerDao().getPeer(peerId) ?: return
            database.peerDao().updateLastSeen(peerId, System.currentTimeMillis())

            val sig = env.optString("sig", "")
            if (sig.isNotBlank() && type != WirePacketType.FILE_CHUNK) {
                val valid = cryptoManager.verifySignature(
                    cipherText.toByteArray(Charsets.UTF_8),
                    sig,
                    peer.publicKeyBase64
                )
                if (!valid) return
            }

            val plainText = cryptoManager.decryptFromPeer(cipherText, peer.publicKeyBase64)
            val body = JSONObject(plainText)
            val settings = settingsFlow.first()

                when (type) {
                    WirePacketType.HELLO -> {
                        val name = body.optString("displayName", peer.displayName)
                        val bio = body.optString("bio", peer.bio)
                        database.peerDao().upsertPeer(peer.copy(displayName = name, bio = bio, lastSeenAt = System.currentTimeMillis()))
                    }
                    WirePacketType.TEXT -> {
                        val text = body.getString("text")
                        val senderName = body.optString("senderName", peer.displayName)
                        val targetConvId = peerId
                        ensureDirectConversationExists(peer)
                        val entity = MessageEntity(
                            messageId = msgId,
                            conversationId = targetConvId,
                            senderPeerId = peerId,
                            senderName = senderName,
                            isOutgoing = false,
                            type = MessageType.TEXT,
                            textContent = text,
                            replyToMessageId = body.optString("replyId").takeIf { it.isNotBlank() },
                            replyToPreview = body.optString("replyPreview").takeIf { it.isNotBlank() },
                            replyToSender = body.optString("replySender").takeIf { it.isNotBlank() },
                            status = MessageStatus.DELIVERED,
                            timestamp = ts
                        )
                        database.messageDao().upsertMessage(entity)
                        database.conversationDao().updateLastMessage(targetConvId, text, ts)
                        handleIncomingDeliveryAndNotify(targetConvId, peerId, msgId, senderName, text, settings)
                    }
                    WirePacketType.EDIT -> {
                        val targetId = body.getString("targetMsgId")
                        val newText = body.getString("newText")
                        database.messageDao().editMessageText(targetId, newText)
                    }
                    WirePacketType.DELETE -> {
                        val targetId = body.getString("targetMsgId")
                        database.messageDao().softDeleteMessage(targetId)
                    }
                    WirePacketType.REACTION -> {
                        val targetId = body.getString("targetMsgId")
                        val emoji = body.getString("emoji")
                        val existing = database.messageDao().getMessage(targetId) ?: return
                        val updated = WireProtocol.toggleReaction(existing.reactionsJson, emoji, peerId)
                        database.messageDao().updateReactions(targetId, updated)
                    }
                    WirePacketType.TYPING -> {
                        val isTyping = body.optBoolean("typing", false)
                        val key = if (convId.startsWith("grp_")) convId else peerId
                        _typingPeers.update { it + (key to isTyping) }
                        if (isTyping) {
                            scope.launch {
                                delay(4_500L)
                                _typingPeers.update { it + (key to false) }
                            }
                        }
                    }
                    WirePacketType.DELIVERY_ACK -> {
                        val ackedId = body.getString("ackedMsgId")
                        database.messageDao().updateStatus(ackedId, MessageStatus.DELIVERED)
                    }
                    WirePacketType.READ_ACK -> {
                        database.messageDao().markOutgoingAsRead(peerId)
                    }
                    WirePacketType.FILE_META -> {
                        val msgType = body.optString("msgType", MessageType.FILE)
                        val fileName = body.optString("fileName", "attachment.bin")
                        val mimeType = body.optString("mimeType", "application/octet-stream")
                        val size = body.optLong("sizeBytes", 0L)
                        val sha = body.optString("sha256", "")
                        val dur = body.optLong("durationMs", 0L)
                        val senderName = body.optString("senderName", peer.displayName)
                        val targetConvId = if (convId.startsWith("grp_")) convId else peerId
                        val destFile = mediaManager.createIncomingFile(msgType, fileName)
                        incomingFiles[msgId] = IncomingFileAssembly(
                            messageId = msgId,
                            conversationId = targetConvId,
                            senderPeerId = peerId,
                            senderName = senderName,
                            messageType = msgType,
                            fileName = fileName,
                            mimeType = mimeType,
                            expectedSize = size,
                            expectedSha256 = sha,
                            durationMs = dur,
                            tempFile = destFile
                        )
                    }
                    WirePacketType.FILE_CHUNK -> {
                        val assembly = incomingFiles[msgId] ?: return
                        val idx = body.getInt("i")
                        val total = body.getInt("t")
                        val chunkBytes = Base64.decode(body.getString("d"), Base64.NO_WRAP)
                        assembly.totalChunks = total
                        assembly.chunks[idx] = chunkBytes
                        p2pEngine.updateTransferProgress(msgId, assembly.chunks.size.toFloat() / total.coerceAtLeast(1))
                    }
                    WirePacketType.FILE_DONE -> {
                        p2pEngine.updateTransferProgress(msgId, null)
                        val assembly = incomingFiles.remove(msgId) ?: return
                        FileOutputStream(assembly.tempFile).use { fos ->
                            for (i in 0 until assembly.totalChunks) {
                                assembly.chunks[i]?.let { fos.write(it) }
                            }
                            fos.flush()
                            runCatching { fos.fd.sync() }
                        }
                        if (!assembly.tempFile.exists() || assembly.tempFile.length() == 0L) return
                        if (!assembly.conversationId.startsWith("grp_")) {
                            ensureDirectConversationExists(peer)
                        }
                        val entity = MessageEntity(
                            messageId = assembly.messageId,
                            conversationId = assembly.conversationId,
                            senderPeerId = assembly.senderPeerId,
                            senderName = assembly.senderName,
                            isOutgoing = false,
                            type = assembly.messageType,
                            textContent = "",
                            localFilePath = assembly.tempFile.absolutePath,
                            fileName = assembly.fileName,
                            fileMimeType = assembly.mimeType,
                            fileSizeBytes = assembly.tempFile.length(),
                            fileSha256 = assembly.expectedSha256,
                            mediaDurationMs = assembly.durationMs,
                            status = MessageStatus.DELIVERED,
                            timestamp = ts
                        )
                        database.messageDao().upsertMessage(entity)
                        val preview = when (assembly.messageType) {
                            MessageType.IMAGE -> "📷 ${assembly.fileName}"
                            MessageType.VIDEO -> "🎥 ${assembly.fileName}"
                            MessageType.VOICE -> "🎤 ${formatDurationShort(assembly.durationMs)}"
                            else -> "📎 ${assembly.fileName}"
                        }
                        database.conversationDao().updateLastMessage(assembly.conversationId, preview, ts)
                        handleIncomingDeliveryAndNotify(
                            assembly.conversationId,
                            peerId,
                            msgId,
                            assembly.senderName,
                            preview,
                            settings
                        )
                    }
                    WirePacketType.GROUP_INVITE -> {
                        val groupId = body.getString("groupId")
                        val title = body.getString("title")
                        val groupKey = body.getString("groupKey")
                        val membersArr = body.optJSONArray("members") ?: JSONArray()
                        database.conversationDao().upsertConversation(
                            ConversationEntity(
                                conversationId = groupId,
                                title = title,
                                isGroup = true,
                                peerId = null,
                                groupKeyBase64 = groupKey,
                                lastMessagePreview = "",
                                lastMessageTimestamp = ts
                            )
                        )
                        val members = mutableListOf<GroupMemberEntity>()
                        for (i in 0 until membersArr.length()) {
                            val m = membersArr.getJSONObject(i)
                            members.add(
                                GroupMemberEntity(
                                    conversationId = groupId,
                                    peerId = m.getString("peerId"),
                                    displayName = m.getString("displayName"),
                                    isAdmin = m.optBoolean("isAdmin", false),
                                    joinedAt = ts
                                )
                            )
                        }
                        database.groupMemberDao().upsertMembers(members)
                    }
                    WirePacketType.GROUP_MSG -> {
                        val groupId = body.getString("groupId")
                        val groupConv = database.conversationDao().getConversation(groupId) ?: return
                        val gKey = groupConv.groupKeyBase64 ?: return
                        val decryptedInner = cryptoManager.decryptWithSymmetricKey(body.getString("groupCipher"), gKey)
                        val innerObj = JSONObject(decryptedInner)
                        val text = innerObj.getString("text")
                        val senderName = body.optString("senderName", peer.displayName)
                        val entity = MessageEntity(
                            messageId = msgId,
                            conversationId = groupId,
                            senderPeerId = peerId,
                            senderName = senderName,
                            isOutgoing = false,
                            type = MessageType.TEXT,
                            textContent = text,
                            replyToMessageId = innerObj.optString("replyId").takeIf { it.isNotBlank() },
                            replyToPreview = innerObj.optString("replyPreview").takeIf { it.isNotBlank() },
                            replyToSender = innerObj.optString("replySender").takeIf { it.isNotBlank() },
                            status = MessageStatus.DELIVERED,
                            timestamp = ts
                        )
                        database.messageDao().upsertMessage(entity)
                        database.conversationDao().updateLastMessage(groupId, "$senderName: $text", ts)
                        handleIncomingDeliveryAndNotify(groupId, peerId, msgId, "${groupConv.title} • $senderName", text, settings)
                    }
                    WirePacketType.DISAPPEARING_TIMER -> {
                        val seconds = body.optLong("seconds", 0L)
                        val targetConv = if (convId.startsWith("grp_")) convId else peerId
                        preferences.setDisappearingTimer(targetConv, seconds)
                    }
                    WirePacketType.CALL_RING -> {
                        val withVideo = body.optBoolean("video", false)
                        p2pEngine.onIncomingCallRing(peerId, peer.displayName, withVideo)
                    }
                    WirePacketType.CALL_ACCEPT -> {
                        p2pEngine.markCallConnected()
                        // Callee has attached its local audio/video tracks -> send live Media Offer right over P2P DataChannel!
                        scope.launch {
                            val offerSdp = p2pEngine.createCallRenegotiationOffer(peerId)
                            if (offerSdp != null) {
                                val sentDirect = sendEncryptedDirectPacket(
                                    targetPeerId = peerId,
                                    packetType = WirePacketType.CALL_SDP_OFFER,
                                    messageId = UUID.randomUUID().toString(),
                                    conversationId = peerId,
                                    plainPayloadJson = JSONObject().put("sdp", offerSdp).toString()
                                )
                                if (!sentDirect && signalingStatus.value == SignalingRelayStatus.CONNECTED) {
                                    val myId = database.identityDao().getIdentity()
                                    if (myId != null) {
                                        signalingClient.sendOffer(peerId, offerSdp, myId.publicKeyBase64, myId.displayName)
                                    }
                                }
                            }
                        }
                    }
                    WirePacketType.CALL_SDP_OFFER -> {
                        val offerSdp = body.optString("sdp")
                        if (offerSdp.isNotBlank()) {
                            scope.launch {
                                val answerSdp = p2pEngine.acceptCallRenegotiationOffer(peerId, offerSdp)
                                if (answerSdp != null) {
                                    sendEncryptedDirectPacket(
                                        targetPeerId = peerId,
                                        packetType = WirePacketType.CALL_SDP_ANSWER,
                                        messageId = UUID.randomUUID().toString(),
                                        conversationId = peerId,
                                        plainPayloadJson = JSONObject().put("sdp", answerSdp).toString()
                                    )
                                }
                            }
                        }
                    }
                    WirePacketType.CALL_SDP_ANSWER -> {
                        val answerSdp = body.optString("sdp")
                        if (answerSdp.isNotBlank()) {
                            scope.launch {
                                p2pEngine.acceptCallRenegotiationAnswer(peerId, answerSdp)
                            }
                        }
                    }
                    WirePacketType.CALL_END -> {
                        p2pEngine.endCall()
                    }
                }
        }
    }

    private suspend fun ensureDirectConversationExists(peer: PeerContactEntity) {
        if (database.conversationDao().getConversation(peer.peerId) == null) {
            database.conversationDao().upsertConversation(
                ConversationEntity(
                    conversationId = peer.peerId,
                    title = peer.displayName,
                    isGroup = false,
                    peerId = peer.peerId,
                    lastMessageTimestamp = System.currentTimeMillis()
                )
            )
        }
    }

    private suspend fun handleIncomingDeliveryAndNotify(
        conversationId: String,
        senderPeerId: String,
        messageId: String,
        senderDisplay: String,
        preview: String,
        settings: UserSettings
    ) {
        // Always send encrypted DELIVERY_ACK directly P2P
        sendEncryptedDirectPacket(
            targetPeerId = senderPeerId,
            packetType = WirePacketType.DELIVERY_ACK,
            messageId = UUID.randomUUID().toString(),
            conversationId = conversationId,
            plainPayloadJson = JSONObject().put("ackedMsgId", messageId).toString()
        )

        if (_activeOpenConversationId.value == conversationId) {
            if (settings.readReceiptsEnabled) {
                sendEncryptedDirectPacket(
                    targetPeerId = senderPeerId,
                    packetType = WirePacketType.READ_ACK,
                    messageId = UUID.randomUUID().toString(),
                    conversationId = conversationId,
                    plainPayloadJson = JSONObject().put("readAt", System.currentTimeMillis()).toString()
                )
            }
        } else {
            database.conversationDao().incrementUnread(conversationId)
            notificationHelper.showIncomingMessageNotification(
                conversationId = conversationId,
                senderName = senderDisplay,
                previewText = preview,
                zeroContentMode = settings.zeroContentNotifications
            )
        }
    }

    // ==================== Storage & Encrypted Backup ====================

    suspend fun computeStorageBreakdown(): StorageBreakdown = mediaManager.computeStorageBreakdown()

    suspend fun clearMediaCategory(category: String): Int = mediaManager.clearCategory(category)

    suspend fun exportEncryptedBackup(uri: Uri, passphrase: String): BackupSummary =
        backupManager.exportBackupToUri(uri, passphrase)

    suspend fun importEncryptedBackup(uri: Uri, passphrase: String): BackupSummary =
        backupManager.importBackupFromUri(uri, passphrase)

    // ==================== SupabaseRealtimeService.Listener ====================

    override fun onRemoteMessageUpsert(message: MessageDto) {
        scope.launch {
            val settings = settingsFlow.first()
            supabaseSync.ingestRemoteMessage(
                dto = message,
                notifyIfNew = true,
                currentSettings = settings
            )
        }
    }

    override fun onRemoteConversationChanged(conversation: ConversationDto) {
        scope.launch {
            supabaseSync.realtimeService.joinConversationRoom(conversation.id)
        }
    }

    override fun onRemoteTyping(typing: TypingBroadcastDto) {
        _typingPeers.update { it + (typing.clientConvId to typing.isTyping) }
        if (typing.isTyping) {
            scope.launch {
                delay(4_500L)
                _typingPeers.update { it + (typing.clientConvId to false) }
            }
        }
    }

    override fun onRemoteSignalingFrame(frame: SignalingBroadcastDto) {
        scope.launch {
            val myId = database.identityDao().getIdentity() ?: return@launch
            val myUid = supabaseSync.authService.currentUserId() ?: return@launch

            if (frame.fromPubKey.isNotBlank()) {
                val existing = database.peerDao().getPeer(frame.fromPeerId)
                if (existing == null || existing.supabaseUserId.isNullOrBlank()) {
                    addOrUpdateContact(
                        peerId = frame.fromPeerId,
                        displayName = frame.fromName.ifBlank { frame.fromPeerId.take(12) },
                        publicKeyBase64 = frame.fromPubKey
                    )
                    database.peerDao().getPeer(frame.fromPeerId)?.let { p ->
                        database.peerDao().upsertPeer(p.copy(supabaseUserId = frame.fromUserId))
                    }
                }
            }

            when (frame.type) {
                "offer" -> {
                    val sdp = frame.sdp ?: return@launch
                    if (p2pEngine.hasPendingLocalOffer(frame.fromPeerId) && myId.peerId < frame.fromPeerId) {
                        return@launch
                    }
                    val answerSdp = p2pEngine.acceptOfferAndCreateAnswer(
                        peerId = frame.fromPeerId,
                        remoteOfferSdp = sdp,
                        waitForIceGathering = false,
                        isLan = false
                    ) ?: return@launch
                    supabaseSync.realtimeService.sendSignalingFrame(
                        targetUserId = frame.fromUserId,
                        frame = SignalingBroadcastDto(
                            type = "answer",
                            fromUserId = myUid,
                            fromPeerId = myId.peerId,
                            fromName = myId.displayName,
                            fromPubKey = myId.publicKeyBase64,
                            toUserId = frame.fromUserId,
                            sdp = answerSdp
                        )
                    )
                }
                "answer" -> {
                    val sdp = frame.sdp ?: return@launch
                    p2pEngine.acceptRemoteAnswer(frame.fromPeerId, sdp)
                }
                "ice" -> {
                    val cand = frame.candidate ?: return@launch
                    p2pEngine.addRemoteIceCandidate(frame.fromPeerId, cand)
                }
                "call_ring" -> {
                    activeCallId = frame.callId
                    val callerName = frame.fromName.ifBlank {
                        database.peerDao().getPeer(frame.fromPeerId)?.displayName ?: frame.fromPeerId.take(12)
                    }
                    p2pEngine.onIncomingCallRing(frame.fromPeerId, callerName, frame.video)
                }
                "call_accept" -> {
                    p2pEngine.markCallConnected()
                    val offerSdp = p2pEngine.createCallRenegotiationOffer(frame.fromPeerId) ?: return@launch
                    supabaseSync.realtimeService.sendSignalingFrame(
                        targetUserId = frame.fromUserId,
                        frame = SignalingBroadcastDto(
                            type = "call_renegotiate_offer",
                            fromUserId = myUid,
                            fromPeerId = myId.peerId,
                            toUserId = frame.fromUserId,
                            sdp = offerSdp
                        )
                    )
                }
                "call_renegotiate_offer" -> {
                    val offerSdp = frame.sdp ?: return@launch
                    val answerSdp = p2pEngine.acceptCallRenegotiationOffer(frame.fromPeerId, offerSdp) ?: return@launch
                    supabaseSync.realtimeService.sendSignalingFrame(
                        targetUserId = frame.fromUserId,
                        frame = SignalingBroadcastDto(
                            type = "call_renegotiate_answer",
                            fromUserId = myUid,
                            fromPeerId = myId.peerId,
                            toUserId = frame.fromUserId,
                            sdp = answerSdp
                        )
                    )
                }
                "call_renegotiate_answer" -> {
                    val answerSdp = frame.sdp ?: return@launch
                    p2pEngine.acceptCallRenegotiationAnswer(frame.fromPeerId, answerSdp)
                }
                "call_end" -> {
                    activeCallId = null
                    p2pEngine.endCall()
                }
            }
        }
    }

    private fun formatDurationShort(durationMs: Long): String {
        val totalSec = (durationMs / 1000L).coerceAtLeast(1L)
        return "%d:%02d".format(totalSec / 60, totalSec % 60)
    }
}
