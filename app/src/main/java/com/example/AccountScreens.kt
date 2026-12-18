package com.example

import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.launch
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.RateReview
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.network.ReviewResponse
import com.example.ui.theme.*
import com.example.viewmodel.AccountUiState
import com.example.viewmodel.ContributionsUiState
import com.example.viewmodel.ProfileStateHolder
import com.example.viewmodel.ContributionsStateHolder

// Pages opened from the Profile tab: Personal info and My contributions.

@Composable
internal fun AccountPage(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
  BackHandler(onBack = onBack)
  Page {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)) {
      IconButton(onClick = onBack, modifier = Modifier.offset(x = (-12).dp)) {
        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = TextPrimary)
      }
      Text(title, style = MaterialTheme.typography.titleLarge, color = TextPrimary, modifier = Modifier.offset(x = (-8).dp))
    }
    content()
  }
}

// ─── Personal info ────────────────────────────────────────────────────────────

private enum class Editing { Name, Username, Email, Password }

@Composable
fun PersonalInfoPage(viewModel: ProfileStateHolder, onBack: () -> Unit) {
  val user = viewModel.currentUser.collectAsState().value ?: return
  var editing by remember { mutableStateOf<Editing?>(null) }

  when (editing) {
    Editing.Name -> NameDialog(viewModel, user.name) { editing = null }
    Editing.Username -> UsernameDialog(viewModel, user.username) { editing = null }
    Editing.Email -> EmailDialog(viewModel, user.hasPassword) { editing = null }
    Editing.Password -> PasswordDialog(viewModel) { editing = null }
    null -> {}
  }

  AccountPage("Personal info", onBack) {
    Card(padding = PaddingValues(0.dp)) {
      InfoRow("Name", user.name, "Change") { editing = Editing.Name }
      InfoRow("Username", user.username, "Change") { editing = Editing.Username }
      InfoRow("Email", user.email, "Change") { editing = Editing.Email }
      if (user.hasPassword) InfoRow("Password", "••••••••", "Change", last = true) { editing = Editing.Password }
      // There is no current password to ask for, so it goes through their inbox.
      else InfoRow("Password", "You sign in with Google", "Set one", last = true) { viewModel.emailPasswordLink() }
    }
    Text("Your username appears on your reviews and photos. Nobody else sees your name.", style = MaterialTheme.typography.bodySmall, color = TextSecondary, modifier = Modifier.padding(start = 4.dp, top = 12.dp))
  }
}

@Composable
private fun InfoRow(label: String, value: String, action: String, last: Boolean = false, onClick: () -> Unit) {
  Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp)) {
    Column(modifier = Modifier.weight(1f)) {
      Text(label, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
      Text(value, style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
    }
    TextButton(onClick = onClick) { Text(action) }
  }
  if (!last) HorizontalDivider(color = Hairline, modifier = Modifier.padding(start = 16.dp))
}

@Composable
private fun NameDialog(viewModel: ProfileStateHolder, current: String, onClose: () -> Unit) {
  var name by remember { mutableStateOf(current) }
  AccountDialog(viewModel, "Change your name", "Save", onClose, { viewModel.changeName(name) }) {
    AccountField("Name", name, { name = it.take(100) })
  }
}

@Composable
private fun UsernameDialog(viewModel: ProfileStateHolder, current: String, onClose: () -> Unit) {
  var username by remember { mutableStateOf(current) }
  AccountDialog(viewModel, "Change your username", "Save", onClose, { viewModel.changeUsername(username) }) {
    Text("Use 3 to 20 letters, numbers or underscores.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
    AccountField("Username", username, { username = it.take(20) }, KeyboardType.Ascii)
  }
}

@Composable
private fun EmailDialog(viewModel: ProfileStateHolder, hasPassword: Boolean, onClose: () -> Unit) {
  val context = LocalContext.current
  var email by remember { mutableStateOf("") }
  val password = remember { TextFieldState() }
  AccountDialog(viewModel, "Change your email", "Send link", onClose, {
    if (hasPassword) viewModel.changeEmail(email, password.text.toString())
    else viewModel.changeEmailWithGoogle(email) { requestGoogleToken(context) }
  }) {
    Text(
      "We'll send a link to the new address. Nothing changes until you open it.",
      style = MaterialTheme.typography.bodyMedium, color = TextSecondary
    )
    AccountField("New email", email, { email = it }, KeyboardType.Email)
    if (hasPassword) AccountPasswordField("Your password", password)
    else Text("Google will ask you to confirm it's you.", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
  }
}

@Composable
private fun PasswordDialog(viewModel: ProfileStateHolder, onClose: () -> Unit) {
  val current = remember { TextFieldState() }
  val new = remember { TextFieldState() }
  AccountDialog(viewModel, "Change your password", "Save", onClose, { viewModel.changePassword(current.text.toString(), new.text.toString()) }) {
    Text("This signs you out on your other devices.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
    AccountPasswordField("Current password", current)
    AccountPasswordField("New password", new)
  }
}

/** A form that stays open on an error and becomes a message once it has worked. */
@Composable
private fun AccountDialog(
  viewModel: ProfileStateHolder,
  title: String,
  action: String,
  onClose: () -> Unit,
  onSubmit: () -> Unit,
  fields: @Composable ColumnScope.() -> Unit
) {
  val state by viewModel.accountState.collectAsState()
  val working = state is AccountUiState.Loading
  val done = state as? AccountUiState.Done

  DisposableEffect(Unit) { onDispose { viewModel.resetAccountState() } }

  AlertDialog(
    onDismissRequest = { if (!working) onClose() },
    title = { Text(title, color = TextPrimary) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (done != null) {
          Text(done.message, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
        } else {
          fields()
          (state as? AccountUiState.Error)?.let { Text(it.message, color = StatusRed, style = MaterialTheme.typography.bodySmall) }
        }
      }
    },
    confirmButton = {
      when {
        working -> CircularProgressIndicator(color = BrandBlue, modifier = Modifier.size(24.dp))
        done != null -> TextButton(onClick = onClose) { Text("Done", color = BrandBlueDark) }
        else -> TextButton(onClick = onSubmit) { Text(action, color = BrandBlueDark) }
      }
    },
    dismissButton = {
      if (done == null) TextButton(onClick = onClose, enabled = !working) { Text("Cancel", color = TextSecondary) }
    }
  )
}

@Composable
private fun AccountField(
  label: String, value: String, onChange: (String) -> Unit, type: KeyboardType = KeyboardType.Text
) = OutlinedTextField(
  value = value,
  onValueChange = onChange,
  label = { Text(label) },
  singleLine = true,
  keyboardOptions = KeyboardOptions(keyboardType = type),
  modifier = Modifier.fillMaxWidth()
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountPasswordField(label: String, password: TextFieldState, enabled: Boolean = true) =
  OutlinedSecureTextField(
    state = password,
    label = { Text(label) },
    modifier = Modifier.fillMaxWidth(),
    enabled = enabled,
    textObfuscationMode = TextObfuscationMode.Hidden
  )

// ─── My contributions ─────────────────────────────────────────────────────────

@Composable
fun ContributionsPage(viewModel: ContributionsStateHolder, onBack: () -> Unit) {
  val state by viewModel.contributionsState.collectAsState()
  var editing by remember { mutableStateOf<ReviewResponse?>(null) }
  var deleting by remember { mutableStateOf<Deletion?>(null) }

  LaunchedEffect(Unit) { viewModel.loadContributions() }

  editing?.let { review ->
    WriteReviewDialog(
      placeName = review.placeName,
      rating = review.rating,
      comment = review.comment,
      onDismiss = { editing = null },
      onSubmit = { rating, comment ->
        viewModel.submitReview(review.placeId, rating, comment)
        editing = null
      }
    )
  }
  deleting?.let { deletion ->
    AlertDialog(
      onDismissRequest = { deleting = null },
      title = { Text(deletion.question, color = TextPrimary) },
      text = { Text("This can't be undone.", color = TextSecondary) },
      confirmButton = {
        TextButton(onClick = { deletion.confirm(); deleting = null }) {
          Text("Delete", color = StatusRed)
        }
      },
      dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep", color = TextSecondary) } }
    )
  }

  AccountPage("My contributions", onBack) {
    when (val current = state) {
      is ContributionsUiState.Error -> {
        Text(current.message, color = StatusRed, style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { viewModel.loadContributions() }) { Text("Retry", color = BrandBlueDark) }
      }
      is ContributionsUiState.Success -> {
        val (reviews, reports, photos) = current.data
        if (reviews.isEmpty() && reports.isEmpty() && photos.isEmpty()) {
          EmptyState(Icons.Outlined.RateReview, "Nothing yet", "Open a place to review it, add a photo or report how long the wait is.")
        }
        if (reviews.isNotEmpty()) GroupTitle("Reviews")
        reviews.forEach { review ->
          Contribution(
            title = review.placeName,
            time = review.timestamp,
            onEdit = { editing = review },
            onDelete = {
              deleting = Deletion("Delete your review of ${review.placeName}?") { viewModel.deleteReview(review.placeId) }
            }
          ) {
            StarRow(review.rating.toDouble(), size = 14)
            if (review.comment.isNotBlank()) Text(review.comment, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
            if (review.hidden) HiddenNote()
          }
        }
        if (photos.isNotEmpty()) GroupTitle("Photos")
        photos.forEach { photo ->
          Contribution(
            title = photo.placeName,
            time = photo.timestamp,
            onDelete = {
              deleting = Deletion("Delete your photo of ${photo.placeName}?") { viewModel.deletePhoto(photo) }
            }
          ) {
            AsyncImage(
              model = photoAddress(photo.thumbUrl),
              contentDescription = "Your photo of ${photo.placeName}",
              contentScale = ContentScale.Crop,
              modifier = Modifier.size(120.dp).clip(RoundedCornerShape(14.dp)).background(ChipBackground)
            )
            if (photo.hidden) HiddenNote()
          }
        }
        if (reports.isNotEmpty()) GroupTitle("Reported waits")
        reports.forEach { report ->
          Contribution(
            title = report.placeName,
            time = report.timestamp,
            onDelete = {
              deleting = Deletion("Delete your report for ${report.placeName}?") { viewModel.deleteReport(report) }
            }
          ) {
            val people = report.peopleInLine?.let { " · $it in line" }.orEmpty()
            Text("${report.waitMinutes} min wait$people", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
          }
        }
      }
      else -> CircularProgressIndicator(color = BrandBlue, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
  }
}

@Composable
private fun HiddenNote() =
  Text("Hidden because people reported it. We'll take a look.", style = MaterialTheme.typography.bodySmall, color = StatusRed)

private class Deletion(val question: String, val confirm: () -> Unit)

@Composable
private fun Contribution(
  title: String,
  time: String,
  onDelete: () -> Unit,
  onEdit: (() -> Unit)? = null,
  details: @Composable ColumnScope.() -> Unit
) = Card(modifier = Modifier.padding(bottom = 10.dp)) {
  Row {
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(title, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
      details()
      Text(formatTimestamp(time), style = MaterialTheme.typography.bodySmall, color = TextSecondary)
    }
    onEdit?.let {
      IconButton(onClick = it) { Icon(Icons.Outlined.Edit, contentDescription = "Edit $title", tint = TextSecondary) }
    }
    IconButton(onClick = onDelete) {
      Icon(Icons.Outlined.Delete, contentDescription = "Delete $title", tint = TextSecondary)
    }
  }
}

// ─── Blocked people ───────────────────────────────────────────────────────────

@Composable
fun BlockedPage(viewModel: ContributionsStateHolder, onBack: () -> Unit) {
  val blocked by viewModel.blocked.collectAsState()
  LaunchedEffect(Unit) { viewModel.loadBlocked() }

  AccountPage("Blocked people", onBack) {
    if (blocked?.isEmpty() == true) {
      EmptyState(Icons.Outlined.Block, "Nobody is blocked", "To stop seeing someone's reviews and photos, tap the three dots on one of them.")
    }
    blocked?.forEach { person ->
      Card(modifier = Modifier.padding(bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(person.userName, style = MaterialTheme.typography.titleMedium, color = TextPrimary, modifier = Modifier.weight(1f))
          TextButton(onClick = { viewModel.unblock(person.userId) }) {
            Text("Unblock", color = BrandBlueDark)
          }
        }
      }
    }
  }
}

// ─── Notifications ────────────────────────────────────────────────────────────

@Composable
fun NotificationsPage(onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val enabled by QuietPlaces.enabled(context).collectAsState(initial = false)
  var allowed by remember { mutableStateOf(QuietPlaces.canNotify(context)) }
  // They may come back from Android's own settings having changed this.
  LifecycleResumeEffect(Unit) {
    allowed = QuietPlaces.canNotify(context)
    onPauseOrDispose { }
  }

  fun set(on: Boolean) = scope.launch { QuietPlaces.setEnabled(context.applicationContext, on) }
  val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    allowed = QuietPlaces.canNotify(context)
    set(true) // remembered even if refused, so allowing it later is enough
  }

  AccountPage("Notifications", onBack) {
    Card {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.toggleable(value = enabled, role = Role.Switch) { on ->
          if (on && !allowed && Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
          else set(on)
        }
      ) {
        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
          Text("Quiet saved places", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
          Text("When the wait is under 15 minutes or at least 30% shorter than the usual daytime average", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        Switch(checked = enabled, onCheckedChange = null, colors = SwitchDefaults.colors(checkedTrackColor = BrandBlueDark))
      }
      if (enabled && !allowed) {
        Spacer(modifier = Modifier.height(12.dp))
        Text("Android is blocking notifications from Skip.", style = MaterialTheme.typography.bodyMedium, color = StatusRed)
        TextButton(
          contentPadding = PaddingValues(0.dp),
          onClick = {
            context.startActivity(
              Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            )
          }
        ) { Text("Open settings", color = BrandBlueDark) }
      }
    }
    Text(
      "Your phone checks about every half hour between 8 AM and 9 PM, later if it is saving battery. " +
        "You'll get at most one alert a day for each place.",
      style = MaterialTheme.typography.bodySmall, color = TextSecondary, modifier = Modifier.padding(start = 4.dp, top = 12.dp)
    )
  }
}
