package com.example

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.network.CheckInResponse
import com.example.network.StatsResponse
import com.example.network.UserResponse
import com.example.ui.theme.*
import com.example.viewmodel.*

enum class ProfilePage { PersonalInfo, Contributions, History, Notifications, Blocked }

@Composable
fun ProfileContent(session: SessionFeatures, page: ProfilePage?, onPage: (ProfilePage?) -> Unit) {
  val viewModel = session.profile
  val user by viewModel.currentUser.collectAsState()
  val stats by viewModel.stats.collectAsState()
  val dashboardScroll = rememberScrollState()
  var showDelete by rememberSaveable { mutableStateOf(false) }
  val context = LocalContext.current

  // Returning from the email confirmation page can change the account state.
  LifecycleResumeEffect(page) {
    viewModel.refreshUser()
    if (page == null) viewModel.loadStats()
    onPauseOrDispose { }
  }

  when (page) {
    ProfilePage.PersonalInfo -> return PersonalInfoPage(viewModel) { onPage(null) }
    ProfilePage.Contributions -> return ContributionsPage(session.contributions) { onPage(null) }
    ProfilePage.History -> return CheckInHistoryPage(viewModel) { onPage(null) }
    ProfilePage.Notifications -> return NotificationsPage { onPage(null) }
    ProfilePage.Blocked -> return BlockedPage(session.contributions) { onPage(null) }
    null -> Unit
  }

  if (showDelete) DeleteAccountDialog(viewModel) { showDelete = false }

  Page(scrollState = dashboardScroll) {
    PageTitle("Profile")
    ProfileHeader(user) { onPage(ProfilePage.PersonalInfo) }

    if (user?.mustConfirmEmail == true) {
      Spacer(Modifier.height(12.dp))
      EmailConfirmationCard(viewModel::resendVerification)
    }

    GroupTitle("Your activity")
    ActivitySummary(stats, onRetry = viewModel::loadStats)
    Spacer(Modifier.height(10.dp))
    ActivityShortcuts(
      onCheckIns = { onPage(ProfilePage.History) },
      onContributions = { onPage(ProfilePage.Contributions) }
    )

    ProfileGroup("Settings") {
      ProfileRow(Icons.Outlined.Notifications, "Notifications", "Quiet alerts for saved places") {
        onPage(ProfilePage.Notifications)
      }
      ProfileDivider()
      ProfileRow(Icons.Outlined.Block, "Blocked people") { onPage(ProfilePage.Blocked) }
    }
    ProfileGroup("Help & privacy") {
      ProfileRow(Icons.AutoMirrored.Outlined.HelpOutline, "Help center") { openPage(context, "help") }
      ProfileDivider()
      ProfileRow(Icons.AutoMirrored.Outlined.Article, "Terms of service") { openPage(context, "terms") }
      ProfileDivider()
      ProfileRow(Icons.Outlined.PrivacyTip, "Privacy policy") { openPage(context, "privacy") }
    }
    ProfileGroup("Account") {
      ProfileRow(Icons.AutoMirrored.Outlined.Logout, "Sign out", showArrow = false) { session.auth.logout() }
      ProfileDivider()
      ProfileRow(Icons.Outlined.DeleteForever, "Delete account", tint = StatusRed, showArrow = false) {
        showDelete = true
      }
    }
  }
}

@Composable
private fun ProfileHeader(user: UserResponse?, onEdit: () -> Unit) {
  val name = user?.name?.trim().orEmpty()
  val handle = user?.username?.trim().orEmpty()
  val initials = remember(name) {
    val names = name.split(Regex("""\s+""")).filter(String::isNotEmpty)
    listOfNotNull(names.firstOrNull(), names.lastOrNull()?.takeIf { names.size > 1 })
      .joinToString("") { it.substring(0, it.offsetByCodePoints(0, 1)).uppercase() }
  }

  Column(
    modifier = Modifier.fillMaxWidth().tabHeader().padding(20.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
      Box(
        modifier = Modifier.size(58.dp).background(Color.White.copy(alpha = 0.17f), CircleShape),
        contentAlignment = Alignment.Center
      ) {
        if (initials.isEmpty()) {
          Icon(Icons.Outlined.Person, contentDescription = null, tint = Color.White)
        } else {
          Text(initials, style = MaterialTheme.typography.titleLarge, color = Color.White,
            maxLines = 1, overflow = TextOverflow.Clip)
        }
      }
      Column(modifier = Modifier.weight(1f)) {
        Text(
          name.ifBlank { handle.ifBlank { "Your account" } },
          style = MaterialTheme.typography.headlineSmall,
          color = Color.White,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis
        )
        if (handle.isNotEmpty() && name.isNotEmpty()) {
          Text("@$handle", style = MaterialTheme.typography.bodyMedium, color = HeaderText,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      }
    }

    Button(
      onClick = onEdit,
      enabled = user != null,
      colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF133F80)),
      contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
    ) {
      Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(17.dp))
      Spacer(Modifier.width(8.dp))
      Text("Edit profile")
    }
  }
}

@Composable
private fun EmailConfirmationCard(onResend: () -> Unit) {
  Card(color = BlueTint, padding = PaddingValues(14.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Icon(Icons.Outlined.MailOutline, contentDescription = null, tint = BrandBlueDark, modifier = Modifier.padding(top = 1.dp))
      Column {
        Text("Confirm your email", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
        Text("Confirm to post reviews, add photos, and report waits.", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        TextButton(onClick = onResend, contentPadding = PaddingValues(0.dp)) { Text("Send a new link") }
      }
    }
  }
}

@Composable
private fun ActivitySummary(state: ProfileStatsUiState, onRetry: () -> Unit) {
  Card(padding = PaddingValues(16.dp)) {
    when (state) {
      ProfileStatsUiState.Loading -> Row(
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        CircularProgressIndicator(Modifier.size(20.dp), color = BrandBlueDark, strokeWidth = 2.dp)
        Text("Loading activity…", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
      }
      ProfileStatsUiState.Error -> Row(
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Text("Couldn’t load activity.", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        TextButton(onClick = onRetry) { Text("Retry") }
      }
      is ProfileStatsUiState.Success -> ActivityMetrics(state.stats)
    }
  }
}

@Composable
private fun ActivityMetrics(stats: StatsResponse) {
  if (stats.visits == 0 && stats.rank == null) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
      ProfileIcon(Icons.Outlined.Timelapse)
      Column {
        Text("See how much time you save", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
        Text("Check in at a place to start tracking your waits.", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
      }
    }
    return
  }

  val saved = timeSaved(stats).removePrefix("About ")
  if (LocalDensity.current.fontScale > 1.3f) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Metric(saved, "Estimated time saved", BrandBlueDark)
      Metric(stats.visits.toString(), "Tracked visits", TextPrimary)
    }
  } else {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
      Metric(saved, "Estimated time saved", BrandBlueDark, Modifier.weight(1.45f))
      Metric(stats.visits.toString(), "Tracked visits", TextPrimary, Modifier.weight(1f))
    }
  }
  Text(timeSavedNote(stats), style = MaterialTheme.typography.bodySmall, color = TextSecondary, modifier = Modifier.padding(top = 8.dp))

  stats.rank?.let { rank ->
    HorizontalDivider(color = Hairline, modifier = Modifier.padding(vertical = 12.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      ProfileIcon(Icons.Outlined.EmojiEvents, StatusOrange)
      Column {
        Text("$rank of contributors", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
        Text(stats.rankNote, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
      }
    }
  }
}

@Composable
private fun Metric(value: String, label: String, color: Color, modifier: Modifier = Modifier) {
  Column(modifier) {
    Text(value, style = MaterialTheme.typography.headlineMedium, color = color)
    Text(label, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
  }
}

@Composable
private fun ActivityShortcuts(onCheckIns: () -> Unit, onContributions: () -> Unit) {
  val checkIns = Icons.Outlined.History
  val contributions = Icons.Outlined.VolunteerActivism
  if (LocalDensity.current.fontScale > 1.3f) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      ActivityShortcut(checkIns, "Check-ins", Modifier.fillMaxWidth(), onCheckIns)
      ActivityShortcut(contributions, "My contributions", Modifier.fillMaxWidth(), onContributions)
    }
  } else {
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      ActivityShortcut(checkIns, "Check-ins", Modifier.weight(1f).fillMaxHeight(), onCheckIns)
      ActivityShortcut(contributions, "My contributions", Modifier.weight(1f).fillMaxHeight(), onContributions)
    }
  }
}

@Composable
private fun ActivityShortcut(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
  Surface(
    onClick = onClick,
    modifier = modifier,
    shape = RoundedCornerShape(20.dp),
    color = Color(0xFFE6EFFC),
    contentColor = TextPrimary
  ) {
    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = BrandBlueDark, modifier = Modifier.size(22.dp))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = BrandBlueDark, modifier = Modifier.size(19.dp))
      }
      Text(label, style = MaterialTheme.typography.titleSmall)
    }
  }
}

@Composable
fun GroupTitle(text: String) = Text(
  text, style = MaterialTheme.typography.titleMedium, color = TextPrimary,
  modifier = Modifier.padding(start = 2.dp, top = 22.dp, bottom = 8.dp).semantics { heading() }
)

@Composable
private fun ProfileGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
  GroupTitle(title)
  Card(padding = PaddingValues(0.dp), content = content)
}

@Composable
private fun ProfileDivider() = HorizontalDivider(color = Hairline, modifier = Modifier.padding(start = 62.dp))

@Composable
private fun ProfileIcon(icon: ImageVector, tint: Color = BrandBlueDark) {
  Box(Modifier.size(36.dp).background(tint.copy(alpha = 0.10f), RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
  }
}

@Composable
private fun ProfileRow(
  icon: ImageVector,
  label: String,
  supportingText: String? = null,
  tint: Color = BrandBlueDark,
  showArrow: Boolean = true,
  onClick: () -> Unit
) {
  Surface(onClick = onClick, color = Color.Transparent) {
    Row(
      modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      ProfileIcon(icon, tint)
      Column(Modifier.weight(1f)) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = if (tint == StatusRed) StatusRed else TextPrimary)
        supportingText?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TextSecondary) }
      }
      if (showArrow) {
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(20.dp), tint = TextSecondary)
      }
    }
  }
}

@Composable
private fun DeleteAccountDialog(viewModel: ProfileStateHolder, onDismiss: () -> Unit) {
  val state by viewModel.deletionState.collectAsState()
  val password = remember { TextFieldState() }
  val deleting = state is DeletionUiState.Loading
  val user by viewModel.currentUser.collectAsState()
  val useGoogle = user?.hasPassword == false && isGoogleSignInAvailable
  val context = LocalContext.current

  DisposableEffect(Unit) { onDispose { viewModel.resetDeletionState() } }

  AlertDialog(
    onDismissRequest = { if (!deleting) onDismiss() },
    title = { Text("Delete your account?", color = TextPrimary) },
    text = {
      Column {
        Text(
          "This erases your account, check-ins, saved places and reviews straight away. It can't be undone. " +
            "Waits you reported stay, without your name.",
          color = TextSecondary,
          style = MaterialTheme.typography.bodyMedium)
        Spacer(modifier = Modifier.height(12.dp))
        if (useGoogle) Text("Google will ask you to confirm it's you.", color = TextPrimary, style = MaterialTheme.typography.bodyMedium)
        else AccountPasswordField("Your password", password, enabled = !deleting)
        (state as? DeletionUiState.Error)?.let {
          Spacer(modifier = Modifier.height(8.dp))
          Text(it.message, color = StatusRed, style = MaterialTheme.typography.bodySmall)
        }
      }
    },
    confirmButton = {
      if (deleting) CircularProgressIndicator(color = StatusRed, modifier = Modifier.size(24.dp))
      else TextButton(onClick = {
        if (useGoogle) viewModel.deleteAccountWithGoogle { requestGoogleToken(context) }
        else viewModel.deleteAccount(password.text.toString())
      }) {
        Text("Delete forever", color = StatusRed)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss, enabled = !deleting) { Text("Keep account", color = TextSecondary) }
    }
  )
}

@Composable
private fun CheckInHistoryPage(viewModel: ProfileStateHolder, onBack: () -> Unit) {
  val history by viewModel.historyState.collectAsState()
  LaunchedEffect(viewModel) { viewModel.loadHistory() }

  AccountPage("Recent check-ins", onBack) {
    when (val state = history) {
      HistoryUiState.Idle, HistoryUiState.Loading -> Box(
        Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center
      ) { CircularProgressIndicator(color = BrandBlueDark) }
      is HistoryUiState.Error -> Card {
        Text(state.message, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = viewModel::loadHistory) { Text("Retry") }
      }
      is HistoryUiState.Success -> {
        if (state.checkins.isEmpty()) {
          Card {
            EmptyState(Icons.Outlined.History, "No check-ins yet", "Check in at a place to see it here.")
          }
        } else {
          Card(padding = PaddingValues(0.dp)) {
            state.checkins.forEachIndexed { index, entry ->
              if (index > 0) ProfileDivider()
              CheckInRow(entry)
            }
          }
        }
      }
    }
  }
}

@Composable
private fun CheckInRow(entry: CheckInResponse) {
  val (label, color) = when (entry.status) {
    "checked_in" -> "Checked in" to StatusGreen
    "checked_out" -> "Checked out" to TextSecondary
    "auto_checked_out" -> "Auto checked out" to StatusOrange
    else -> "Visit recorded" to TextSecondary
  }
  Row(
    modifier = Modifier.fillMaxWidth().padding(14.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    ProfileIcon(Icons.Outlined.History, color)
    Column {
      Text(entry.placeName ?: "Unknown place", style = MaterialTheme.typography.titleSmall, color = TextPrimary)
      Text(label, style = MaterialTheme.typography.labelMedium, color = color)
      Text(formatTimestamp(entry.timestamp), style = MaterialTheme.typography.bodySmall, color = TextSecondary)
    }
  }
}
