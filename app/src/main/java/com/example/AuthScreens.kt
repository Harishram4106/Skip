package com.example

import androidx.compose.animation.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import com.example.viewmodel.*
import com.example.network.*
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import com.example.ui.theme.*

// Sign-up, login, and password-reset UI.

@Composable
fun SkipLogoContent(modifier: Modifier = Modifier) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = modifier
  ) {
    Image(
      painter = painterResource(id = R.drawable.ic_skip_logo),
      contentDescription = "Skip Logo",
      modifier = Modifier
        .size(32.dp)
        .clip(RoundedCornerShape(8.dp))
    )
    Spacer(modifier = Modifier.width(8.dp))
    Text(
      text = "Skip",
      style = MaterialTheme.typography.headlineSmall,
      color = BrandBlue
    )
  }
}

@Composable
fun SkipHeaderLogo() {
  SkipLogoContent(modifier = Modifier.padding(top = 16.dp, bottom = 32.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignUpScreen(onNavigateLogin: () -> Unit, viewModel: AuthStateHolder) {
  val authState by viewModel.authState.collectAsState()
  val context = LocalContext.current

  val focus = LocalFocusManager.current
  LaunchedEffect(authState) {
      // Put the keyboard away, or it stays open over the Home screen.
      if (authState is AuthUiState.Loading) focus.clearFocus()
      if (authState is AuthUiState.Error) {
          Toast.makeText(context, (authState as AuthUiState.Error).message, Toast.LENGTH_LONG).show()
          viewModel.resetAuthState()
      }
  }
  var fullName by remember { mutableStateOf("") }
  var username by remember { mutableStateOf("") }
  var email by remember { mutableStateOf("") }
  val password = remember { TextFieldState() }

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .imePadding() // keep the form above the keyboard
      .padding(horizontal = 24.dp)
      .verticalScroll(rememberScrollState()),
    horizontalAlignment = Alignment.Start
  ) {
    SkipHeaderLogo()

    Column(
      modifier = Modifier.fillMaxWidth(),
      horizontalAlignment = Alignment.CenterHorizontally
    ) {
      Text(
        text = "Create account",
        style = MaterialTheme.typography.headlineLarge,
        color = TextPrimary,
        modifier = Modifier.padding(bottom = 8.dp)
      )
      Text(
        text = "Join Skip to start saving time.",
        style = MaterialTheme.typography.bodyLarge,
        color = TextSecondary,
        modifier = Modifier.padding(bottom = 32.dp)
      )
    }

    // Form
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
      AuthField("Full name", fullName, { fullName = it })
      Column {
        AuthField("Username", username, { username = it.take(20) }, KeyboardType.Ascii)
        Text(
          "Shown on your reviews and photos instead of your name.",
          style = MaterialTheme.typography.bodySmall, color = TextSecondary, modifier = Modifier.padding(start = 4.dp, top = 6.dp)
        )
      }
      AuthField("Email address", email, { email = it }, KeyboardType.Email)
      AuthPasswordField(password) {
        viewModel.signup(fullName, username, email, password.text.toString())
      }

      Button(
        onClick = { viewModel.signup(fullName, username, email, password.text.toString()) },
        modifier = Modifier
          .fillMaxWidth()
          .height(56.dp),
        colors = ButtonDefaults.buttonColors(containerColor = BrandBlueDark),
        shape = CircleShape,
        enabled = authState !is AuthUiState.Loading
      ) {
        if (authState is AuthUiState.Loading) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.size(24.dp))
        } else {
            Text(text = "Create account", style = MaterialTheme.typography.titleMedium)
        }
      }
      if (authState is AuthUiState.Loading) SlowServerHint(Modifier.align(Alignment.CenterHorizontally))
      AgreementText()
    }

    GoogleButton(viewModel)

    Spacer(modifier = Modifier.height(32.dp))

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(bottom = 32.dp),
      horizontalArrangement = Arrangement.Center,
      verticalAlignment = Alignment.CenterVertically
    ) {
      Text(text = "Already have an account? ", color = TextSecondary)
      Text(
        text = "Log in",
        style = MaterialTheme.typography.labelLarge,
        color = BrandBlueDark,
        modifier = Modifier.clickable { onNavigateLogin() }
      )
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginScreen(onNavigateSignUp: () -> Unit, viewModel: AuthStateHolder) {
  val authState by viewModel.authState.collectAsState()
  val context = LocalContext.current

  val focus = LocalFocusManager.current
  LaunchedEffect(authState) {
      // Put the keyboard away, or it stays open over the Home screen.
      if (authState is AuthUiState.Loading) focus.clearFocus()
      if (authState is AuthUiState.Error) {
          Toast.makeText(context, (authState as AuthUiState.Error).message, Toast.LENGTH_LONG).show()
          viewModel.resetAuthState()
      }
  }
  var login by remember { mutableStateOf("") }
  val password = remember { TextFieldState() }
  var forgot by remember { mutableStateOf<Forgot?>(null) }

  forgot?.let { ForgotDialog(viewModel, it) { forgot = null } }

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .imePadding() // keep the form above the keyboard
      .padding(horizontal = 24.dp)
      .verticalScroll(rememberScrollState()),
    horizontalAlignment = Alignment.Start
  ) {
    SkipHeaderLogo()

    Column(
      modifier = Modifier.fillMaxWidth(),
      horizontalAlignment = Alignment.CenterHorizontally
    ) {
      Text(
        text = "Welcome back",
        style = MaterialTheme.typography.headlineLarge,
        color = TextPrimary,
        modifier = Modifier.padding(bottom = 8.dp)
      )
      Text(
        text = "Log in to your Skip account",
        style = MaterialTheme.typography.bodyLarge,
        color = TextSecondary,
        modifier = Modifier.padding(bottom = 32.dp)
      )
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
      AuthField("Email or username", login, { login = it }, KeyboardType.Email)
      AuthPasswordField(password) {
        viewModel.login(login, password.text.toString())
      }
    }

    Spacer(modifier = Modifier.height(24.dp))

    Button(
      onClick = { viewModel.login(login, password.text.toString()) },
      modifier = Modifier
        .fillMaxWidth()
        .height(56.dp),
      colors = ButtonDefaults.buttonColors(containerColor = BrandBlueDark),
      shape = CircleShape,
      enabled = authState !is AuthUiState.Loading
    ) {
      if (authState is AuthUiState.Loading) {
          CircularProgressIndicator(color = Color.White, modifier = Modifier.size(24.dp))
      } else {
          Text(text = "Continue", style = MaterialTheme.typography.titleMedium)
      }
    }
    if (authState is AuthUiState.Loading) {
      SlowServerHint(Modifier.align(Alignment.CenterHorizontally).padding(top = 12.dp))
    }

    GoogleButton(viewModel)
    // Google can create an account from here too.
    if (isGoogleSignInAvailable) AgreementText(Modifier.padding(top = 12.dp))

    Spacer(modifier = Modifier.height(32.dp))

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(bottom = 12.dp),
      horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally)
    ) {
      Forgot.entries.forEach {
        Text(
          text = it.link,
          style = MaterialTheme.typography.labelLarge,
          color = BrandBlueDark,
          modifier = Modifier.clickable { forgot = it }
        )
      }
    }

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(bottom = 32.dp),
      horizontalArrangement = Arrangement.Center,
      verticalAlignment = Alignment.CenterVertically
    ) {
      Text(text = "Don't have an account? ", color = TextSecondary)
      Text(
        text = "Sign up",
        style = MaterialTheme.typography.labelLarge,
        color = BrandBlueDark,
        modifier = Modifier.clickable { onNavigateSignUp() }
      )
    }
  }
}

private enum class Forgot(
  val link: String, val title: String, val note: String, val field: String, val action: String
) {
  Username("Forgot username?", "Forgot your username?", "We'll email it to you. You can also log in with your email.", "Email address", "Send it"),
  Password("Forgot password?", "Reset password", "We'll email you a link to choose a new password.", "Email or username", "Send link")
}

@Composable
private fun ForgotDialog(viewModel: AuthStateHolder, what: Forgot, onDismiss: () -> Unit) {
  val state by viewModel.passwordResetState.collectAsState()
  var email by remember { mutableStateOf("") }
  val sent = state as? PasswordResetUiState.LinkSent

  DisposableEffect(Unit) { onDispose { viewModel.resetPasswordFlowState() } }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(if (sent != null) "Check your email" else what.title, color = TextPrimary) },
    text = {
      Column {
        if (sent != null) {
          Text(sent.message, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
        } else {
          Text(what.note, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
          Spacer(modifier = Modifier.height(12.dp))
          OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text(what.field) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth()
          )
        }
        (state as? PasswordResetUiState.Error)?.let {
          Spacer(modifier = Modifier.height(8.dp))
          Text(it.message, color = StatusRed, style = MaterialTheme.typography.bodySmall)
        }
      }
    },
    confirmButton = {
      when {
        sent != null -> TextButton(onClick = onDismiss) {
          Text("Done", color = BrandBlueDark)
        }
        state is PasswordResetUiState.Loading -> CircularProgressIndicator(
          color = BrandBlue, modifier = Modifier.size(24.dp)
        )
        else -> TextButton(
          onClick = {
            if (what == Forgot.Username) viewModel.requestUsername(email) else viewModel.requestPasswordReset(email)
          }
        ) {
          Text(what.action, color = BrandBlueDark)
        }
      }
    },
    dismissButton = {
      if (sent == null) TextButton(onClick = onDismiss) { Text("Cancel", color = TextSecondary) }
    }
  )
}

@Composable
private fun AuthField(
  label: String,
  value: String,
  onChange: (String) -> Unit,
  type: KeyboardType = KeyboardType.Text
) = TextField(
  value = value,
  onValueChange = onChange,
  label = { Text(label) },
  modifier = Modifier.fillMaxWidth(),
  shape = RoundedCornerShape(16.dp),
  colors = authFieldColors(),
  keyboardOptions = KeyboardOptions(
    keyboardType = type,
    capitalization = if (type == KeyboardType.Text) KeyboardCapitalization.Words else KeyboardCapitalization.None,
    imeAction = ImeAction.Next
  ),
  singleLine = true
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AuthPasswordField(password: TextFieldState, onSubmit: () -> Unit) = SecureTextField(
  state = password,
  label = { Text("Password") },
  modifier = Modifier.fillMaxWidth(),
  shape = RoundedCornerShape(16.dp),
  colors = authFieldColors(),
  textObfuscationMode = TextObfuscationMode.Hidden,
  keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Go),
  onKeyboardAction = { onSubmit() }
)

@Composable
private fun authFieldColors() = TextFieldDefaults.colors(
  focusedContainerColor = Color.White,
  unfocusedContainerColor = Color.White,
  focusedIndicatorColor = Color.Transparent,
  unfocusedIndicatorColor = Color.Transparent,
  cursorColor = BrandBlue
)

/** Signs in or signs up, whichever applies. Absent if the app was built without a client ID. */
@Composable
private fun GoogleButton(viewModel: AuthStateHolder) {
  if (!isGoogleSignInAvailable) return
  val context = LocalContext.current
  val authState by viewModel.authState.collectAsState()

  Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Text("or", color = TextSecondary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 16.dp))
    OutlinedButton(
      onClick = { viewModel.signInWithGoogle { requestGoogleToken(context) } },
      enabled = authState !is AuthUiState.Loading,
      modifier = Modifier.fillMaxWidth().height(56.dp),
      shape = CircleShape,
      border = androidx.compose.foundation.BorderStroke(1.dp, TextFieldBorder),
      colors = ButtonDefaults.outlinedButtonColors(containerColor = Color.White, contentColor = TextPrimary)
    ) {
      Icon(
        painterResource(R.drawable.ic_google),
        contentDescription = null,
        tint = Color.Unspecified,
        modifier = Modifier.size(24.dp)
      )
      Spacer(modifier = Modifier.width(12.dp))
      Text("Continue with Google", style = MaterialTheme.typography.titleMedium)
    }
  }
}

/** Shown where an account is created, since that is when people agree to these. */
@Composable
private fun AgreementText(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val link = TextLinkStyles(SpanStyle(color = BrandBlueDark, fontWeight = FontWeight.Medium))
  Text(
    buildAnnotatedString {
      append("By signing up you agree to our ")
      withLink(LinkAnnotation.Clickable("terms", link) { openPage(context, "terms") }) { append("Terms") }
      append(" and ")
      withLink(LinkAnnotation.Clickable("privacy", link) { openPage(context, "privacy") }) { append("Privacy Policy") }
      append(".")
    },
    style = MaterialTheme.typography.bodySmall,
    color = TextSecondary,
    modifier = modifier
  )
}

/** Distance in the user's locale-ish units. Null when location is unavailable. */
