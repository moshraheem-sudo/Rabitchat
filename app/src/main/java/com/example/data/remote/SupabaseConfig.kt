package com.example.data.remote

import android.content.Context
import android.util.Base64
import com.example.BuildConfig
import com.example.crypto.KeystoreCryptoManager
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.CodeVerifierCache
import io.github.jan.supabase.auth.MemoryCodeVerifierCache
import io.github.jan.supabase.auth.MemorySessionManager
import io.github.jan.supabase.auth.SessionManager
import io.github.jan.supabase.auth.user.UserSession
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.realtime.Realtime
import io.github.jan.supabase.storage.Storage
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

enum class ConnectionErrorKind {
    NO_INTERNET,
    DNS_FAILURE,
    TIMEOUT,
    SSL_ERROR,
    HTTP_ERROR,
    UNKNOWN
}

sealed class SupabaseConnectionStatus {
    data object NotConfigured : SupabaseConnectionStatus()
    data object Idle : SupabaseConnectionStatus()
    data object Checking : SupabaseConnectionStatus()
    data class Connected(
        val latencyMs: Long,
        val authStatusCode: Int,
        val restStatusCode: Int,
        val authHealthy: Boolean,
        val restHealthy: Boolean
    ) : SupabaseConnectionStatus()

    data class Error(
        val kind: ConnectionErrorKind,
        val latencyMs: Long,
        val httpCode: Int? = null,
        val details: String
    ) : SupabaseConnectionStatus()
}

/**
 * Central Supabase configuration, encrypted session storage, lazy client provider,
 * and real HTTPS server connectivity diagnostics.
 * Reads SUPABASE_URL and SUPABASE_PUBLISHABLE_KEY strictly from BuildConfig (Secrets Gradle Plugin).
 * Never embeds SERVICE_ROLE or sb_secret_ keys and safely stays in offline P2P mode if unconfigured.
 */
object SupabaseConfig {

    private const val SESSION_PREFS_NAME = "rabit_supabase_auth_prefs"
    private const val SESSION_KEY = "sealed_user_session_v1"

    private val sessionJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cryptoManager: KeystoreCryptoManager? = null

    @Volatile
    private var cachedClient: SupabaseClient? = null

    private val diagnosticHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private val _connectionStatus = MutableStateFlow<SupabaseConnectionStatus>(
        if (hasValidConfiguration()) SupabaseConnectionStatus.Idle else SupabaseConnectionStatus.NotConfigured
    )
    val connectionStatus: StateFlow<SupabaseConnectionStatus> = _connectionStatus.asStateFlow()

    fun init(context: Context, crypto: KeystoreCryptoManager? = null) {
        appContext = context.applicationContext
        cryptoManager = crypto ?: KeystoreCryptoManager(context.applicationContext)
    }

    fun currentUrl(): String = runCatching { BuildConfig.SUPABASE_URL.trim() }.getOrDefault("")

    fun currentPublishableKey(): String = runCatching { BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim() }.getOrDefault("")

    fun hasValidConfiguration(
        url: String = currentUrl(),
        publishableKey: String = currentPublishableKey()
    ): Boolean {
        val cleanUrl = url.trim().trimEnd('/')
        val cleanKey = publishableKey.trim()
        if (cleanUrl.isBlank() || cleanKey.isBlank()) return false
        if (cleanUrl.contains("YOUR_PROJECT_ID", ignoreCase = true)) return false
        if (cleanKey.contains("YOUR_SUPABASE", ignoreCase = true)) return false
        if (cleanKey.startsWith("sb_secret_", ignoreCase = true)) return false
        if (cleanKey.contains("service_role", ignoreCase = true)) return false
        val validScheme = cleanUrl.startsWith("https://") ||
            cleanUrl.startsWith("http://127.0.0.1") ||
            cleanUrl.startsWith("http://10.0.2.2")
        return validScheme && cleanUrl.length >= 14 && cleanKey.length >= 20
    }

    fun getClientOrNull(): SupabaseClient? {
        if (!hasValidConfiguration()) return null
        cachedClient?.let { return it }
        return synchronized(this) {
            cachedClient ?: runCatching {
                createClient(currentUrl(), currentPublishableKey())
            }.onFailure { err ->
                android.util.Log.e("SupabaseConfig", "Failed to initialize SupabaseClient", err)
            }.getOrNull()?.also {
                cachedClient = it
            }
        }
    }

    internal fun createClient(url: String, publishableKey: String): SupabaseClient {
        val ctx = appContext
        val crypto = cryptoManager
        val sessionMgr: SessionManager = if (ctx != null && crypto != null) {
            EncryptedPrefsSessionManager(ctx, crypto)
        } else {
            MemorySessionManager()
        }
        val verifierCache: CodeVerifierCache = if (ctx != null && crypto != null) {
            EncryptedPrefsCodeVerifierCache(ctx, crypto)
        } else {
            MemoryCodeVerifierCache()
        }

        return createSupabaseClient(
            supabaseUrl = url.trim().trimEnd('/'),
            supabaseKey = publishableKey.trim()
        ) {
            httpEngine = OkHttp.create {
                config {
                    connectTimeout(15, TimeUnit.SECONDS)
                    readTimeout(30, TimeUnit.SECONDS)
                    writeTimeout(30, TimeUnit.SECONDS)
                }
            }
            install(Auth) {
                scheme = "com.aistudio.rabit.q7m4xk"
                host = "auth-callback"
                alwaysAutoRefresh = true
                sessionManager = sessionMgr
                codeVerifierCache = verifierCache
            }
            install(Postgrest)
            install(Realtime)
            install(Storage)
        }
    }

    /**
     * Performs a REAL HTTPS connectivity diagnostic against Supabase Auth Health (/auth/v1/health)
     * and PostgREST OpenAPI root (/rest/v1/) using the Publishable Key.
     * Never returns fake success; classifies network, DNS, timeout, SSL, and HTTP errors cleanly.
     */
    suspend fun verifyServerConnection(
        url: String = currentUrl(),
        publishableKey: String = currentPublishableKey()
    ): SupabaseConnectionStatus = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim().trimEnd('/')
        val cleanKey = publishableKey.trim()
        if (!hasValidConfiguration(cleanUrl, cleanKey)) {
            _connectionStatus.value = SupabaseConnectionStatus.NotConfigured
            return@withContext SupabaseConnectionStatus.NotConfigured
        }

        _connectionStatus.value = SupabaseConnectionStatus.Checking
        val startedNs = System.nanoTime()

        val result = runCatching {
            val authReq = Request.Builder()
                .url("$cleanUrl/auth/v1/health")
                .header("apikey", cleanKey)
                .header("Accept", "application/json")
                .get()
                .build()

            val authCode = diagnosticHttpClient.newCall(authReq).execute().use { resp ->
                resp.code
            }

            val restReq = Request.Builder()
                .url("$cleanUrl/rest/v1/")
                .header("apikey", cleanKey)
                .header("Accept", "application/openapi+json, application/json")
                .get()
                .build()

            val restCode = diagnosticHttpClient.newCall(restReq).execute().use { resp ->
                resp.code
            }

            val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
            val authHealthy = authCode in 200..299
            val restHealthy = restCode in 200..299

            if (authHealthy || restHealthy) {
                SupabaseConnectionStatus.Connected(
                    latencyMs = elapsedMs,
                    authStatusCode = authCode,
                    restStatusCode = restCode,
                    authHealthy = authHealthy,
                    restHealthy = restHealthy
                )
            } else {
                val primaryCode = if (restCode >= 400) restCode else authCode
                SupabaseConnectionStatus.Error(
                    kind = ConnectionErrorKind.HTTP_ERROR,
                    latencyMs = elapsedMs,
                    httpCode = primaryCode,
                    details = "HTTP $primaryCode (auth=$authCode, rest=$restCode)"
                )
            }
        }.getOrElse { err ->
            val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
            val kind = classifyNetworkError(err)
            SupabaseConnectionStatus.Error(
                kind = kind,
                latencyMs = elapsedMs,
                httpCode = null,
                details = err.message ?: err.javaClass.simpleName
            )
        }

        _connectionStatus.value = result
        result
    }

    private fun classifyNetworkError(err: Throwable): ConnectionErrorKind = when (err) {
        is SocketTimeoutException -> ConnectionErrorKind.TIMEOUT
        is UnknownHostException -> ConnectionErrorKind.DNS_FAILURE
        is SSLException -> ConnectionErrorKind.SSL_ERROR
        is ConnectException -> ConnectionErrorKind.NO_INTERNET
        is IOException -> {
            val msg = err.message.orEmpty().lowercase()
            when {
                msg.contains("timeout") -> ConnectionErrorKind.TIMEOUT
                msg.contains("unable to resolve") || msg.contains("dns") -> ConnectionErrorKind.DNS_FAILURE
                else -> ConnectionErrorKind.NO_INTERNET
            }
        }
        else -> ConnectionErrorKind.UNKNOWN
    }

    private class EncryptedPrefsSessionManager(
        context: Context,
        private val crypto: KeystoreCryptoManager
    ) : SessionManager {
        private val prefs = context.getSharedPreferences(SESSION_PREFS_NAME, Context.MODE_PRIVATE)

        override suspend fun saveSession(session: UserSession) {
            runCatching {
                val rawJson = sessionJson.encodeToString(UserSession.serializer(), session)
                val sealed = crypto.sealWithKeystore(rawJson.toByteArray(Charsets.UTF_8))
                val encoded = Base64.encodeToString(sealed, Base64.NO_WRAP)
                prefs.edit().putString(SESSION_KEY, encoded).apply()
            }
        }

        override suspend fun loadSession(): UserSession? {
            return runCatching {
                val encoded = prefs.getString(SESSION_KEY, null) ?: return null
                val sealed = Base64.decode(encoded, Base64.NO_WRAP)
                val plain = crypto.unsealWithKeystore(sealed).toString(Charsets.UTF_8)
                sessionJson.decodeFromString(UserSession.serializer(), plain)
            }.getOrNull()
        }

        override suspend fun deleteSession() {
            runCatching {
                prefs.edit().remove(SESSION_KEY).apply()
            }
        }
    }

    private class EncryptedPrefsCodeVerifierCache(
        context: Context,
        private val crypto: KeystoreCryptoManager
    ) : CodeVerifierCache {
        private val prefs = context.getSharedPreferences(SESSION_PREFS_NAME, Context.MODE_PRIVATE)

        override suspend fun saveCodeVerifier(codeVerifier: String) {
            runCatching {
                val sealed = crypto.sealWithKeystore(codeVerifier.toByteArray(Charsets.UTF_8))
                val encoded = Base64.encodeToString(sealed, Base64.NO_WRAP)
                prefs.edit().putString("sealed_code_verifier_v1", encoded).apply()
            }
        }

        override suspend fun loadCodeVerifier(): String? {
            return runCatching {
                val encoded = prefs.getString("sealed_code_verifier_v1", null) ?: return null
                val sealed = Base64.decode(encoded, Base64.NO_WRAP)
                crypto.unsealWithKeystore(sealed).toString(Charsets.UTF_8)
            }.getOrNull()
        }

        override suspend fun deleteCodeVerifier() {
            runCatching {
                prefs.edit().remove("sealed_code_verifier_v1").apply()
            }
        }
    }
}
