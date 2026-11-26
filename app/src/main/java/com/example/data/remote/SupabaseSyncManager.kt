package com.example.data.remote

import com.example.crypto.KeystoreCryptoManager
import com.example.data.local.CallLogEntity
import com.example.data.local.ConversationEntity
import com.example.data.local.GroupMemberEntity
import com.example.data.local.LocalIdentityEntity
import com.example.data.local.MessageEntity
import com.example.data.local.MessageStatus
import com.example.data.local.MessageType
import com.example.data.local.PeerContactEntity
import com.example.data.local.RabitDatabase
import com.example.data.local.UserSettings
import com.example.media.VaultMediaManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.time.Instant

enum class CloudSyncStatus {
    LOCAL_ONLY,
    IDLE,
    SYNCING,
    SYNCED,
    ERROR
}

class SupabaseSyncManager(
    private val database: RabitDatabase,
    private val cryptoManager: KeystoreCryptoManager,
    private val mediaManager: VaultMediaManager,
    val authService: SupabaseAuthService,
    val chatService: SupabaseChatService,
    val realtimeService: SupabaseRealtimeService,
    val storageService: SupabaseStorageService
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()

    private val _syncStatus = MutableStateFlow(
        if (SupabaseConfig.hasValidConfiguration()) CloudSyncStatus.IDLE else CloudSyncStatus.LOCAL_ONLY
    )
    val syncStatus: StateFlow<CloudSyncStatus> = _syncStatus.asStateFlow()

    val authState: StateFlow<SupabaseAuthState> = authService.authState
    val realtimeStatus: StateFlow<SupabaseRealtimeStatus> = realtimeService.status
    val onlineUserIds: StateFlow<Set<String>> = realtimeService.onlineUserIds
    val connectionStatus: StateFlow<SupabaseConnectionStatus> = SupabaseConfig.connectionStatus

    private var onIncomingMessageCallback: (suspend (MessageEntity, UserSettings) -> Unit)? = null

    init {
        if (SupabaseConfig.hasValidConfiguration()) {
            scope.launch {
                SupabaseConfig.verifyServerConnection()
            }
        }
    }

    suspend fun checkServerConnection(): SupabaseConnectionStatus {
        return SupabaseConfig.verifyServerConnection()
    }

    fun setIncomingMessageCallback(cb: suspend (MessageEntity, UserSettings) -> Unit) {
        onIncomingMessageCallback = cb
    }

    suspend fun syncIdentityAndStartRealtime(
        userId: String,
        email: String?,
        displayName: String,
        bio: String,
        username: String?
    ): LocalIdentityEntity {
        val keys = cryptoManager.createOrLoadIdentityKeys()
        val existing = database.identityDao().getIdentity()
        val updated = LocalIdentityEntity(
            id = 1,
            peerId = existing?.peerId ?: keys.peerId,
            displayName = displayName.ifBlank { existing?.displayName ?: "Rabit User" },
            bio = bio.ifBlank { existing?.bio ?: "" },
            publicKeyBase64 = existing?.publicKeyBase64 ?: keys.publicKeyBase64,
            fingerprint = existing?.fingerprint ?: keys.fingerprint,
            createdAt = existing?.createdAt ?: System.currentTimeMillis(),
            supabaseUserId = userId,
            email = email ?: existing?.email,
            username = username?.takeIf { it.isNotBlank() } ?: existing?.username,
            avatarLocalPath = existing?.avatarLocalPath,
            avatarRemotePath = existing?.avatarRemotePath
        )
        database.identityDao().upsertIdentity(updated)

        chatService.upsertOwnProfile(
            ProfileDto(
                id = userId,
                username = updated.username?.lowercase(),
                displayName = updated.displayName,
                bio = updated.bio,
                avatarPath = updated.avatarRemotePath,
                peerId = updated.peerId,
                publicKeyB64 = updated.publicKeyBase64,
                fingerprint = updated.fingerprint,
                isOnline = true,
                lastSeenAt = Instant.now().toString()
            )
        )

        realtimeService.startSession(userId, updated.peerId)
        scope.launch {
            syncAllFromServer()
            syncUnsyncedOutgoingMessages()
        }
        return updated
    }

    suspend fun addRemoteProfileAsContact(profile: ProfileDto): ConversationEntity {
        val myUserId = authService.currentUserId()
        val existingPeer = database.peerDao().getPeer(profile.peerId)
        val peer = PeerContactEntity(
            peerId = profile.peerId,
            displayName = profile.displayName,
            bio = profile.bio,
            publicKeyBase64 = profile.publicKeyB64,
            fingerprint = profile.fingerprint,
            verified = existingPeer?.verified ?: false,
            lastSeenAt = System.currentTimeMillis(),
            addedAt = existingPeer?.addedAt ?: System.currentTimeMillis(),
            lastLanHost = existingPeer?.lastLanHost,
            lastLanPort = existingPeer?.lastLanPort,
            supabaseUserId = profile.id,
            username = profile.username,
            avatarRemotePath = profile.avatarPath,
            isOnline = profile.isOnline || onlineUserIds.value.contains(profile.id)
        )
        database.peerDao().upsertPeer(peer)

        if (!myUserId.isNullOrBlank()) {
            chatService.upsertContact(
                UserContactDto(
                    ownerId = myUserId,
                    contactUserId = profile.id,
                    peerId = profile.peerId,
                    displayName = profile.displayName,
                    bio = profile.bio,
                    publicKeyB64 = profile.publicKeyB64,
                    fingerprint = profile.fingerprint,
                    verified = peer.verified
                )
            )
        }

        val remoteConv = if (!myUserId.isNullOrBlank()) {
            chatService.getOrCreateDirectConversation(profile.id).getOrNull()
        } else null

        val existingConv = database.conversationDao().getConversation(profile.peerId)
        val conv = (existingConv ?: ConversationEntity(
            conversationId = profile.peerId,
            title = profile.displayName,
            isGroup = false,
            peerId = profile.peerId,
            lastMessagePreview = "",
            lastMessageTimestamp = System.currentTimeMillis()
        )).copy(
            title = profile.displayName,
            remoteConversationId = remoteConv?.id ?: existingConv?.remoteConversationId,
            avatarRemotePath = profile.avatarPath ?: existingConv?.avatarRemotePath
        )
        database.conversationDao().upsertConversation(conv)
        if (!conv.remoteConversationId.isNullOrBlank()) {
            realtimeService.joinConversationRoom(conv.remoteConversationId)
        }
        return conv
    }

    suspend fun syncOutgoingMessage(conv: ConversationEntity, msg: MessageEntity): Boolean {
        val myUserId = authService.currentUserId() ?: return false
        val myId = database.identityDao().getIdentity() ?: return false

        val remoteConvUuid = ensureRemoteConversationId(conv) ?: return false
        val peer = conv.peerId?.let { database.peerDao().getPeer(it) }

        var mediaKeyB64: String? = null
        var remoteStoragePath: String? = msg.remoteStoragePath
        if (msg.type != MessageType.TEXT && msg.type != MessageType.SYSTEM) {
            val localFile = msg.localFilePath?.let { File(it) }
            if (localFile != null && localFile.exists() && remoteStoragePath == null) {
                mediaKeyB64 = cryptoManager.generateRandomSymmetricKeyBase64()
                val uploaded = storageService.uploadEncryptedChatMedia(
                    conversationUuid = remoteConvUuid,
                    clientMsgId = msg.messageId,
                    localFile = localFile,
                    mediaAesKeyBase64 = mediaKeyB64
                )
                remoteStoragePath = uploaded.getOrNull()
                if (remoteStoragePath == null) return false
            }
        }

        val encryptedPair = SupabaseE2eeCodec.encryptMessageForCloud(
            cryptoManager = cryptoManager,
            myId = myId,
            conv = conv,
            remotePeerPublicKeyBase64 = peer?.publicKeyBase64,
            msg = msg,
            mediaKeyBase64 = mediaKeyB64
        ) ?: return false

        val dto = MessageDto(
            clientMsgId = msg.messageId,
            conversationId = remoteConvUuid,
            senderId = myUserId,
            senderPeerId = myId.peerId,
            senderName = myId.displayName,
            msgType = msg.type,
            encryptedContent = encryptedPair.first,
            encryptedFileMeta = encryptedPair.second,
            storagePath = remoteStoragePath,
            replyToClientMsgId = msg.replyToMessageId,
            reactionsJson = msg.reactionsJson,
            status = MessageStatus.SENT,
            isEdited = msg.isEdited,
            isDeleted = msg.isDeleted,
            expiresAt = msg.expiresAt?.let { Instant.ofEpochMilli(it).toString() },
            clientTimestampMs = msg.timestamp
        )

        val res = chatService.upsertEncryptedMessage(dto)
        val saved = res.getOrNull() ?: return false
        database.messageDao().markSyncedToServer(
            messageId = msg.messageId,
            synced = true,
            remoteId = saved.id,
            storagePath = saved.storagePath
        )
        if (msg.status == MessageStatus.PENDING) {
            database.messageDao().updateStatus(msg.messageId, MessageStatus.SENT)
        }
        return true
    }

    suspend fun syncUnsyncedOutgoingMessages() {
        if (authService.currentUserId().isNullOrBlank()) return
        val unsynced = database.messageDao().getUnsyncedOutgoingMessages()
        for (msg in unsynced) {
            val conv = database.conversationDao().getConversation(msg.conversationId) ?: continue
            syncOutgoingMessage(conv, msg)
        }
    }

    suspend fun ensureRemoteConversationId(conv: ConversationEntity): String? {
        if (!conv.remoteConversationId.isNullOrBlank()) return conv.remoteConversationId
        val myUserId = authService.currentUserId() ?: return null
        val myId = database.identityDao().getIdentity() ?: return null

        if (!conv.isGroup) {
            val peerId = conv.peerId ?: return null
            var peer = database.peerDao().getPeer(peerId) ?: return null
            if (peer.supabaseUserId.isNullOrBlank()) {
                val remoteProfile = chatService.getProfileByPeerId(peerId) ?: return null
                peer = peer.copy(
                    supabaseUserId = remoteProfile.id,
                    username = remoteProfile.username,
                    avatarRemotePath = remoteProfile.avatarPath
                )
                database.peerDao().upsertPeer(peer)
            }
            val otherUid = peer.supabaseUserId ?: return null
            val remoteConv = chatService.getOrCreateDirectConversation(otherUid).getOrNull() ?: return null
            database.conversationDao().updateRemoteConversationId(conv.conversationId, remoteConv.id)
            realtimeService.joinConversationRoom(remoteConv.id)
            return remoteConv.id
        } else {
            val members = database.groupMemberDao().getMembers(conv.conversationId)
            val memberUserIds = mutableListOf<String>()
            val wrappedKeys = mutableMapOf<String, String>()
            val groupKey = conv.groupKeyBase64 ?: return null

            SupabaseE2eeCodec.wrapGroupKeyForMember(cryptoManager, groupKey, myId.publicKeyBase64)?.let {
                wrappedKeys[myUserId] = it
            }

            for (m in members) {
                if (m.peerId == myId.peerId) continue
                var peer = database.peerDao().getPeer(m.peerId)
                if (peer != null && peer.supabaseUserId.isNullOrBlank()) {
                    chatService.getProfileByPeerId(m.peerId)?.let { rp ->
                        peer = peer!!.copy(supabaseUserId = rp.id, username = rp.username)
                        database.peerDao().upsertPeer(peer!!)
                    }
                }
                val uid = peer?.supabaseUserId
                if (!uid.isNullOrBlank()) {
                    memberUserIds.add(uid)
                    SupabaseE2eeCodec.wrapGroupKeyForMember(cryptoManager, groupKey, peer!!.publicKeyBase64)?.let {
                        wrappedKeys[uid] = it
                    }
                }
            }
            val remoteConv = chatService.createGroupConversation(
                clientConvId = conv.conversationId,
                title = conv.title,
                memberUserIds = memberUserIds,
                encryptedKeysByUserId = wrappedKeys,
                senderPubKeyB64 = myId.publicKeyBase64
            ).getOrNull() ?: return null
            database.conversationDao().updateRemoteConversationId(conv.conversationId, remoteConv.id)
            realtimeService.joinConversationRoom(remoteConv.id)
            return remoteConv.id
        }
    }

    suspend fun syncAllFromServer() = syncMutex.withLock {
        val myUserId = authService.currentUserId() ?: return@withLock
        val myId = database.identityDao().getIdentity() ?: return@withLock
        _syncStatus.value = CloudSyncStatus.SYNCING

        runCatching {
            val contacts = chatService.fetchContacts(myUserId).getOrDefault(emptyList())
            contacts.forEach { c ->
                val existing = database.peerDao().getPeer(c.peerId)
                database.peerDao().upsertPeer(
                    PeerContactEntity(
                        peerId = c.peerId,
                        displayName = c.displayName,
                        bio = c.bio,
                        publicKeyBase64 = c.publicKeyB64,
                        fingerprint = c.fingerprint,
                        verified = c.verified || (existing?.verified == true),
                        lastSeenAt = existing?.lastSeenAt ?: 0L,
                        addedAt = existing?.addedAt ?: System.currentTimeMillis(),
                        lastLanHost = existing?.lastLanHost,
                        lastLanPort = existing?.lastLanPort,
                        supabaseUserId = c.contactUserId,
                        username = existing?.username,
                        avatarRemotePath = existing?.avatarRemotePath,
                        isOnline = c.contactUserId?.let { onlineUserIds.value.contains(it) } ?: false
                    )
                )
            }

            val remoteConvs = chatService.fetchConversations().getOrDefault(emptyList())
            for (rc in remoteConvs) {
                val members = chatService.fetchConversationMembers(rc.id).getOrDefault(emptyList())
                val localConv = ensureLocalConversationFromRemote(rc, members, myUserId, myId) ?: continue
                realtimeService.joinConversationRoom(rc.id)

                val remoteMsgs = chatService.fetchMessages(rc.id, limit = 100).getOrDefault(emptyList())
                for (rm in remoteMsgs) {
                    ingestRemoteMessage(rm, localConv, notifyIfNew = false, currentSettings = null)
                }
            }
            _syncStatus.value = CloudSyncStatus.SYNCED
        }.onFailure {
            _syncStatus.value = CloudSyncStatus.ERROR
        }
    }

    private suspend fun ensureLocalConversationFromRemote(
        rc: ConversationDto,
        members: List<ConversationMemberDto>,
        myUserId: String,
        myId: LocalIdentityEntity
    ): ConversationEntity? {
        database.conversationDao().getConversationByRemoteId(rc.id)?.let { return it }

        if (!rc.isGroup) {
            val otherMember = members.firstOrNull { it.userId != myUserId } ?: return null
            val profile = chatService.getProfileById(otherMember.userId) ?: return null
            val existingPeer = database.peerDao().getPeer(profile.peerId)
            val peer = PeerContactEntity(
                peerId = profile.peerId,
                displayName = profile.displayName,
                bio = profile.bio,
                publicKeyBase64 = profile.publicKeyB64,
                fingerprint = profile.fingerprint,
                verified = existingPeer?.verified ?: false,
                lastSeenAt = System.currentTimeMillis(),
                addedAt = existingPeer?.addedAt ?: System.currentTimeMillis(),
                supabaseUserId = profile.id,
                username = profile.username,
                avatarRemotePath = profile.avatarPath,
                isOnline = profile.isOnline
            )
            database.peerDao().upsertPeer(peer)
            val conv = ConversationEntity(
                conversationId = peer.peerId,
                title = peer.displayName,
                isGroup = false,
                peerId = peer.peerId,
                remoteConversationId = rc.id,
                avatarRemotePath = profile.avatarPath,
                lastMessageTimestamp = System.currentTimeMillis()
            )
            database.conversationDao().upsertConversation(conv)
            return conv
        } else {
            val myMember = members.firstOrNull { it.userId == myUserId }
            val groupKey = if (myMember?.encryptedGroupKey != null && myMember.keySenderPublicKeyB64 != null) {
                SupabaseE2eeCodec.unwrapGroupKeyFromMember(
                    cryptoManager,
                    myMember.encryptedGroupKey,
                    myMember.keySenderPublicKeyB64
                )
            } else null

            val localId = rc.clientConvId.ifBlank { "grp_${rc.id.take(16)}" }
            val conv = ConversationEntity(
                conversationId = localId,
                title = rc.title.ifBlank { "Group" },
                isGroup = true,
                peerId = null,
                groupKeyBase64 = groupKey,
                remoteConversationId = rc.id,
                avatarRemotePath = rc.avatarPath,
                lastMessageTimestamp = System.currentTimeMillis()
            )
            database.conversationDao().upsertConversation(conv)
            val localMembers = mutableListOf<GroupMemberEntity>()
            for (m in members) {
                val p = chatService.getProfileById(m.userId) ?: continue
                if (p.id != myUserId && database.peerDao().getPeer(p.peerId) == null) {
                    database.peerDao().upsertPeer(
                        PeerContactEntity(
                            peerId = p.peerId,
                            displayName = p.displayName,
                            bio = p.bio,
                            publicKeyBase64 = p.publicKeyB64,
                            fingerprint = p.fingerprint,
                            supabaseUserId = p.id,
                            username = p.username,
                            avatarRemotePath = p.avatarPath,
                            isOnline = p.isOnline
                        )
                    )
                }
                localMembers.add(
                    GroupMemberEntity(
                        conversationId = localId,
                        peerId = p.peerId,
                        displayName = p.displayName,
                        isAdmin = m.role == "owner" || m.role == "admin"
                    )
                )
            }
            database.groupMemberDao().upsertMembers(localMembers)
            return conv
        }
    }

    /**
     * Idempotent ingestion: deduplicates by client_msg_id (`messageId`) across P2P DataChannel,
     * Realtime Postgres Changes, and batch fetch syncs.
     */
    suspend fun ingestRemoteMessage(
        dto: MessageDto,
        knownConv: ConversationEntity? = null,
        notifyIfNew: Boolean = true,
        currentSettings: UserSettings? = null
    ) {
        val myId = database.identityDao().getIdentity() ?: return
        val existing = database.messageDao().getMessage(dto.clientMsgId)

        var conv = knownConv ?: database.conversationDao().getConversationByRemoteId(dto.conversationId)
        if (conv == null) {
            val remoteConvs = chatService.fetchConversations().getOrDefault(emptyList())
            val rc = remoteConvs.firstOrNull { it.id == dto.conversationId }
            if (rc != null) {
                val members = chatService.fetchConversationMembers(rc.id).getOrDefault(emptyList())
                val uid = authService.currentUserId()
                if (!uid.isNullOrBlank()) {
                    conv = ensureLocalConversationFromRemote(rc, members, uid, myId)
                }
            }
        }
        conv ?: return

        val peer = conv.peerId?.let { database.peerDao().getPeer(it) }
        val decrypted = SupabaseE2eeCodec.decryptMessageFromCloud(
            cryptoManager = cryptoManager,
            dto = dto,
            conv = conv,
            fallbackPeerPublicKeyBase64 = peer?.publicKeyBase64,
            myPeerId = myId.peerId
        )

        if (existing != null) {
            // Idempotent state reconciliation without duplicating or downgrading READ status
            val resolvedStatus = reconcileStatus(existing.status, dto.status)
            val resolvedText = if (dto.isDeleted) "" else (decrypted?.text ?: existing.textContent)
            database.messageDao().upsertMessage(
                existing.copy(
                    textContent = resolvedText,
                    reactionsJson = dto.reactionsJson,
                    status = resolvedStatus,
                    isEdited = dto.isEdited || existing.isEdited,
                    isDeleted = dto.isDeleted || existing.isDeleted,
                    remoteMessageId = dto.id ?: existing.remoteMessageId,
                    remoteStoragePath = dto.storagePath ?: existing.remoteStoragePath,
                    syncedToServer = true
                )
            )
            return
        }

        val isOutgoing = dto.senderPeerId == myId.peerId
        var localFilePath: String? = null
        if (!dto.isDeleted &&
            !dto.storagePath.isNullOrBlank() &&
            !decrypted?.mediaKeyBase64.isNullOrBlank() &&
            dto.msgType != MessageType.TEXT &&
            dto.msgType != MessageType.SYSTEM
        ) {
            val destFile = mediaManager.createIncomingFile(dto.msgType, decrypted?.fileName ?: "attachment")
            val dl = storageService.downloadAndDecryptChatMedia(
                storagePath = dto.storagePath,
                destFile = destFile,
                mediaAesKeyBase64 = decrypted!!.mediaKeyBase64!!
            )
            if (dl.isSuccess && destFile.exists() && destFile.length() > 0L) {
                localFilePath = destFile.absolutePath
            }
        }

        val entity = MessageEntity(
            messageId = dto.clientMsgId,
            conversationId = conv.conversationId,
            senderPeerId = dto.senderPeerId,
            senderName = decrypted?.senderName ?: dto.senderName,
            isOutgoing = isOutgoing,
            type = dto.msgType,
            textContent = if (dto.isDeleted) "" else (decrypted?.text ?: "[Encrypted]"),
            localFilePath = localFilePath,
            fileName = decrypted?.fileName,
            fileMimeType = decrypted?.fileMimeType,
            fileSizeBytes = decrypted?.fileSizeBytes ?: 0L,
            fileSha256 = decrypted?.fileSha256,
            mediaDurationMs = decrypted?.mediaDurationMs ?: 0L,
            replyToMessageId = dto.replyToClientMsgId,
            reactionsJson = dto.reactionsJson,
            status = dto.status,
            isEdited = dto.isEdited,
            isDeleted = dto.isDeleted,
            timestamp = dto.clientTimestampMs,
            remoteMessageId = dto.id,
            remoteStoragePath = dto.storagePath,
            syncedToServer = true
        )
        database.messageDao().upsertMessage(entity)

        val preview = when {
            entity.isDeleted -> "🗑"
            entity.type == MessageType.IMAGE -> "📷 ${entity.fileName ?: "Photo"}"
            entity.type == MessageType.VIDEO -> "🎥 ${entity.fileName ?: "Video"}"
            entity.type == MessageType.VOICE -> "🎤 Voice"
            entity.type == MessageType.FILE -> "📎 ${entity.fileName ?: "File"}"
            else -> entity.textContent
        }
        if (entity.timestamp >= conv.lastMessageTimestamp) {
            database.conversationDao().updateLastMessage(conv.conversationId, preview, entity.timestamp)
        }

        if (notifyIfNew && !isOutgoing && currentSettings != null) {
            onIncomingMessageCallback?.invoke(entity, currentSettings)
        }
    }

    suspend fun recordCallLog(
        callId: String,
        conversationId: String,
        peerId: String,
        peerName: String,
        callType: String,
        direction: String,
        status: String,
        durationSeconds: Int = 0
    ) {
        val log = CallLogEntity(
            callId = callId,
            conversationId = conversationId,
            peerId = peerId,
            peerName = peerName,
            callType = callType,
            direction = direction,
            status = status,
            startedAt = System.currentTimeMillis(),
            endedAt = if (status == "ended" || status == "missed" || status == "declined") System.currentTimeMillis() else null,
            durationSeconds = durationSeconds
        )
        database.callLogDao().upsertCallLog(log)

        val myUid = authService.currentUserId() ?: return
        val peerUid = database.peerDao().getPeer(peerId)?.supabaseUserId ?: return
        val convUuid = database.conversationDao().getConversation(conversationId)?.remoteConversationId
        val callerId = if (direction == "outgoing") myUid else peerUid
        val calleeId = if (direction == "outgoing") peerUid else myUid

        val res = chatService.insertCallLog(
            CallLogDto(
                callId = callId,
                conversationId = convUuid,
                callerId = callerId,
                calleeId = calleeId,
                callType = callType,
                status = status,
                durationSeconds = durationSeconds
            )
        )
        if (res.isSuccess) {
            database.callLogDao().upsertCallLog(log.copy(syncedToServer = true))
        }
    }

    companion object {
        fun reconcileStatus(localStatus: String, remoteStatus: String): String {
            val rank = mapOf(
                MessageStatus.FAILED to 0,
                MessageStatus.PENDING to 1,
                MessageStatus.SENT to 2,
                MessageStatus.DELIVERED to 3,
                MessageStatus.READ to 4
            )
            val l = rank[localStatus] ?: 0
            val r = rank[remoteStatus] ?: 0
            return if (r >= l) remoteStatus else localStatus
        }
    }
}
