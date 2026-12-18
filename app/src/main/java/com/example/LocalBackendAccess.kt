package com.example

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

internal fun canReachConfiguredBackend(context: Context): Boolean =
  !BuildConfig.USES_LOCAL_BACKEND || Build.VERSION.SDK_INT < 37 ||
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) ==
      PackageManager.PERMISSION_GRANTED

/** Let local debug builds request permission before signing in or restoring a session. */
@Composable
internal fun localBackendReady(): Boolean {
  if (!BuildConfig.USES_LOCAL_BACKEND || Build.VERSION.SDK_INT < 37) return true

  val context = LocalContext.current
  var allowed by remember { mutableStateOf(canReachConfiguredBackend(context)) }
  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    allowed = canReachConfiguredBackend(context)
  }
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
    allowed = canReachConfiguredBackend(context)
  }

  if (!allowed) {
    Column(
      modifier = Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
      horizontalAlignment = Alignment.CenterHorizontally
    ) {
      Text("Allow local network access to connect to your test server.", textAlign = TextAlign.Center)
      Button(onClick = { permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) }) {
        Text("Allow local network access")
      }
      TextButton(onClick = {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
      }) {
        Text("Open app settings")
      }
    }
  }
  return allowed
}
