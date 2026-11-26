package com.example.data.remote

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.realtime.PostgresAction
import io.github.jan.supabase.realtime.Realtime
import io.github.jan.supabase.realtime.RealtimeChannel
import io.github.jan.supabase.realtime.broadcast
import io.github.jan.supabase.realtime.broadcastFlow
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.decodeRecord
import io.github.jan.supabase.realtime.postgresChangeFlow
import io.github.jan.supabase.realtime.presenceDataFlow
import io.github.jan.supabase.realtime.realtime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

enum class SupabaseRealtimeStatus {
    NOT_CONFIGURED,
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

class SupabaseRealtimeService {

    interface Listener {
        fun onRemoteMessageUpsert(message: MessageDto)
        fun onRemoteConversationChanged(conversation: ConversationDto)
        fun onRemoteSignalingFrame(frame: SignalingBroadcastDto)
        fun onRemoteTyping(typing: TypingBroadcastDto)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    private val _status = MutableStateFlow(
        if (SupabaseConfig.hasValidConfiguration()) SupabaseRealtimeStatus.DISCONNECTED
        else SupabaseRealtimeStatus.NOT_CONFIGURED
    )
    val status: StateFlow<SupabaseRealtimeStatus> = _status.asStateFlow()

    private val _onlineUserIds = MutableStateFlow<Set<String>>(emptySet())
    val onlineUserIds: StateFlow<Set<String>> = _onlineUserIds.asStateFlow()

    private var listener: Listener? = null
    private var activeUserId: String? = null
    private var statusJob: Job? = null
    private var signalingChannel: RealtimeChannel? = null
    private var dbSyncChannel: RealtimeChannel? = null
    private var presenceChannel: RealtimeChannel? = null
    private val roomChannels = ConcurrentHashMap<String, RealtimeChannel>()

    private val client: SupabaseClient?
        get() = SupabaseConfig.getClientOrNull()

    fun setListener(l: Listener) {
        listener = l
    }

    fun startSession(userId: String, peerId: String) {
        val sb = client ?: run {
            _status.value = SupabaseRealtimeStatus.NOT_CONFIGURED
            return
        }
        if (activeUserId == userId && _status.value == SupabaseRealtimeStatus.CONNECTED) return

        stopSession()
        activeUserId = userId
        _status.value = SupabaseRealtimeStatus.CONNECTING

        statusJob = sb.realtime.status.onEach { rtStatus ->
            _status.value = when (rtStatus) {
                Realtime.Status.CONNECTED -> SupabaseRealtimeStatus.CONNECTED
                Realtime.Status.CONNECTING -> SupabaseRealtimeStatus.CONNECTING
                Realtime.Status.DISCONNECTED -> SupabaseRealtimeStatus.DISCONNECTED
            }
        }.launchIn(scope)

        scope.launch {
            runCatching {
                sb.realtime.connect()
                subscribeSignalingChannel(sb, userId)
                subscribeDatabaseChanges(sb)
                subscribeGlobalPresence(sb, userId, peerId)
            }.onFailure {
                _status.value = SupabaseRealtimeStatus.ERROR
            }
        }
    }

    private suspend fun subscribeSignalingChannel(sb: SupabaseClient, userId: String) {
        val ch = sb.channel("signaling:$userId") {
            isPrivate = true
        }
        ch.broadcastFlow<SignalingBroadcastDto>(event = "signal").onEach { frame ->
            if (frame.fromUserId != userId) {
                listener?.onRemoteSignalingFrame(frame)
            }
        }.launchIn(scope)
        ch.subscribe(blockUntilSubscribed = true)
        signalingChannel = ch
    }

    private suspend fun subscribeDatabaseChanges(sb: SupabaseClient) {
        val ch = sb.channel("db-sync-${System.currentTimeMillis()}")
        ch.postgresChangeFlow<PostgresAction>(schema = "public") {
            table = "messages"
        }.onEach { action ->
            val dto = when (action) {
                is PostgresAction.Insert -> runCatching { action.decodeRecord<MessageDto>() }.getOrNull()
                is PostgresAction.Update -> runCatching { action.decodeRecord<MessageDto>() }.getOrNull()
                else -> null
            }
            if (dto != null) {
                listener?.onRemoteMessageUpsert(dto)
            }
        }.launchIn(scope)

        ch.postgresChangeFlow<PostgresAction>(schema = "public") {
            table = "conversations"
        }.onEach { action ->
            val conv = when (action) {
                is PostgresAction.Insert -> runCatching { action.decodeRecord<ConversationDto>() }.getOrNull()
                is PostgresAction.Update -> runCatching { action.decodeRecord<ConversationDto>() }.getOrNull()
                else -> null
            }
            if (conv != null) {
                listener?.onRemoteConversationChanged(conv)
            }
        }.launchIn(scope)

        ch.subscribe(blockUntilSubscribed = true)
        dbSyncChannel = ch
    }

    private suspend fun subscribeGlobalPresence(sb: SupabaseClient, userId: String, peerId: String) {
        val ch = sb.channel("presence:global") {
            isPrivate = true
        }
        ch.presenceDataFlow<PresenceStateDto>().onEach { presences ->
            _onlineUserIds.value = presences.mapNotNull { p ->
                p.userId.takeIf { it.isNotBlank() }
            }.toSet()
        }.launchIn(scope)
        ch.subscribe(blockUntilSubscribed = true)
        runCatching {
            ch.track(
                kotlinx.serialization.json.buildJsonObject {
                    put("user_id", kotlinx.serialization.json.JsonPrimitive(userId))
                    put("peer_id", kotlinx.serialization.json.JsonPrimitive(peerId))
                    put("online_at", kotlinx.serialization.json.JsonPrimitive(System.currentTimeMillis()))
                }
            )
        }
        presenceChannel = ch
    }

    suspend fun joinConversationRoom(conversationUuid: String) {
        val sb = client ?: return
        if (roomChannels.containsKey(conversationUuid)) return
        runCatching {
            val ch = sb.channel("room:$conversationUuid") {
                isPrivate = true
            }
            ch.broadcastFlow<TypingBroadcastDto>(event = "typing").onEach { typing ->
                if (typing.senderUserId != activeUserId) {
                    listener?.onRemoteTyping(typing)
                }
            }.launchIn(scope)
            ch.subscribe(blockUntilSubscribed = true)
            roomChannels[conversationUuid] = ch
        }
    }

    suspend fun sendTypingBroadcast(typing: TypingBroadcastDto) {
        val sb = client ?: return
        runCatching {
            joinConversationRoom(typing.conversationUuid)
            roomChannels[typing.conversationUuid]?.broadcast(
                event = "typing",
                message = typing
            )
        }
    }

    suspend fun sendSignalingFrame(targetUserId: String, frame: SignalingBroadcastDto): Boolean {
        val sb = client ?: return false
        return runCatching {
            val ch = sb.channel("signaling:$targetUserId") {
                isPrivate = true
            }
            ch.subscribe(blockUntilSubscribed = true)
            ch.broadcast(event = "signal", message = frame)
            if (targetUserId != activeUserId) {
                ch.unsubscribe()
                sb.realtime.removeChannel(ch)
            }
            true
        }.getOrDefault(false)
    }

    fun stopSession() {
        statusJob?.cancel()
        statusJob = null
        activeUserId = null
        val sb = client
        scope.launch {
            runCatching {
                signalingChannel?.let {
                    it.unsubscribe()
                    sb?.realtime?.removeChannel(it)
                }
                dbSyncChannel?.let {
                    it.unsubscribe()
                    sb?.realtime?.removeChannel(it)
                }
                presenceChannel?.let {
                    it.untrack()
                    it.unsubscribe()
                    sb?.realtime?.removeChannel(it)
                }
                roomChannels.values.forEach {
                    it.unsubscribe()
                    sb?.realtime?.removeChannel(it)
                }
                roomChannels.clear()
                sb?.realtime?.disconnect()
            }
        }
        signalingChannel = null
        dbSyncChannel = null
        presenceChannel = null
        _onlineUserIds.value = emptySet()
        _status.value = if (SupabaseConfig.hasValidConfiguration()) {
            SupabaseRealtimeStatus.DISCONNECTED
        } else {
            SupabaseRealtimeStatus.NOT_CONFIGURED
        }
    }
}
