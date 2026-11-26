package com.example.data.remote

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.status.SessionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

sealed class SupabaseAuthState {
    data object NotConfigured : SupabaseAuthState()
    data object Loading : SupabaseAuthState()
    data object SignedOut : SupabaseAuthState()
    data class SignedIn(
        val userId: String,
        val email: String?
    ) : SupabaseAuthState()
}

class SupabaseAuthService {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _authState = MutableStateFlow<SupabaseAuthState>(
        if (SupabaseConfig.hasValidConfiguration()) SupabaseAuthState.Loading
        else SupabaseAuthState.NotConfigured
    )
    val authState: StateFlow<SupabaseAuthState> = _authState.asStateFlow()

    private val client: SupabaseClient?
        get() = SupabaseConfig.getClientOrNull()

    val isConfigured: Boolean
        get() = SupabaseConfig.hasValidConfiguration()

    init {
        scope.launch {
            runCatching {
                val sb = client
                if (sb != null) {
                    sb.auth.sessionStatus.collect { status ->
                        _authState.value = when (status) {
                            is SessionStatus.Authenticated -> {
                                val user = status.session.user
                                SupabaseAuthState.SignedIn(
                                    userId = user?.id.orEmpty(),
                                    email = user?.email
                                )
                            }
                            is SessionStatus.NotAuthenticated -> SupabaseAuthState.SignedOut
                            is SessionStatus.Initializing -> SupabaseAuthState.Loading
                            is SessionStatus.RefreshFailure -> SupabaseAuthState.SignedOut
                        }
                    }
                } else {
                    _authState.value = SupabaseAuthState.NotConfigured
                }
            }.onFailure {
                if (_authState.value == SupabaseAuthState.Loading) {
                    _authState.value = if (isConfigured) SupabaseAuthState.SignedOut else SupabaseAuthState.NotConfigured
                }
            }
        }
    }

    fun currentUserId(): String? = runCatching { client?.auth?.currentUserOrNull()?.id }.getOrNull()

    fun currentEmail(): String? = runCatching { client?.auth?.currentUserOrNull()?.email }.getOrNull()

    suspend fun signUpWithEmail(
        email: String,
        password: String,
        displayName: String,
        username: String?,
        peerId: String,
        publicKeyBase64: String,
        fingerprint: String
    ): Result<String?> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase is not configured"))
        return runCatching {
            kotlinx.coroutines.withTimeout(15_000L) {
                sb.auth.signUpWith(Email) {
                    this.email = email.trim()
                    this.password = password
                    this.data = buildJsonObject {
                        put("display_name", displayName.trim())
                        if (!username.isNullOrBlank()) put("username", username.trim().lowercase())
                        put("peer_id", peerId)
                        put("public_key_b64", publicKeyBase64)
                        put("fingerprint", fingerprint)
                    }
                }
                sb.auth.currentUserOrNull()?.id
            }
        }.recoverCatching { err ->
            throw mapNetworkError(err)
        }
    }

    suspend fun signInWithEmail(email: String, password: String): Result<String> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase is not configured"))
        return runCatching {
            kotlinx.coroutines.withTimeout(15_000L) {
                sb.auth.signInWith(Email) {
                    this.email = email.trim()
                    this.password = password
                }
                sb.auth.currentUserOrNull()?.id
                    ?: throw IllegalStateException("Signed in without active user session")
            }
        }.recoverCatching { err ->
            throw mapNetworkError(err)
        }
    }

    suspend fun sendPasswordReset(email: String): Result<Unit> {
        val sb = client ?: return Result.failure(IllegalStateException("Supabase is not configured"))
        return runCatching {
            kotlinx.coroutines.withTimeout(15_000L) {
                sb.auth.resetPasswordForEmail(email.trim())
            }
        }.recoverCatching { err ->
            throw mapNetworkError(err)
        }
    }

    suspend fun signOut(): Result<Unit> {
        val sb = client ?: return Result.success(Unit)
        return runCatching {
            sb.auth.signOut()
        }
    }

    private fun mapNetworkError(err: Throwable): Throwable = when (err) {
        is kotlinx.coroutines.TimeoutCancellationException,
        is java.net.SocketTimeoutException ->
            IllegalStateException("Connection timed out while reaching Supabase server", err)
        is java.net.UnknownHostException,
        is java.net.ConnectException ->
            IllegalStateException("No internet connection or Supabase host unreachable", err)
        else -> err
    }
}
