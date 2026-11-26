package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.rabitDataStore: DataStore<Preferences> by preferencesDataStore(name = "rabit_settings")

data class UserSettings(
    val language: String = "ar", // "ar" (Arabic RTL) or "en" (English LTR)
    val themeMode: String = "system", // "system", "light", "dark"
    val readReceiptsEnabled: Boolean = true,
    val typingIndicatorsEnabled: Boolean = true,
    val zeroContentNotifications: Boolean = true,
    val screenSecurityEnabled: Boolean = false,
    val lanDiscoveryEnabled: Boolean = true,
    val internetRelayEnabled: Boolean = true, // Built-in zero-storage ephemeral relay (X-Cache: no)
    val stunServerUrl: String = "stun:stun.cloudflare.com:3478",
    val secondaryStunUrl: String = "stun:stun.l.google.com:19302",
    val turnServerUrl: String = "turn:openrelay.metered.ca:443",
    val turnUsername: String = "openrelayproject",
    val turnCredential: String = "openrelayproject",
    val signalingWorkerUrl: String = "" // Optional custom self-hosted Cloudflare Worker override
)

class AppPreferences(private val context: Context) {

    private object Keys {
        val LANGUAGE = stringPreferencesKey("language")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val READ_RECEIPTS = booleanPreferencesKey("read_receipts")
        val TYPING_INDICATORS = booleanPreferencesKey("typing_indicators")
        val ZERO_CONTENT_NOTIFICATIONS = booleanPreferencesKey("zero_content_notifications")
        val SCREEN_SECURITY = booleanPreferencesKey("screen_security")
        val LAN_DISCOVERY = booleanPreferencesKey("lan_discovery")
        val INTERNET_RELAY = booleanPreferencesKey("internet_relay")
        val STUN_URL = stringPreferencesKey("stun_url")
        val SECONDARY_STUN_URL = stringPreferencesKey("secondary_stun_url")
        val TURN_URL = stringPreferencesKey("turn_url")
        val TURN_USER = stringPreferencesKey("turn_user")
        val TURN_PASS = stringPreferencesKey("turn_pass")
        val SIGNALING_URL = stringPreferencesKey("signaling_url")
        val DISAPPEARING_TIMERS = stringPreferencesKey("disappearing_timers_json")
        val PINNED_MESSAGES = stringPreferencesKey("pinned_messages_json")
    }

    val settingsFlow: Flow<UserSettings> = context.rabitDataStore.data.map { prefs ->
        UserSettings(
            language = prefs[Keys.LANGUAGE] ?: "ar",
            themeMode = prefs[Keys.THEME_MODE] ?: "system",
            readReceiptsEnabled = prefs[Keys.READ_RECEIPTS] ?: true,
            typingIndicatorsEnabled = prefs[Keys.TYPING_INDICATORS] ?: true,
            zeroContentNotifications = prefs[Keys.ZERO_CONTENT_NOTIFICATIONS] ?: true,
            screenSecurityEnabled = prefs[Keys.SCREEN_SECURITY] ?: false,
            lanDiscoveryEnabled = prefs[Keys.LAN_DISCOVERY] ?: true,
            internetRelayEnabled = prefs[Keys.INTERNET_RELAY] ?: true,
            stunServerUrl = prefs[Keys.STUN_URL] ?: "stun:stun.cloudflare.com:3478",
            secondaryStunUrl = prefs[Keys.SECONDARY_STUN_URL] ?: "stun:stun.l.google.com:19302",
            turnServerUrl = prefs[Keys.TURN_URL] ?: "turn:openrelay.metered.ca:443",
            turnUsername = prefs[Keys.TURN_USER] ?: "openrelayproject",
            turnCredential = prefs[Keys.TURN_PASS] ?: "openrelayproject",
            signalingWorkerUrl = prefs[Keys.SIGNALING_URL] ?: ""
        )
    }

    val disappearingTimersFlow: Flow<Map<String, Long>> = context.rabitDataStore.data.map { prefs ->
        parseLongMap(prefs[Keys.DISAPPEARING_TIMERS])
    }

    val pinnedMessagesFlow: Flow<Map<String, String>> = context.rabitDataStore.data.map { prefs ->
        parseStringMap(prefs[Keys.PINNED_MESSAGES])
    }

    suspend fun setDisappearingTimer(conversationId: String, seconds: Long) {
        context.rabitDataStore.edit { prefs ->
            val map = parseLongMap(prefs[Keys.DISAPPEARING_TIMERS]).toMutableMap()
            if (seconds <= 0L) map.remove(conversationId) else map[conversationId] = seconds
            val obj = org.json.JSONObject()
            map.forEach { (k, v) -> obj.put(k, v) }
            prefs[Keys.DISAPPEARING_TIMERS] = obj.toString()
        }
    }

    suspend fun setPinnedMessage(conversationId: String, messageId: String?) {
        context.rabitDataStore.edit { prefs ->
            val map = parseStringMap(prefs[Keys.PINNED_MESSAGES]).toMutableMap()
            if (messageId.isNullOrBlank()) map.remove(conversationId) else map[conversationId] = messageId
            val obj = org.json.JSONObject()
            map.forEach { (k, v) -> obj.put(k, v) }
            prefs[Keys.PINNED_MESSAGES] = obj.toString()
        }
    }

    private fun parseLongMap(raw: String?): Map<String, Long> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = org.json.JSONObject(raw)
            val result = mutableMapOf<String, Long>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                result[k] = obj.optLong(k, 0L)
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun parseStringMap(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = org.json.JSONObject(raw)
            val result = mutableMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k)
                if (v.isNotBlank()) result[k] = v
            }
            result
        }.getOrDefault(emptyMap())
    }

    suspend fun updateLanguage(lang: String) {
        context.rabitDataStore.edit { it[Keys.LANGUAGE] = lang }
    }

    suspend fun updateThemeMode(mode: String) {
        context.rabitDataStore.edit { it[Keys.THEME_MODE] = mode }
    }

    suspend fun updateReadReceipts(enabled: Boolean) {
        context.rabitDataStore.edit { it[Keys.READ_RECEIPTS] = enabled }
    }

    suspend fun updateTypingIndicators(enabled: Boolean) {
        context.rabitDataStore.edit { it[Keys.TYPING_INDICATORS] = enabled }
    }

    suspend fun updateZeroContentNotifications(enabled: Boolean) {
        context.rabitDataStore.edit { it[Keys.ZERO_CONTENT_NOTIFICATIONS] = enabled }
    }

    suspend fun updateScreenSecurity(enabled: Boolean) {
        context.rabitDataStore.edit { it[Keys.SCREEN_SECURITY] = enabled }
    }

    suspend fun updateLanDiscovery(enabled: Boolean) {
        context.rabitDataStore.edit { it[Keys.LAN_DISCOVERY] = enabled }
    }

    suspend fun updateInternetRelay(enabled: Boolean) {
        context.rabitDataStore.edit { it[Keys.INTERNET_RELAY] = enabled }
    }

    suspend fun updateNetworkConfig(
        stunUrl: String,
        secondaryStunUrl: String,
        turnUrl: String,
        turnUser: String,
        turnPass: String,
        signalingUrl: String
    ) {
        context.rabitDataStore.edit {
            it[Keys.STUN_URL] = stunUrl.trim().ifBlank { "stun:stun.cloudflare.com:3478" }
            it[Keys.SECONDARY_STUN_URL] = secondaryStunUrl.trim().ifBlank { "stun:stun.l.google.com:19302" }
            it[Keys.TURN_URL] = turnUrl.trim()
            it[Keys.TURN_USER] = turnUser.trim()
            it[Keys.TURN_PASS] = turnPass.trim()
            it[Keys.SIGNALING_URL] = signalingUrl.trim()
        }
    }
}
