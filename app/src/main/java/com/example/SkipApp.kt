package com.example

import android.app.Application
import com.example.data.SessionStore
import com.example.network.SkipApiClient
import kotlinx.coroutines.runBlocking
import timber.log.Timber

class SkipApp : Application() {
  override fun onCreate() {
    super.onCreate()
    Timber.plant(Timber.DebugTree())
    // Here rather than in the activity: background checks renew the session too, and a
    // pair that isn't saved would sign the person out on the next start. Blocks so that
    // the old pair can't outlive the process.
    SkipApiClient.onTokensRefreshed = { access, refresh ->
      runBlocking { SessionStore.saveTokens(this@SkipApp, access, refresh) }
    }
  }
}
