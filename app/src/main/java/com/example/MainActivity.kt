package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import com.example.viewmodel.*
import com.example.network.*
import com.example.data.SessionStore
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import com.example.ui.theme.*
import kotlinx.coroutines.launch

// Activity entry point and top-level screen switching.

enum class Screen {
  SignUp, Login, Home
}

class MainActivity : ComponentActivity() {
  private val viewModel: MainViewModel by viewModels()

  /** A link that arrives while the app is open, or wakes one Android had closed. */
  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    follow(intent)
  }

  private fun follow(intent: Intent) {
    LinkTarget.from(intent.data)?.let(viewModel::openLink)
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // Not when being recreated, or a rotation would reopen the link that started the app.
    if (savedInstanceState == null) follow(intent)
    // Skip is always light, so the clock and icons must be dark even when the phone is in dark mode.
    val bars = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
    enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
    setContent {
      MyApplicationTheme {
        if (!localBackendReady()) return@MyApplicationTheme
        val currentUser by viewModel.auth.currentUser.collectAsState()
        val sessionExpired by viewModel.auth.sessionExpired.collectAsState()
        val context = LocalContext.current
        val scope = rememberCoroutineScope()

        // Null until we know whether someone is signed in, so sign-up doesn't flash past.
        var currentScreen by remember { mutableStateOf<Screen?>(null) }

        // Lets the network layer report a dead session.
        DisposableEffect(Unit) {
            SkipApiClient.onAuthFailure = {
                scope.launch { viewModel.auth.onSessionExpired() }
            }
            onDispose {
                SkipApiClient.onAuthFailure = null
            }
        }

        LaunchedEffect(Unit) {
            if (viewModel.auth.currentUser.value != null) return@LaunchedEffect // e.g. after a rotation
            val session = SessionStore.load(context)
            if (session != null) viewModel.auth.restoreSession(session.token, session.refreshToken, session.user)
            else currentScreen = Screen.SignUp
        }

        LaunchedEffect(sessionExpired) {
            if (sessionExpired) {
                Toast.makeText(context, "Session expired - please sign in again", Toast.LENGTH_LONG).show()
                viewModel.auth.acknowledgeSessionExpired()
            }
        }

        LaunchedEffect(currentUser) {
            val user = currentUser
            val token = SkipApiClient.authToken
            val refresh = SkipApiClient.refreshToken
            if (user != null && token != null && refresh != null) {
                SessionStore.save(context, token, refresh, user)
                if (currentScreen != Screen.Home) {
                    currentScreen = Screen.Home
                }
            } else if (user == null) {
                // Only on an actual sign-out: at launch the user is also null, and
                // clearing then would race with loading the saved session above.
                if (currentScreen == Screen.Home) {
                    SessionStore.clear(context)
                    currentScreen = Screen.Login
                }
            }
        }

        BackHandler(enabled = currentScreen == Screen.Login) {
            currentScreen = Screen.SignUp
        }

        Surface(
          modifier = Modifier.fillMaxSize(),
          color = WashBase
        ) {
          Box(
            modifier = Modifier.fillMaxSize().wash(),
            contentAlignment = Alignment.TopCenter
          ) {
            AnimatedContent(
              targetState = currentScreen,
              transitionSpec = {
                (slideInHorizontally(animationSpec = tween(300)) { width -> width } + fadeIn(animationSpec = tween(300))) togetherWith
                  slideOutHorizontally(animationSpec = tween(300)) { width -> -width } + fadeOut(animationSpec = tween(300))
              },
              label = "screen_transition"
            ) { targetScreen ->
              when (targetScreen) {
                null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { SkipLogoContent() }
                Screen.SignUp -> Box(modifier = Modifier.systemBarsPadding()) {
                  SignUpScreen(
                    onNavigateLogin = { currentScreen = Screen.Login },
                    viewModel = viewModel.auth
                  )
                }
                Screen.Login -> Box(modifier = Modifier.systemBarsPadding()) {
                  LoginScreen(
                    onNavigateSignUp = { currentScreen = Screen.SignUp },
                    viewModel = viewModel.auth
                  )
                }
                Screen.Home -> HomeScreen(
                  viewModel = viewModel
                )
              }
            }
          }
        }
      }
    }
  }
}
