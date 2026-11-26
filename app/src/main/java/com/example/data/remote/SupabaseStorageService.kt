package com.example.data.remote

import android.util.Base64
import com.example.crypto.KeystoreCryptoManager
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.storage.storage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import javax.crypto.spec.SecretKeySpec

/**
 * Handles encrypted media & avatar storage with Supabase Storage:
 * - Chat attachments are encrypted client-side (AES-256-GCM) BEFORE upload to `chat-media/<conv_uuid>/<msg_id>.enc`.
 * - Downloaded blobs are decrypted locally into VaultMediaManager's private vault.
 */
class SupabaseStorageService(
    private val cryptoManager: KeystoreCryptoManager
) {
    private val client: SupabaseClient?
        get() = SupabaseConfig.getClientOrNull()

    suspend fun uploadEncryptedChatMedia(
        conversationUuid: String,
        clientMsgId: String,
        localFile: File,
        mediaAesKeyBase64: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val sb = client ?: return@withContext Result.failure(IllegalStateException("Supabase not configured"))
        if (!localFile.exists()) return@withContext Result.failure(IllegalArgumentException("Local media missing"))
        runCatching {
            val plainBytes = localFile.readBytes()
            val key = SecretKeySpec(Base64.decode(mediaAesKeyBase64, Base64.NO_WRAP), "AES")
            val cipherB64 = cryptoManager.encryptAesGcm(plainBytes, key)
            val cipherBytes = cipherB64.toByteArray(Charsets.UTF_8)
            val storagePath = "$conversationUuid/$clientMsgId.enc"
            sb.storage.from("chat-media").upload(
                path = storagePath,
                data = cipherBytes
            ) {
                upsert = true
            }
            storagePath
        }
    }

    suspend fun downloadAndDecryptChatMedia(
        storagePath: String,
        destFile: File,
        mediaAesKeyBase64: String
    ): Result<File> = withContext(Dispatchers.IO) {
        val sb = client ?: return@withContext Result.failure(IllegalStateException("Supabase not configured"))
        runCatching {
            val encryptedBytes = sb.storage.from("chat-media").downloadAuthenticated(storagePath)
            val cipherB64 = String(encryptedBytes, Charsets.UTF_8)
            val key = SecretKeySpec(Base64.decode(mediaAesKeyBase64, Base64.NO_WRAP), "AES")
            val plainBytes = cryptoManager.decryptAesGcm(cipherB64, key)
            destFile.parentFile?.mkdirs()
            FileOutputStream(destFile).use { fos ->
                fos.write(plainBytes)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            destFile
        }
    }

    suspend fun uploadAvatar(userId: String, jpegBytes: ByteArray): Result<String> = withContext(Dispatchers.IO) {
        val sb = client ?: return@withContext Result.failure(IllegalStateException("Supabase not configured"))
        runCatching {
            val path = "$userId/avatar.jpg"
            sb.storage.from("avatars").upload(
                path = path,
                data = jpegBytes
            ) {
                upsert = true
            }
            path
        }
    }

    suspend fun downloadAvatarBytes(storagePath: String): Result<ByteArray> = withContext(Dispatchers.IO) {
        val sb = client ?: return@withContext Result.failure(IllegalStateException("Supabase not configured"))
        runCatching {
            sb.storage.from("avatars").downloadAuthenticated(storagePath)
        }
    }
}
