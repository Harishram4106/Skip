package com.example

import android.security.NetworkSecurityPolicy
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DebugNetworkPolicyTest {
  @Test
  fun cleartextIsLimitedToTheConfiguredHttpBackend() {
    val endpoint = URI(BuildConfig.API_BASE_URL)
    val policy = NetworkSecurityPolicy.getInstance()
    val host = endpoint.host.removeSurrounding("[", "]")
    assertEquals(endpoint.scheme == "http", policy.isCleartextTrafficPermitted(host))
    val unrelatedHost = if (host == "unconfigured.invalid") "example.invalid" else "unconfigured.invalid"
    assertFalse(policy.isCleartextTrafficPermitted(unrelatedHost))
  }
}
