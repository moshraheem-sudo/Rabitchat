package com.example.data.remote

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.time.Instant

class SupabaseChatService {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private inline fun <reified T> toJsonObj(value: T): JsonObject =
        json.encodeToJsonElement(value).jsonObject

    private val client: SupabaseClient?
        get() = SupabaseConfig.getClientOrNull()

    suspend fun upsertOwnProfile(profile: ProfileDto): Result<ProfileDto> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        return runCatching {
            sb.postgrest.from("profiles").upsert(profile) {
                onConflict = "id"
                select()
            }.decodeSingle<ProfileDto>()
        }
    }

    suspend fun updatePresence(userId: String, online: Boolean) {
        val sb = client ?: return
        runCatching {
            sb.postgrest.from("profiles").update(
                ProfilePresencePatch(
                    isOnline = online,
                    lastSeenAt = Instant.now().toString()
                )
            ) {
                filter { eq("id", userId) }
            }
        }
    }

    suspend fun getProfileById(userId: String): ProfileDto? {
        val sb = client ?: return null
        return runCatching {
            sb.postgrest.from("profiles").select {
                filter { eq("id", userId) }
            }.decodeSingleOrNull<ProfileDto>()
        }.getOrNull()
    }

    suspend fun getProfileByPeerId(peerId: String): ProfileDto? {
        val sb = client ?: return null
        return runCatching {
            sb.postgrest.from("profiles").select {
                filter { eq("peer_id", peerId) }
            }.decodeSingleOrNull<ProfileDto>()
        }.getOrNull()
    }

    suspend fun searchProfiles(query: String): Result<List<ProfileDto>> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        val clean = query.trim()
        if (clean.length < 2) return Result.success(emptyList())
        return runCatching {
            sb.postgrest.rpc(
                function = "search_profiles",
                parameters = toJsonObj(SearchProfilesParams(clean))
            ).decodeList<ProfileDto>()
        }
    }

    suspend fun upsertContact(contact: UserContactDto): Result<Unit> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        return runCatching {
            sb.postgrest.from("user_contacts").upsert(contact) {
                onConflict = "owner_id,peer_id"
            }
        }
    }

    suspend fun fetchContacts(ownerId: String): Result<List<UserContactDto>> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        return runCatching {
            sb.postgrest.from("user_contacts").select {
                filter { eq("owner_id", ownerId) }
            }.decodeList<UserContactDto>()
        }
    }

    suspend fun getOrCreateDirectConversation(otherUserId: String): Result<ConversationDto> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        return runCatching {
            sb.postgrest.rpc(
                function = "create_or_get_direct_conversation",
                parameters = toJsonObj(CreateDirectConvParams(otherUserId))
            ).decodeSingle<ConversationDto>()
        }
    }

    suspend fun createGroupConversation(
        clientConvId: String,
        title: String,
        memberUserIds: List<String>,
        encryptedKeysByUserId: Map<String, String>,
        senderPubKeyB64: String
    ): Result<ConversationDto> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        return runCatching {
            sb.postgrest.rpc(
                function = "create_group_conversation",
                parameters = toJsonObj(
                    CreateGroupConvParams(
                        clientConvId = clientConvId,
                        title = title,
                        memberIds = memberUserIds,
                        encryptedKeys = encryptedKeysByUserId,
                        senderPubKey = senderPubKeyB64
                    )
                )
            ).decodeSingle<ConversationDto>()
        }
    }

    suspend fun fetchConversations(): Result<List<ConversationDto>> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        return runCatching {
            sb.postgrest.from("conversations").select {
                order("last_message_at", Order.DESCENDING)
            }.decodeList<ConversationDto>()
        }
    }

    suspend fun fetchConversationMembers(conversationUuid: String): Result<List<ConversationMemberDto>> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        return runCatching {
            sb.postgrest.from("conversation_members").select {
                filter { eq("conversation_id", conversationUuid) }
            }.decodeList<ConversationMemberDto>()
        }
    }

    suspend fun upsertEncryptedMessage(message: MessageDto): Result<MessageDto> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        return runCatching {
            sb.postgrest.from("messages").upsert(message) {
                onConflict = "client_msg_id"
                select()
            }.decodeSingle<MessageDto>()
        }
    }

    suspend fun fetchMessages(conversationUuid: String, limit: Long = 100): Result<List<MessageDto>> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        return runCatching {
            sb.postgrest.from("messages").select {
                filter { eq("conversation_id", conversationUuid) }
                order("client_timestamp_ms", Order.ASCENDING)
                limit(limit)
            }.decodeList<MessageDto>()
        }
    }

    suspend fun updateMessageEdit(clientMsgId: String, encryptedContent: String): Result<Unit> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        return runCatching {
            sb.postgrest.from("messages").update(
                MessageEditPatch(encryptedContent = encryptedContent, isEdited = true)
            ) {
                filter { eq("client_msg_id", clientMsgId) }
            }
        }
    }

    suspend fun softDeleteMessage(clientMsgId: String): Result<Unit> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        return runCatching {
            sb.postgrest.from("messages").update(
                MessageDeletePatch()
            ) {
                filter { eq("client_msg_id", clientMsgId) }
            }
        }
    }

    suspend fun updateMessageReactions(clientMsgId: String, reactionsJson: String): Result<Unit> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        return runCatching {
            sb.postgrest.from("messages").update(
                MessageReactionsPatch(reactionsJson = reactionsJson)
            ) {
                filter { eq("client_msg_id", clientMsgId) }
            }
        }
    }

    suspend fun markConversationRead(conversationUuid: String): Result<Unit> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        return runCatching {
            sb.postgrest.rpc(
                function = "mark_conversation_messages_read",
                parameters = toJsonObj(MarkReadParams(conversationUuid))
            )
        }
    }

    suspend fun insertCallLog(callLog: CallLogDto): Result<Unit> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        return runCatching {
            sb.postgrest.from("call_logs").upsert(callLog) {
                onConflict = "call_id"
            }
        }
    }

    suspend fun updateCallLog(
        callId: String,
        status: String,
        endedAt: String? = null,
        durationSeconds: Int? = null
    ): Result<Unit> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase not configured"))
        return runCatching {
            sb.postgrest.from("call_logs").update(
                CallLogUpdatePatch(
                    status = status,
                    endedAt = endedAt,
                    durationSeconds = durationSeconds
                )
            ) {
                filter { eq("call_id", callId) }
            }
        }
    }
}
