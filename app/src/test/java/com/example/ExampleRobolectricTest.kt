package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.RabitDatabase
import com.example.data.remote.ConnectionErrorKind
import com.example.data.remote.SupabaseConfig
import com.example.data.remote.SupabaseConnectionStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = RabitApplication::class)
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("Rabit", appName)
  }

  @Test
  fun `application and main activity launch without throwing`() {
    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    shadowOf(Looper.getMainLooper()).idle()
    val activity = controller.get()
    assertNotNull(activity)
    controller.pause().stop().destroy()
  }

  @Test
  fun `build config supplies valid supabase configuration`() {
    assertTrue(SupabaseConfig.hasValidConfiguration())
    assertTrue(SupabaseConfig.currentUrl().startsWith("https://"))
    assertTrue(SupabaseConfig.currentPublishableKey().startsWith("sb_publishable_"))
  }

  @Test
  fun `supabase client initializes cleanly from build config`() {
    runBlocking {
      val direct = SupabaseConfig.createClient(
        url = SupabaseConfig.currentUrl(),
        publishableKey = SupabaseConfig.currentPublishableKey()
      )
      assertNotNull(direct)
      direct.close()

      val client = SupabaseConfig.getClientOrNull()
      assertNotNull(client)
    }
  }

  @Test
  fun `supabase diagnostics classifies unreachable host honestly`() {
    runBlocking {
      val status = SupabaseConfig.verifyServerConnection(
        url = "https://nonexistent.rabit.invalid",
        publishableKey = "sb_publishable_test_placeholder_0000000"
      )
      assertTrue(status is SupabaseConnectionStatus.Error)
      val err = status as SupabaseConnectionStatus.Error
      assertTrue(
        err.kind == ConnectionErrorKind.DNS_FAILURE ||
          err.kind == ConnectionErrorKind.NO_INTERNET ||
          err.kind == ConnectionErrorKind.TIMEOUT
      )
    }
  }

  @Test
  fun `supabase live server connection diagnostic runs and reports status`() {
    runBlocking {
      val status = SupabaseConfig.verifyServerConnection()
      println("SUPABASE_LIVE_DIAGNOSTIC=$status")
      assertTrue(
        status is SupabaseConnectionStatus.Connected || status is SupabaseConnectionStatus.Error
      )
    }
  }

  @Test
  fun `room opens migrated v1 to v2 database and passes schema validation`() {
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "test_room_full_migration_1_2.db"
      context.deleteDatabase(dbName)

      val helper = FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(context)
          .name(dbName)
          .callback(object : SupportSQLiteOpenHelper.Callback(1) {
            override fun onCreate(db: SupportSQLiteDatabase) {
              db.execSQL("CREATE TABLE local_identity (id INTEGER NOT NULL PRIMARY KEY, peerId TEXT NOT NULL, displayName TEXT NOT NULL, bio TEXT NOT NULL, publicKeyBase64 TEXT NOT NULL, fingerprint TEXT NOT NULL, createdAt INTEGER NOT NULL)")
              db.execSQL("CREATE TABLE peer_contacts (peerId TEXT NOT NULL PRIMARY KEY, displayName TEXT NOT NULL, bio TEXT NOT NULL, publicKeyBase64 TEXT NOT NULL, fingerprint TEXT NOT NULL, verified INTEGER NOT NULL, lastSeenAt INTEGER NOT NULL, addedAt INTEGER NOT NULL, lastLanHost TEXT, lastLanPort INTEGER)")
              db.execSQL("CREATE TABLE conversations (conversationId TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, isGroup INTEGER NOT NULL, peerId TEXT, groupKeyBase64 TEXT, lastMessagePreview TEXT NOT NULL, lastMessageTimestamp INTEGER NOT NULL, unreadCount INTEGER NOT NULL, pinned INTEGER NOT NULL, muted INTEGER NOT NULL)")
              db.execSQL("CREATE INDEX index_conversations_lastMessageTimestamp ON conversations (lastMessageTimestamp)")
              db.execSQL("CREATE TABLE group_members (conversationId TEXT NOT NULL, peerId TEXT NOT NULL, displayName TEXT NOT NULL, isAdmin INTEGER NOT NULL, joinedAt INTEGER NOT NULL, PRIMARY KEY(conversationId, peerId))")
              db.execSQL("CREATE TABLE messages (messageId TEXT NOT NULL PRIMARY KEY, conversationId TEXT NOT NULL, senderPeerId TEXT NOT NULL, senderName TEXT NOT NULL, isOutgoing INTEGER NOT NULL, type TEXT NOT NULL, textContent TEXT NOT NULL, localFilePath TEXT, fileName TEXT, fileMimeType TEXT, fileSizeBytes INTEGER NOT NULL, fileSha256 TEXT, mediaDurationMs INTEGER NOT NULL, replyToMessageId TEXT, replyToPreview TEXT, replyToSender TEXT, reactionsJson TEXT NOT NULL, status TEXT NOT NULL, isEdited INTEGER NOT NULL, isDeleted INTEGER NOT NULL, timestamp INTEGER NOT NULL)")
              db.execSQL("CREATE INDEX index_messages_conversationId ON messages (conversationId)")
              db.execSQL("CREATE INDEX index_messages_timestamp ON messages (timestamp)")
              db.execSQL("CREATE INDEX index_messages_status ON messages (status)")
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
          })
          .build()
      )
      helper.writableDatabase.close()

      val migratedRoom = Room.databaseBuilder(context, RabitDatabase::class.java, dbName)
        .addMigrations(RabitDatabase.MIGRATION_1_2)
        .allowMainThreadQueries()
        .build()
      try {
        migratedRoom.identityDao().getIdentity()
        migratedRoom.callLogDao().getCallLog("missing")
      } finally {
        migratedRoom.close()
        context.deleteDatabase(dbName)
      }
    }
  }
}
