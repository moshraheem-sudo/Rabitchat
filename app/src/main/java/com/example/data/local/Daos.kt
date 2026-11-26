package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface IdentityDao {
    @Query("SELECT * FROM local_identity WHERE id = 1")
    fun observeIdentity(): Flow<LocalIdentityEntity?>

    @Query("SELECT * FROM local_identity WHERE id = 1")
    suspend fun getIdentity(): LocalIdentityEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertIdentity(identity: LocalIdentityEntity)
}

@Dao
interface PeerDao {
    @Query("SELECT * FROM peer_contacts ORDER BY displayName ASC")
    fun observeAllPeers(): Flow<List<PeerContactEntity>>

    @Query("SELECT * FROM peer_contacts ORDER BY displayName ASC")
    suspend fun getAllPeers(): List<PeerContactEntity>

    @Query("SELECT * FROM peer_contacts WHERE peerId = :peerId")
    fun observePeer(peerId: String): Flow<PeerContactEntity?>

    @Query("SELECT * FROM peer_contacts WHERE peerId = :peerId")
    suspend fun getPeer(peerId: String): PeerContactEntity?

    @Query("SELECT * FROM peer_contacts WHERE supabaseUserId = :userId LIMIT 1")
    suspend fun getPeerBySupabaseUserId(userId: String): PeerContactEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPeer(peer: PeerContactEntity)

    @Query("UPDATE peer_contacts SET lastSeenAt = :timestamp WHERE peerId = :peerId")
    suspend fun updateLastSeen(peerId: String, timestamp: Long)

    @Query("UPDATE peer_contacts SET isOnline = :online WHERE supabaseUserId = :userId")
    suspend fun updateOnlineByUserId(userId: String, online: Boolean)

    @Query("UPDATE peer_contacts SET verified = :verified WHERE peerId = :peerId")
    suspend fun setVerified(peerId: String, verified: Boolean)

    @Query("UPDATE peer_contacts SET lastLanHost = :host, lastLanPort = :port WHERE peerId = :peerId")
    suspend fun updateLanEndpoint(peerId: String, host: String?, port: Int?)

    @Query("DELETE FROM peer_contacts WHERE peerId = :peerId")
    suspend fun deletePeer(peerId: String)
}

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations ORDER BY pinned DESC, lastMessageTimestamp DESC")
    fun observeAllConversations(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE isGroup = 1 ORDER BY lastMessageTimestamp DESC")
    fun observeGroups(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations ORDER BY lastMessageTimestamp DESC")
    suspend fun getAllConversations(): List<ConversationEntity>

    @Query("SELECT * FROM conversations WHERE conversationId = :conversationId")
    fun observeConversation(conversationId: String): Flow<ConversationEntity?>

    @Query("SELECT * FROM conversations WHERE conversationId = :conversationId")
    suspend fun getConversation(conversationId: String): ConversationEntity?

    @Query("SELECT * FROM conversations WHERE remoteConversationId = :remoteId LIMIT 1")
    suspend fun getConversationByRemoteId(remoteId: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(conversation: ConversationEntity)

    @Query("UPDATE conversations SET remoteConversationId = :remoteId WHERE conversationId = :conversationId")
    suspend fun updateRemoteConversationId(conversationId: String, remoteId: String)

    @Query("UPDATE conversations SET lastMessagePreview = :preview, lastMessageTimestamp = :timestamp WHERE conversationId = :conversationId")
    suspend fun updateLastMessage(conversationId: String, preview: String, timestamp: Long)

    @Query("UPDATE conversations SET unreadCount = unreadCount + 1 WHERE conversationId = :conversationId")
    suspend fun incrementUnread(conversationId: String)

    @Query("UPDATE conversations SET unreadCount = 0 WHERE conversationId = :conversationId")
    suspend fun clearUnread(conversationId: String)

    @Query("UPDATE conversations SET pinned = :pinned WHERE conversationId = :conversationId")
    suspend fun setPinned(conversationId: String, pinned: Boolean)

    @Query("DELETE FROM conversations WHERE conversationId = :conversationId")
    suspend fun deleteConversation(conversationId: String)
}

@Dao
interface GroupMemberDao {
    @Query("SELECT * FROM group_members WHERE conversationId = :conversationId ORDER BY displayName ASC")
    fun observeMembers(conversationId: String): Flow<List<GroupMemberEntity>>

    @Query("SELECT * FROM group_members WHERE conversationId = :conversationId")
    suspend fun getMembers(conversationId: String): List<GroupMemberEntity>

    @Query("SELECT * FROM group_members")
    suspend fun getAllMembers(): List<GroupMemberEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMember(member: GroupMemberEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMembers(members: List<GroupMemberEntity>)

    @Query("DELETE FROM group_members WHERE conversationId = :conversationId")
    suspend fun deleteGroupMembers(conversationId: String)
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC")
    fun observeMessages(conversationId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE messageId = :messageId")
    suspend fun getMessage(messageId: String): MessageEntity?

    @Query("SELECT * FROM messages ORDER BY timestamp ASC")
    suspend fun getAllMessages(): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND isOutgoing = 1 AND status = 'PENDING' ORDER BY timestamp ASC")
    suspend fun getPendingOutgoingMessages(conversationId: String): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE isOutgoing = 1 AND status = 'PENDING' ORDER BY timestamp ASC")
    suspend fun getAllPendingOutgoingMessages(): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE isOutgoing = 1 AND syncedToServer = 0 ORDER BY timestamp ASC")
    suspend fun getUnsyncedOutgoingMessages(): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE isDeleted = 0 AND (textContent LIKE '%' || :query || '%' OR fileName LIKE '%' || :query || '%') ORDER BY timestamp DESC LIMIT 100")
    fun searchMessages(query: String): Flow<List<MessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(message: MessageEntity)

    @Query("UPDATE messages SET status = :status WHERE messageId = :messageId")
    suspend fun updateStatus(messageId: String, status: String)

    @Query("UPDATE messages SET syncedToServer = :synced, remoteMessageId = :remoteId, remoteStoragePath = COALESCE(:storagePath, remoteStoragePath) WHERE messageId = :messageId")
    suspend fun markSyncedToServer(messageId: String, synced: Boolean, remoteId: String?, storagePath: String?)

    @Query("UPDATE messages SET status = 'READ' WHERE conversationId = :conversationId AND isOutgoing = 1 AND status IN ('SENT', 'DELIVERED')")
    suspend fun markOutgoingAsRead(conversationId: String)

    @Query("UPDATE messages SET textContent = :newText, isEdited = 1 WHERE messageId = :messageId")
    suspend fun editMessageText(messageId: String, newText: String)

    @Query("UPDATE messages SET isDeleted = 1, textContent = '', localFilePath = NULL, fileName = NULL WHERE messageId = :messageId")
    suspend fun softDeleteMessage(messageId: String)

    @Query("UPDATE messages SET reactionsJson = :reactionsJson WHERE messageId = :messageId")
    suspend fun updateReactions(messageId: String, reactionsJson: String)

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteConversationMessages(conversationId: String)

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND timestamp < :cutoffTs")
    suspend fun getExpiredMessages(conversationId: String, cutoffTs: Long): List<MessageEntity>

    @Query("DELETE FROM messages WHERE conversationId = :conversationId AND timestamp < :cutoffTs")
    suspend fun deleteExpiredMessages(conversationId: String, cutoffTs: Long)

    @Query("SELECT COUNT(*) FROM messages")
    fun observeTotalMessageCount(): Flow<Int>
}

@Dao
interface CallLogDao {
    @Query("SELECT * FROM call_logs ORDER BY startedAt DESC LIMIT 100")
    fun observeCallLogs(): Flow<List<CallLogEntity>>

    @Query("SELECT * FROM call_logs WHERE callId = :callId")
    suspend fun getCallLog(callId: String): CallLogEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCallLog(callLog: CallLogEntity)
}
