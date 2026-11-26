package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.crypto.KeystoreCryptoManager
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        LocalIdentityEntity::class,
        PeerContactEntity::class,
        ConversationEntity::class,
        GroupMemberEntity::class,
        MessageEntity::class,
        CallLogEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class RabitDatabase : RoomDatabase() {
    abstract fun identityDao(): IdentityDao
    abstract fun peerDao(): PeerDao
    abstract fun conversationDao(): ConversationDao
    abstract fun groupMemberDao(): GroupMemberDao
    abstract fun messageDao(): MessageDao
    abstract fun callLogDao(): CallLogDao

    companion object {
        const val DB_NAME = "rabit_encrypted_vault.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE local_identity ADD COLUMN supabaseUserId TEXT")
                db.execSQL("ALTER TABLE local_identity ADD COLUMN email TEXT")
                db.execSQL("ALTER TABLE local_identity ADD COLUMN username TEXT")
                db.execSQL("ALTER TABLE local_identity ADD COLUMN avatarLocalPath TEXT")
                db.execSQL("ALTER TABLE local_identity ADD COLUMN avatarRemotePath TEXT")

                db.execSQL("ALTER TABLE peer_contacts ADD COLUMN supabaseUserId TEXT")
                db.execSQL("ALTER TABLE peer_contacts ADD COLUMN username TEXT")
                db.execSQL("ALTER TABLE peer_contacts ADD COLUMN avatarRemotePath TEXT")
                db.execSQL("ALTER TABLE peer_contacts ADD COLUMN isOnline INTEGER NOT NULL DEFAULT 0")

                db.execSQL("ALTER TABLE conversations ADD COLUMN remoteConversationId TEXT")
                db.execSQL("ALTER TABLE conversations ADD COLUMN avatarRemotePath TEXT")

                db.execSQL("ALTER TABLE messages ADD COLUMN remoteMessageId TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN remoteStoragePath TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN syncedToServer INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE messages ADD COLUMN expiresAt INTEGER")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS call_logs (
                        callId TEXT NOT NULL PRIMARY KEY,
                        conversationId TEXT NOT NULL,
                        peerId TEXT NOT NULL,
                        peerName TEXT NOT NULL,
                        callType TEXT NOT NULL,
                        direction TEXT NOT NULL,
                        status TEXT NOT NULL,
                        startedAt INTEGER NOT NULL,
                        endedAt INTEGER,
                        durationSeconds INTEGER NOT NULL,
                        syncedToServer INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_call_logs_startedAt ON call_logs (startedAt)")
            }
        }

        @Volatile
        private var INSTANCE: RabitDatabase? = null

        @Volatile
        var isSqlCipherActive: Boolean = false
            private set

        fun getInstance(context: Context, cryptoManager: KeystoreCryptoManager): RabitDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context.applicationContext, cryptoManager).also {
                    INSTANCE = it
                }
            }
        }

        private fun buildDatabase(context: Context, cryptoManager: KeystoreCryptoManager): RabitDatabase {
            val builder = Room.databaseBuilder(
                context,
                RabitDatabase::class.java,
                DB_NAME
            )
            val cipherLoaded = runCatching {
                System.loadLibrary("sqlcipher")
                true
            }.getOrDefault(false)

            if (cipherLoaded) {
                val passphrase = cryptoManager.getOrCreateDatabasePassphrase()
                val factory = SupportOpenHelperFactory(passphrase)
                builder.openHelperFactory(factory)
                isSqlCipherActive = true
            } else {
                isSqlCipherActive = false
            }

            return builder
                .addMigrations(MIGRATION_1_2)
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
        }
    }
}
