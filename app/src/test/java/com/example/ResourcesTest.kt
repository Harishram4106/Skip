package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Smoke test that resources resolve under Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ResourcesTest {

  @Test
  fun `app name resolves`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals("Skip", context.getString(R.string.app_name))
  }
}
