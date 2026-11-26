package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.RabitApplication
import com.example.data.local.CallLogEntity
import com.example.data.local.ConversationEntity
import com.example.data.local.GroupMemberEntity
import com.example.data.local.LocalIdentityEntity
import com.example.data.local.MessageEntity
import com.example.data.local.MessageType
import com.example.data.local.PeerContactEntity
import com.example.data.local.RabitDatabase
import com.example.data.local.UserSettings
import com.example.data.remote.CloudSyncStatus
import com.example.data.remote.ProfileDto
import com.example.data.remote.SupabaseAuthState
import com.example.data.remote.SupabaseConnectionStatus
import com.example.data.remote.SupabaseRealtimeStatus
import com.example.media.PlaybackState
import com.example.media.StorageBreakdown
import com.example.p2p.ActiveCallState
import com.example.p2p.DiscoveredLanPeer
import com.example.p2p.PeerLinkState
import com.example.p2p.SignalingRelayStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.webrtc.EglBase
import org.webrtc.VideoTrack

data class HandshakeDialogState(
    val isLoading: Boolean = false,
    val title: String = "",
    val encodedPayload: String? = null,
    val isAnswer: Boolean = false
)

class RabitViewModel(application: Application) : AndroidViewModel(application) {

    private val repo = (application as RabitApplication).repository

    val identity: StateFlow<LocalIdentityEntity?> = repo.identityFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _identityLoaded = MutableStateFlow(false)
    val identityLoaded: StateFlow<Boolean> = _identityLoaded.asStateFlow()

    val peers: StateFlow<List<PeerContactEntity>> = repo.peersFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val conversations: StateFlow<List<ConversationEntity>> = repo.conversationsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val groups: StateFlow<List<ConversationEntity>> = repo.groupsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val settings: StateFlow<UserSettings> = repo.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserSettings())

    val disappearingTimers: StateFlow<Map<String, Long>> = repo.disappearingTimersFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val pinnedMessages: StateFlow<Map<String, String>> = repo.pinnedMessagesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val totalMessageCount: StateFlow<Int> = repo.totalMessageCountFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val peerLinkStates: StateFlow<Map<String, PeerLinkState>> = repo.peerLinkStates
    val discoveredLanPeers: StateFlow<Map<String, DiscoveredLanPeer>> = repo.discoveredLanPeers
    val lanDiscoveryActive: StateFlow<Boolean> = repo.lanDiscoveryActive
    val signalingStatus: StateFlow<SignalingRelayStatus> = repo.signalingStatus
    val typingPeers: StateFlow<Map<String, Boolean>> = repo.typingPeers
    val activeCallState: StateFlow<ActiveCallState> = repo.activeCallState
    val localVideoTrack: StateFlow<VideoTrack?> = repo.localVideoTrack
    val remoteVideoTrack: StateFlow<VideoTrack?> = repo.remoteVideoTrack
    val fileTransferProgress: StateFlow<Map<String, Float>> = repo.fileTransferProgress
    val voicePlaybackState: StateFlow<PlaybackState> = repo.voicePlaybackState

    val supabaseAuthState: StateFlow<SupabaseAuthState> = repo.supabaseAuthState
    val supabaseRealtimeStatus: StateFlow<SupabaseRealtimeStatus> = repo.supabaseRealtimeStatus
    val supabaseSyncStatus: StateFlow<CloudSyncStatus> = repo.supabaseSyncStatus
    val supabaseConnectionStatus: StateFlow<SupabaseConnectionStatus> = repo.supabaseConnectionStatus
    val onlineSupabaseUsers: StateFlow<Set<String>> = repo.onlineSupabaseUsers
    val callLogs: StateFlow<List<CallLogEntity>> = repo.callLogsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _supabaseAuthBusy = MutableStateFlow(false)
    val supabaseAuthBusy: StateFlow<Boolean> = _supabaseAuthBusy.asStateFlow()

    private val _supabaseAuthError = MutableStateFlow<String?>(null)
    val supabaseAuthError: StateFlow<String?> = _supabaseAuthError.asStateFlow()

    private val _remoteSearchResults = MutableStateFlow<List<ProfileDto>>(emptyList())
    val remoteSearchResults: StateFlow<List<ProfileDto>> = _remoteSearchResults.asStateFlow()

    private val _isSearchingRemote = MutableStateFlow(false)
    val isSearchingRemote: StateFlow<Boolean> = _isSearchingRemote.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val searchResults: StateFlow<List<MessageEntity>> = _searchQuery
        .flatMapLatest { q ->
            if (q.trim().length < 2) flowOf(emptyList())
            else repo.searchLocalMessages(q.trim())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _storageBreakdown = MutableStateFlow(StorageBreakdown())
    val storageBreakdown: StateFlow<StorageBreakdown> = _storageBreakdown.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _handshakeDialog = MutableStateFlow<HandshakeDialogState?>(null)
    val handshakeDialog: StateFlow<HandshakeDialogState?> = _handshakeDialog.asStateFlow()

    private val _myInviteLink = MutableStateFlow<String?>(null)
    val myInviteLink: StateFlow<String?> = _myInviteLink.asStateFlow()

    private val _isRecordingVoice = MutableStateFlow(false)
    val isRecordingVoice: StateFlow<Boolean> = _isRecordingVoice.asStateFlow()

    private val _recordingDurationSec = MutableStateFlow(0)
    val recordingDurationSec: StateFlow<Int> = _recordingDurationSec.asStateFlow()

    private val _recordingAmplitude = MutableStateFlow(0f)
    val recordingAmplitude: StateFlow<Float> = _recordingAmplitude.asStateFlow()

    val isHardwareKeystoreAvailable: Boolean
        get() = repo.cryptoManager.isHardwareKeystoreAvailable

    val isSqlCipherActive: Boolean
        get() = RabitDatabase.isSqlCipherActive

    init {
        viewModelScope.launch {
            repo.identityFlow.collect { id ->
                _identityLoaded.value = true
                if (id != null) {
                    _myInviteLink.value = repo.buildMyInviteLink()
                }
            }
        }
        // Poll voice playback position smoothly while playing
        viewModelScope.launch {
            while (true) {
                delay(200L)
                if (repo.voicePlaybackState.value.isPlaying) {
                    repo.mediaManager.refreshPlaybackProgress()
                }
            }
        }
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    fun postNotice(message: String) {
        _snackbarMessage.value = message
    }

    fun createIdentity(displayName: String, bio: String) {
        viewModelScope.launch {
            repo.createLocalIdentity(displayName, bio)
            _myInviteLink.value = repo.buildMyInviteLink()
        }
    }

    fun updateProfile(displayName: String, bio: String, savedNotice: String, username: String? = null) {
        viewModelScope.launch {
            repo.updateProfile(displayName, bio, username)
            _myInviteLink.value = repo.buildMyInviteLink()
            _snackbarMessage.value = savedNotice
        }
    }

    fun clearAuthError() {
        _supabaseAuthError.value = null
    }

    fun supabaseSignUp(
        email: String,
        password: String,
        displayName: String,
        bio: String,
        username: String?,
        onSuccess: () -> Unit = {}
    ) {
        if (_supabaseAuthBusy.value) return
        _supabaseAuthBusy.value = true
        _supabaseAuthError.value = null
        viewModelScope.launch {
            val res = repo.supabaseSignUp(email, password, displayName, bio, username)
            _supabaseAuthBusy.value = false
            res.onSuccess {
                _myInviteLink.value = repo.buildMyInviteLink()
                onSuccess()
            }.onFailure { err ->
                _supabaseAuthError.value = err.message ?: "Sign up failed"
            }
        }
    }

    fun supabaseSignIn(
        email: String,
        password: String,
        onSuccess: () -> Unit = {}
    ) {
        if (_supabaseAuthBusy.value) return
        _supabaseAuthBusy.value = true
        _supabaseAuthError.value = null
        viewModelScope.launch {
            val res = repo.supabaseSignIn(email, password)
            _supabaseAuthBusy.value = false
            res.onSuccess {
                _myInviteLink.value = repo.buildMyInviteLink()
                onSuccess()
            }.onFailure { err ->
                _supabaseAuthError.value = err.message ?: "Sign in failed"
            }
        }
    }

    fun supabaseSendPasswordReset(email: String, successNotice: String) {
        if (_supabaseAuthBusy.value) return
        _supabaseAuthBusy.value = true
        _supabaseAuthError.value = null
        viewModelScope.launch {
            val res = repo.supabaseSendPasswordReset(email)
            _supabaseAuthBusy.value = false
            res.onSuccess {
                _snackbarMessage.value = successNotice
            }.onFailure { err ->
                _supabaseAuthError.value = err.message ?: "Password reset failed"
            }
        }
    }

    fun supabaseSignOut() {
        viewModelScope.launch {
            repo.supabaseSignOut().onFailure { err ->
                _snackbarMessage.value = err.message ?: "Sign out failed"
            }
        }
    }

    fun searchRemoteUsers(query: String) {
        val q = query.trim()
        if (q.length < 2) {
            _remoteSearchResults.value = emptyList()
            return
        }
        _isSearchingRemote.value = true
        viewModelScope.launch {
            repo.searchSupabaseProfiles(q).onSuccess { list ->
                _remoteSearchResults.value = list
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "Search failed"
            }
            _isSearchingRemote.value = false
        }
    }

    fun clearRemoteSearch() {
        _remoteSearchResults.value = emptyList()
    }

    fun addRemoteContact(profile: ProfileDto, onAdded: (String) -> Unit) {
        viewModelScope.launch {
            val conv = repo.addSupabaseProfileContact(profile)
            onAdded(conv.conversationId)
        }
    }

    fun syncNow() {
        viewModelScope.launch {
            repo.syncSupabaseNow()
        }
    }

    fun checkSupabaseConnection() {
        viewModelScope.launch {
            repo.checkSupabaseConnection()
        }
    }

    fun uploadAvatar(uri: Uri, savedNotice: String) {
        viewModelScope.launch {
            repo.uploadMyAvatar(uri).onSuccess {
                _snackbarMessage.value = savedNotice
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "Avatar upload failed"
            }
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun observeConversation(conversationId: String): Flow<ConversationEntity?> =
        repo.observeConversation(conversationId)

    fun observeMessages(conversationId: String): Flow<List<MessageEntity>> =
        repo.observeMessages(conversationId)

    fun observeGroupMembers(conversationId: String): Flow<List<GroupMemberEntity>> =
        repo.observeGroupMembers(conversationId)

    fun setActiveConversation(conversationId: String?) {
        repo.setActiveConversation(conversationId)
    }

    fun sendText(conversationId: String, text: String, replyTo: MessageEntity?) {
        viewModelScope.launch {
            repo.sendTextMessage(conversationId, text, replyTo)
        }
    }

    fun sendMediaFromUri(conversationId: String, uri: Uri, typeHint: String?, replyTo: MessageEntity?) {
        viewModelScope.launch {
            runCatching {
                repo.importAndSendMedia(conversationId, uri, typeHint, replyTo)
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "Failed to attach media"
            }
        }
    }

    fun startVoiceRecording() {
        if (_isRecordingVoice.value) return
        val started = repo.mediaManager.startVoiceRecording()
        if (!started) {
            _snackbarMessage.value = "Unable to access microphone"
            return
        }
        _isRecordingVoice.value = true
        _recordingDurationSec.value = 0
        viewModelScope.launch {
            var ticks = 0
            while (_isRecordingVoice.value) {
                delay(150L)
                ticks++
                _recordingDurationSec.value = (ticks * 150) / 1000
                val amp = (repo.mediaManager.currentRecordingAmplitude() / 24000f).coerceIn(0.1f, 1f)
                _recordingAmplitude.value = amp
            }
        }
    }

    fun stopAndSendVoiceRecording(conversationId: String, replyTo: MessageEntity?) {
        if (!_isRecordingVoice.value) return
        _isRecordingVoice.value = false
        viewModelScope.launch {
            // Allow Android hardware AAC encoder 240ms to flush the final spoken words so audio is never clipped
            delay(240L)
            val file = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                repo.mediaManager.stopVoiceRecording(discard = false)
            } ?: return@launch
            repo.sendMediaAttachment(conversationId, file, MessageType.VOICE, replyTo = replyTo)
        }
    }

    fun cancelVoiceRecording() {
        if (!_isRecordingVoice.value) return
        _isRecordingVoice.value = false
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            repo.mediaManager.stopVoiceRecording(discard = true)
        }
    }

    fun setDisappearingTimer(conversationId: String, seconds: Long, notice: String) {
        viewModelScope.launch {
            repo.setDisappearingTimer(conversationId, seconds)
            _snackbarMessage.value = notice
        }
    }

    fun setPinnedMessage(conversationId: String, messageId: String?) {
        viewModelScope.launch {
            repo.setPinnedMessage(conversationId, messageId)
        }
    }

    fun saveImageToGallery(localPath: String, displayName: String?, successMsg: String, errorMsg: String) {
        viewModelScope.launch {
            val ok = repo.saveImageToGallery(localPath, displayName)
            _snackbarMessage.value = if (ok) successMsg else errorMsg
        }
    }

    fun toggleVoicePlayback(messageId: String, localPath: String) {
        repo.mediaManager.toggleVoicePlayback(messageId, localPath)
    }

    fun editMessage(messageId: String, newText: String) {
        viewModelScope.launch { repo.editMessage(messageId, newText) }
    }

    fun deleteMessage(messageId: String) {
        viewModelScope.launch { repo.deleteMessage(messageId) }
    }

    fun toggleReaction(messageId: String, emoji: String) {
        viewModelScope.launch { repo.toggleReaction(messageId, emoji) }
    }

    fun sendTyping(conversationId: String, typing: Boolean) {
        repo.sendTypingIndicator(conversationId, typing)
    }

    fun togglePinConversation(conversationId: String) {
        viewModelScope.launch { repo.togglePinConversation(conversationId) }
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch { repo.deleteConversation(conversationId) }
    }

    fun togglePeerVerified(peerId: String) {
        viewModelScope.launch { repo.togglePeerVerified(peerId) }
    }

    fun processLink(rawLink: String, onPeerAdded: ((String) -> Unit)? = null) {
        viewModelScope.launch {
            val res = repo.processScannedOrPastedLink(rawLink)
            res.onSuccess { result ->
                when {
                    result.startsWith("ADDED:") -> {
                        val pid = result.removePrefix("ADDED:")
                        _snackbarMessage.value = "Peer added: $pid"
                        onPeerAdded?.invoke(pid)
                    }
                    result.startsWith("ANSWER:") -> {
                        val answerCode = result.removePrefix("ANSWER:")
                        _handshakeDialog.value = HandshakeDialogState(
                            isLoading = false,
                            encodedPayload = answerCode,
                            isAnswer = true
                        )
                    }
                    result.startsWith("CONNECTED:") -> {
                        val pid = result.removePrefix("CONNECTED:")
                        _snackbarMessage.value = "Direct P2P handshake accepted for $pid"
                        onPeerAdded?.invoke(pid)
                    }
                }
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "Invalid link"
            }
        }
    }

    fun generateServerlessOffer(peerId: String) {
        _handshakeDialog.value = HandshakeDialogState(isLoading = true, isAnswer = false)
        viewModelScope.launch {
            val offer = repo.createServerlessOfferForPeer(peerId)
            if (offer != null) {
                _handshakeDialog.value = HandshakeDialogState(
                    isLoading = false,
                    encodedPayload = offer,
                    isAnswer = false
                )
            } else {
                _handshakeDialog.value = null
                _snackbarMessage.value = "Failed to generate WebRTC offer"
            }
        }
    }

    fun dismissHandshakeDialog() {
        _handshakeDialog.value = null
    }

    fun connectLanPeer(lanPeer: DiscoveredLanPeer, onConnected: (String) -> Unit) {
        viewModelScope.launch {
            val ok = repo.connectToLanPeer(lanPeer)
            if (ok) {
                _snackbarMessage.value = "LAN P2P handshake sent to ${lanPeer.displayName}"
                onConnected(lanPeer.peerId)
            } else {
                _snackbarMessage.value = "Could not complete LAN handshake with ${lanPeer.displayName}"
            }
        }
    }

    fun reconnectPeer(peerId: String) {
        viewModelScope.launch {
            val lanPeer = discoveredLanPeers.value[peerId]
            if (lanPeer != null) {
                repo.connectToLanPeer(lanPeer)
                return@launch
            }
            if (signalingStatus.value == SignalingRelayStatus.CONNECTED) {
                repo.connectViaSignaling(peerId)
                repo.signalingClient.sendWakePing(peerId)
            } else {
                generateServerlessOffer(peerId)
            }
        }
    }

    fun createGroup(title: String, memberPeerIds: List<String>, onCreated: (String) -> Unit) {
        viewModelScope.launch {
            val conv = repo.createMeshGroup(title, memberPeerIds)
            onCreated(conv.conversationId)
        }
    }

    // ==================== Direct Calls ====================

    fun startCall(peerId: String, peerName: String, withVideo: Boolean) {
        repo.startDirectCall(peerId, peerName, withVideo)
    }

    fun acceptCall() = repo.acceptDirectCall()
    fun endCall() = repo.endDirectCall()
    fun toggleMute() = repo.p2pEngine.toggleMute()
    fun toggleSpeaker() = repo.p2pEngine.toggleSpeaker()
    fun toggleLocalVideo() = repo.p2pEngine.toggleLocalVideo()
    fun switchCamera() = repo.p2pEngine.switchCamera()
    fun getEglBaseContext(): EglBase.Context? = repo.getEglBaseContext()

    // ==================== Settings, Storage & Backup ====================

    fun setLanguage(lang: String) = viewModelScope.launch { repo.preferences.updateLanguage(lang) }
    fun setThemeMode(mode: String) = viewModelScope.launch { repo.preferences.updateThemeMode(mode) }
    fun setReadReceipts(enabled: Boolean) = viewModelScope.launch { repo.preferences.updateReadReceipts(enabled) }
    fun setTypingIndicators(enabled: Boolean) = viewModelScope.launch { repo.preferences.updateTypingIndicators(enabled) }
    fun setZeroContentNotifications(enabled: Boolean) = viewModelScope.launch { repo.preferences.updateZeroContentNotifications(enabled) }
    fun setScreenSecurity(enabled: Boolean) = viewModelScope.launch { repo.preferences.updateScreenSecurity(enabled) }
    fun setLanDiscovery(enabled: Boolean) = viewModelScope.launch { repo.preferences.updateLanDiscovery(enabled) }
    fun setInternetRelay(enabled: Boolean) = viewModelScope.launch { repo.preferences.updateInternetRelay(enabled) }

    fun saveNetworkConfig(
        stunPrimary: String,
        stunSecondary: String,
        turnUrl: String,
        turnUser: String,
        turnPass: String,
        signalingUrl: String,
        savedNotice: String
    ) {
        viewModelScope.launch {
            repo.preferences.updateNetworkConfig(
                stunPrimary, stunSecondary, turnUrl, turnUser, turnPass, signalingUrl
            )
            _snackbarMessage.value = savedNotice
        }
    }

    fun refreshStorageStats() {
        viewModelScope.launch {
            _storageBreakdown.value = repo.computeStorageBreakdown()
        }
    }

    fun clearStorageCategory(category: String) {
        viewModelScope.launch {
            val count = repo.clearMediaCategory(category)
            _storageBreakdown.value = repo.computeStorageBreakdown()
            _snackbarMessage.value = "Cleaned $count files"
        }
    }

    fun exportBackup(uri: Uri, passphrase: String) {
        viewModelScope.launch {
            runCatching {
                repo.exportEncryptedBackup(uri, passphrase)
            }.onSuccess { summary ->
                _snackbarMessage.value =
                    "Encrypted backup saved (${summary.conversationCount} chats, ${summary.messageCount} messages)"
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "Backup export failed"
            }
        }
    }

    fun importBackup(uri: Uri, passphrase: String) {
        viewModelScope.launch {
            runCatching {
                repo.importEncryptedBackup(uri, passphrase)
            }.onSuccess { summary ->
                _snackbarMessage.value =
                    "Restored ${summary.conversationCount} chats and ${summary.messageCount} messages"
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "Incorrect passphrase or invalid backup"
            }
        }
    }
}
