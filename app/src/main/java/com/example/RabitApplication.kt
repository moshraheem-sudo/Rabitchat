package com.example

import android.app.Application
import com.example.crypto.KeystoreCryptoManager
import com.example.data.local.AppPreferences
import com.example.data.local.RabitDatabase
import com.example.data.remote.SupabaseAuthService
import com.example.data.remote.SupabaseChatService
import com.example.data.remote.SupabaseConfig
import com.example.data.remote.SupabaseRealtimeService
import com.example.data.remote.SupabaseStorageService
import com.example.data.remote.SupabaseSyncManager
import com.example.data.repository.RabitRepository
import com.example.media.EncryptedBackupManager
import com.example.media.LocalNotificationHelper
import com.example.media.VaultMediaManager
import com.example.p2p.LanDiscoveryManager
import com.example.p2p.SignalingWebSocketClient
import com.example.p2p.WebRtcP2pEngine

class RabitApplication : Application() {

    lateinit var repository: RabitRepository
        private set

    override fun onCreate() {
        super.onCreate()
        val cryptoManager = KeystoreCryptoManager(this)
        SupabaseConfig.init(this, cryptoManager)
        val database = RabitDatabase.getInstance(this, cryptoManager)
        val preferences = AppPreferences(this)
        val mediaManager = VaultMediaManager(this)
        val notificationHelper = LocalNotificationHelper(this)
        val backupManager = EncryptedBackupManager(this, database, cryptoManager)
        val p2pEngine = WebRtcP2pEngine(this)
        val lanDiscovery = LanDiscoveryManager(this)
        val signalingClient = SignalingWebSocketClient()

        val supabaseAuth = SupabaseAuthService()
        val supabaseChat = SupabaseChatService()
        val supabaseRealtime = SupabaseRealtimeService()
        val supabaseStorage = SupabaseStorageService(cryptoManager)
        val supabaseSync = SupabaseSyncManager(
            database = database,
            cryptoManager = cryptoManager,
            mediaManager = mediaManager,
            authService = supabaseAuth,
            chatService = supabaseChat,
            realtimeService = supabaseRealtime,
            storageService = supabaseStorage
        )

        repository = RabitRepository(
            context = this,
            cryptoManager = cryptoManager,
            database = database,
            preferences = preferences,
            mediaManager = mediaManager,
            notificationHelper = notificationHelper,
            backupManager = backupManager,
            p2pEngine = p2pEngine,
            lanDiscovery = lanDiscovery,
            signalingClient = signalingClient,
            supabaseSync = supabaseSync
        )
    }

    override fun onTerminate() {
        super.onTerminate()
        if (::repository.isInitialized) {
            repository.lanDiscovery.stop()
            repository.signalingClient.disconnect()
            repository.supabaseSync.realtimeService.stopSession()
            repository.p2pEngine.shutdown()
        }
    }
}
