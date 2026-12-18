package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.SessionStore
import com.example.data.StoredSession
import com.example.network.UserResponse
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Needs a device: the Android Keystore doesn't exist on the JVM. */
@RunWith(AndroidJUnit4::class)
class SessionStoreTest {

  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val user = UserResponse("u1", "Name", "a@example.com", "now", "dana")

  @After
  fun tearDown() = runBlocking { SessionStore.clear(context) }

  @Test
  fun savedSessionLoadsBackAndIsNotPlaintextOnDisk() = runBlocking {
    SessionStore.save(context, "ACCESS-SECRET", "REFRESH-SECRET", user)
    assertEquals(StoredSession("ACCESS-SECRET", "REFRESH-SECRET", user), SessionStore.load(context))

    val onDisk = File(context.filesDir, "datastore/skip_session.preferences_pb").readText(Charsets.ISO_8859_1)
    assertTrue("wrong file?", onDisk.contains("a@example.com"))
    assertFalse(onDisk.contains("SECRET"))
  }

  @Test
  fun refreshedTokensReplaceTheOldOnes() = runBlocking {
    SessionStore.save(context, "old", "old", user)
    SessionStore.saveTokens(context, "new-access", "new-refresh")
    assertEquals(StoredSession("new-access", "new-refresh", user), SessionStore.load(context))
  }

  @Test
  fun clearedSessionIsGone() = runBlocking {
    SessionStore.save(context, "a", "r", user)
    SessionStore.clear(context)
    assertNull(SessionStore.load(context))
  }
}
