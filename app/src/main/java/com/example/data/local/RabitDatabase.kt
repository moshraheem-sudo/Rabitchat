package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.crypto.KeystoreCryptoManager
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        LocalIdentityEntity::class,
        PeerContactEntity::class,
        ConversationEntity::class,
        GroupMemberEntity::class,
        MessageEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class RabitDatabase : RoomDatabase() {
    abstract fun identityDao(): IdentityDao
    abstract fun peerDao(): PeerDao
    abstract fun conversationDao(): ConversationDao
    abstract fun groupMemberDao(): GroupMemberDao
    abstract fun messageDao(): MessageDao

    companion object {
        const val DB_NAME = "rabit_encrypted_vault.db"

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
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
        }
    }
}
