package com.example

import android.content.Context
import android.util.Base64
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.crypto.KeystoreCryptoManager
import com.example.data.local.CallLogEntity
import com.example.data.local.ConversationEntity
import com.example.data.local.LocalIdentityEntity
import com.example.data.local.MessageEntity
import com.example.data.local.MessageStatus
import com.example.data.local.MessageType
import com.example.data.local.RabitDatabase
import com.example.data.remote.MessageDto
import com.example.data.remote.SupabaseConfig
import com.example.data.remote.SupabaseE2eeCodec
import com.example.data.remote.SupabaseSyncManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SupabaseBackendIntegrationTest {

    @Test
    fun `supabase config rejects placeholders, service_role, sb_secret, and http remote urls`() {
        assertFalse(SupabaseConfig.hasValidConfiguration("", ""))
        assertFalse(
            SupabaseConfig.hasValidConfiguration(
                "https://YOUR_PROJECT_ID.supabase.co",
                "sb_publishable_abcdefghijklmnopqrstuvwxyz123"
            )
        )
        assertFalse(
            SupabaseConfig.hasValidConfiguration(
                "https://demoapp.supabase.co",
                "YOUR_SUPABASE_PUBLISHABLE_KEY"
            )
        )
        assertFalse(
            SupabaseConfig.hasValidConfiguration(
                "https://demoapp.supabase.co",
                "sb_secret_1234567890abcdefghijklmnop"
            )
        )
        assertFalse(
            SupabaseConfig.hasValidConfiguration(
                "https://demoapp.supabase.co",
                "eyJrole_service_role_token_1234567890"
            )
        )
        assertFalse(
            SupabaseConfig.hasValidConfiguration(
                "http://demoapp.supabase.co",
                "sb_publishable_1234567890abcdefghijklmnop"
            )
        )

        assertTrue(
            SupabaseConfig.hasValidConfiguration(
                "https://demoapp.supabase.co",
                "sb_publishable_1234567890abcdefghijklmnop"
            )
        )
        assertTrue(
            SupabaseConfig.hasValidConfiguration(
                "http://10.0.2.2:54321",
                "sb_publishable_local_emulator_key_123456"
            )
        )
    }

    @Test
    fun `e2ee cloud codec encrypts 1-on-1 message opaquely and rejects tampered ciphertext`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val crypto = KeystoreCryptoManager(context)
        val myKeys = crypto.createOrLoadIdentityKeys()

        // Generate an independent second peer EC P-256 public key for real ECDH
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val remotePair = kpg.generateKeyPair()
        val remotePubB64 = Base64.encodeToString(remotePair.public.encoded, Base64.NO_WRAP)

        val myId = LocalIdentityEntity(
            id = 1,
            peerId = myKeys.peerId,
            displayName = "علي",
            bio = "",
            publicKeyBase64 = myKeys.publicKeyBase64,
            fingerprint = myKeys.fingerprint
        )
        val conv = ConversationEntity(
            conversationId = "RBT-PEER2",
            title = "سارة",
            isGroup = false,
            peerId = "RBT-PEER2"
        )
        val secretText = "سر للغاية: رمز التحقق 994411"
        val secretFileName = "top_secret_contract.pdf"
        val secretMediaKey = "bWVkaWFLZXkxMjM0NTY3ODkwMTIzNDU2Nzg5MDEyMzQ="

        val msg = MessageEntity(
            messageId = "msg-uuid-101",
            conversationId = conv.conversationId,
            senderPeerId = myId.peerId,
            senderName = myId.displayName,
            isOutgoing = true,
            type = MessageType.FILE,
            textContent = secretText,
            fileName = secretFileName,
            fileMimeType = "application/pdf",
            fileSizeBytes = 2048L,
            timestamp = 1_760_000_000_000L
        )

        val pair = SupabaseE2eeCodec.encryptMessageForCloud(
            cryptoManager = crypto,
            myId = myId,
            conv = conv,
            remotePeerPublicKeyBase64 = remotePubB64,
            msg = msg,
            mediaKeyBase64 = secretMediaKey
        )
        assertNotNull(pair)
        val (cipherEnvelope, cipherMeta) = pair!!
        assertNotNull(cipherMeta)

        // Verify server never receives plaintext text, filename, or media key
        assertFalse(cipherEnvelope.contains(secretText))
        assertFalse(cipherEnvelope.contains(secretMediaKey))
        assertFalse(cipherMeta!!.contains(secretFileName))
        assertFalse(cipherMeta.contains(secretMediaKey))

        val dto = MessageDto(
            id = "srv-1",
            conversationId = "00000000-0000-0000-0000-000000000001",
            clientMsgId = msg.messageId,
            senderId = "00000000-0000-0000-0000-000000000002",
            senderPeerId = myId.peerId,
            senderName = myId.displayName,
            msgType = msg.type,
            encryptedContent = cipherEnvelope,
            encryptedFileMeta = cipherMeta,
            clientTimestampMs = msg.timestamp
        )

        // Sender device decrypts its own outgoing cloud record using fallbackPeerPublicKeyBase64
        val decrypted = SupabaseE2eeCodec.decryptMessageFromCloud(
            cryptoManager = crypto,
            dto = dto,
            conv = conv,
            fallbackPeerPublicKeyBase64 = remotePubB64,
            myPeerId = myId.peerId
        )
        assertNotNull(decrypted)
        assertEquals(secretText, decrypted!!.text)
        assertEquals(secretFileName, decrypted.fileName)
        assertEquals(secretMediaKey, decrypted.mediaKeyBase64)

        // Tamper ciphertext inside envelope -> signature verification MUST reject it
        val tamperedEnvelope = cipherEnvelope.replaceFirst("\"ct\":\"", "\"ct\":\"AA")
        val tamperedDto = dto.copy(encryptedContent = tamperedEnvelope)
        val rejected = SupabaseE2eeCodec.decryptMessageFromCloud(
            cryptoManager = crypto,
            dto = tamperedDto,
            conv = conv,
            fallbackPeerPublicKeyBase64 = remotePubB64,
            myPeerId = myId.peerId
        )
        assertNull(rejected)
    }

    @Test
    fun `e2ee cloud codec handles group symmetric encryption, edits, and key wrapping`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val crypto = KeystoreCryptoManager(context)
        val myKeys = crypto.createOrLoadIdentityKeys()
        val groupKey = crypto.generateRandomSymmetricKeyBase64()

        val wrapped = SupabaseE2eeCodec.wrapGroupKeyForMember(crypto, groupKey, myKeys.publicKeyBase64)
        assertNotNull(wrapped)
        val unwrapped = SupabaseE2eeCodec.unwrapGroupKeyFromMember(crypto, wrapped!!, myKeys.publicKeyBase64)
        assertEquals(groupKey, unwrapped)

        val myId = LocalIdentityEntity(
            id = 1,
            peerId = myKeys.peerId,
            displayName = "ليلى",
            bio = "",
            publicKeyBase64 = myKeys.publicKeyBase64,
            fingerprint = myKeys.fingerprint
        )
        val groupConv = ConversationEntity(
            conversationId = "grp_123",
            title = "فريق التطوير",
            isGroup = true,
            groupKeyBase64 = groupKey
        )
        val msg = MessageEntity(
            messageId = "grp-msg-1",
            conversationId = groupConv.conversationId,
            senderPeerId = myId.peerId,
            senderName = myId.displayName,
            isOutgoing = true,
            type = MessageType.TEXT,
            textContent = "اجتماع الساعة 5",
            timestamp = 1_760_000_111_000L
        )

        val (enc, _) = SupabaseE2eeCodec.encryptMessageForCloud(
            cryptoManager = crypto,
            myId = myId,
            conv = groupConv,
            remotePeerPublicKeyBase64 = null,
            msg = msg,
            mediaKeyBase64 = null
        )!!
        assertFalse(enc.contains("اجتماع الساعة 5"))

        val editedEnc = SupabaseE2eeCodec.encryptEditedTextForCloud(
            cryptoManager = crypto,
            myId = myId,
            conv = groupConv,
            remotePeerPublicKeyBase64 = null,
            newText = "اجتماع الساعة 6 مساءً",
            existingMsg = msg
        )!!

        val decrypted = SupabaseE2eeCodec.decryptMessageFromCloud(
            cryptoManager = crypto,
            dto = MessageDto(
                conversationId = "00000000-0000-0000-0000-000000000010",
                clientMsgId = msg.messageId,
                senderId = "00000000-0000-0000-0000-000000000011",
                senderPeerId = myId.peerId,
                senderName = myId.displayName,
                msgType = MessageType.TEXT,
                encryptedContent = editedEnc,
                isEdited = true,
                clientTimestampMs = msg.timestamp
            ),
            conv = groupConv,
            fallbackPeerPublicKeyBase64 = null,
            myPeerId = myId.peerId
        )
        assertEquals("اجتماع الساعة 6 مساءً", decrypted?.text)
    }

    @Test
    fun `status reconciliation upgrades monotonically and never downgrades`() {
        assertEquals(MessageStatus.SENT, SupabaseSyncManager.reconcileStatus(MessageStatus.PENDING, MessageStatus.SENT))
        assertEquals(MessageStatus.DELIVERED, SupabaseSyncManager.reconcileStatus(MessageStatus.SENT, MessageStatus.DELIVERED))
        assertEquals(MessageStatus.READ, SupabaseSyncManager.reconcileStatus(MessageStatus.DELIVERED, MessageStatus.READ))
        assertEquals(MessageStatus.READ, SupabaseSyncManager.reconcileStatus(MessageStatus.READ, MessageStatus.SENT))
        assertEquals(MessageStatus.DELIVERED, SupabaseSyncManager.reconcileStatus(MessageStatus.DELIVERED, MessageStatus.PENDING))
    }

    @Test
    fun `room v2 deduplicates message upsert by client messageId and stores call logs`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, RabitDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val msg = MessageEntity(
                messageId = "dedup-msg-1",
                conversationId = "peer-1",
                senderPeerId = "peer-1",
                senderName = "Nadia",
                isOutgoing = false,
                textContent = "Hello from P2P and Realtime",
                status = MessageStatus.DELIVERED,
                timestamp = 1_760_000_200_000L
            )
            db.messageDao().upsertMessage(msg)
            db.messageDao().upsertMessage(msg.copy(syncedToServer = true, remoteMessageId = "uuid-srv-1"))

            val stored = db.messageDao().observeMessages("peer-1").first()
            assertEquals(1, stored.size)
            assertEquals(true, stored.first().syncedToServer)
            assertEquals("uuid-srv-1", stored.first().remoteMessageId)

            db.callLogDao().upsertCallLog(
                CallLogEntity(
                    callId = "call-1",
                    conversationId = "peer-1",
                    peerId = "peer-1",
                    peerName = "Nadia",
                    callType = "video",
                    direction = "outgoing",
                    status = "ended",
                    durationSeconds = 42
                )
            )
            val logs = db.callLogDao().observeCallLogs().first()
            assertEquals(1, logs.size)
            assertEquals(42, logs.first().durationSeconds)
        } finally {
            db.close()
        }
    }

    @Test
    fun `room migration 1 to 2 upgrades v1 tables cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_migration_1_2.db"
        context.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE local_identity (id INTEGER NOT NULL PRIMARY KEY, peerId TEXT NOT NULL, displayName TEXT NOT NULL, bio TEXT NOT NULL, publicKeyBase64 TEXT NOT NULL, fingerprint TEXT NOT NULL, createdAt INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE peer_contacts (peerId TEXT NOT NULL PRIMARY KEY, displayName TEXT NOT NULL, bio TEXT NOT NULL, publicKeyBase64 TEXT NOT NULL, fingerprint TEXT NOT NULL, verified INTEGER NOT NULL, lastSeenAt INTEGER NOT NULL, addedAt INTEGER NOT NULL, lastLanHost TEXT, lastLanPort INTEGER)")
                        db.execSQL("CREATE TABLE conversations (conversationId TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, isGroup INTEGER NOT NULL, peerId TEXT, groupKeyBase64 TEXT, lastMessagePreview TEXT NOT NULL, lastMessageTimestamp INTEGER NOT NULL, unreadCount INTEGER NOT NULL, pinned INTEGER NOT NULL, muted INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE messages (messageId TEXT NOT NULL PRIMARY KEY, conversationId TEXT NOT NULL, senderPeerId TEXT NOT NULL, senderName TEXT NOT NULL, isOutgoing INTEGER NOT NULL, type TEXT NOT NULL, textContent TEXT NOT NULL, localFilePath TEXT, fileName TEXT, fileMimeType TEXT, fileSizeBytes INTEGER NOT NULL, fileSha256 TEXT, mediaDurationMs INTEGER NOT NULL, replyToMessageId TEXT, replyToPreview TEXT, replyToSender TEXT, reactionsJson TEXT NOT NULL, status TEXT NOT NULL, isEdited INTEGER NOT NULL, isDeleted INTEGER NOT NULL, timestamp INTEGER NOT NULL)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        val sqlite = helper.writableDatabase
        RabitDatabase.MIGRATION_1_2.migrate(sqlite)

        val cursor = sqlite.query("SELECT name FROM sqlite_master WHERE type='table' AND name='call_logs'")
        assertTrue(cursor.moveToFirst())
        cursor.close()
        sqlite.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `supabase sql migrations enable RLS on all public tables and contain no hardcoded secrets`() {
        val candidates = listOf(
            File("supabase"),
            File("../supabase")
        )
        val supabaseDir = candidates.firstOrNull { it.exists() && it.isDirectory }
            ?: error("supabase/ directory not found from working directory ${File(".").absolutePath}")

        val schemaSql = File(supabaseDir, "migrations/0001_initial_schema.sql").readText()
        val rlsSql = File(supabaseDir, "migrations/0002_rls_and_realtime_auth.sql").readText()
        val storageSql = File(supabaseDir, "migrations/0003_storage_buckets_and_policies.sql").readText()
        val rpcsSql = File(supabaseDir, "migrations/0004_rpcs_and_triggers.sql").readText()

        val expectedTables = listOf(
            "profiles",
            "user_contacts",
            "conversations",
            "conversation_members",
            "messages",
            "message_receipts",
            "call_logs"
        )
        expectedTables.forEach { table ->
            assertTrue("Missing table $table in 0001", schemaSql.contains("public.$table"))
            assertTrue(
                "Missing RLS enable for $table in 0002",
                rlsSql.contains("alter table public.$table enable row level security", ignoreCase = true)
            )
            assertTrue(
                "Missing policy for $table in 0002",
                rlsSql.contains("on public.$table", ignoreCase = true)
            )
        }
        assertTrue(schemaSql.contains("idx_messages_conv_client_ts"))
        assertTrue(schemaSql.contains("REPLICA IDENTITY FULL"))
        assertTrue(rlsSql.contains("realtime.messages"))
        assertTrue(rlsSql.contains("conversation_members_insert_admin_or_creator"))
        assertTrue(storageSql.contains("storage.objects"))
        assertTrue(rpcsSql.contains("create_or_get_direct_conversation"))
        assertTrue(rpcsSql.contains("enforce_message_update_permissions"))
        assertTrue(rpcsSql.contains("enforce_conversation_member_update_permissions"))
        assertTrue(rpcsSql.contains("sync_message_receipt_status"))

        val verifySqlFile = File(supabaseDir, "tests/01_verify_schema_rls_realtime.sql")
        assertTrue("Missing SQL verification test script", verifySqlFile.exists())

        val allBackendFiles = supabaseDir.walkTopDown().filter { it.isFile }.toList()
        allBackendFiles.forEach { file ->
            val content = file.readText()
            assertFalse(
                "Secret token sb_secret_... found in ${file.name}",
                Regex("sb_secret_[A-Za-z0-9_-]{10,}").containsMatchIn(content)
            )
            assertFalse(
                "JWT token pattern found in ${file.name}",
                Regex("eyJ[A-Za-z0-9_-]{20,}\\.").containsMatchIn(content)
            )
        }
    }
}
