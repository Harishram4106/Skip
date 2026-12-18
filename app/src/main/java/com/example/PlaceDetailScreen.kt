package com.example

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import com.example.viewmodel.*
import com.example.network.*
import android.widget.Toast
import androidx.core.net.toUri
import androidx.compose.ui.platform.LocalContext
import com.example.ui.theme.*

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp

// A place's own page: its wait, the hours ahead, photos, reports, reviews and checking in.

@Composable
fun PlacePage(session: SessionFeatures, onBack: () -> Unit) {
  val context = LocalContext.current
  val viewModel = session.detail
  val selected by viewModel.selectedPlace.collectAsState()
  val checkInState by viewModel.checkInState.collectAsState()
  val queueState by viewModel.queueState.collectAsState()
  val place = selected?.withQueue((queueState as? QueueUiState.Success)?.queue) ?: return
  var reporting by remember(place.placeId) { mutableStateOf(false) }
  var reviewing by remember(place.placeId) { mutableStateOf(false) }

  // Surface backend rejections (e.g. "already checked in elsewhere")
  // instead of leaving the button looking like nothing happened.
  LaunchedEffect(checkInState) {
    (checkInState as? CheckInUiState.Error)?.let { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
  }

  if (reporting) {
    ReportWaitDialog(place.name, onDismiss = { reporting = false }) { wait, people ->
      session.contributions.submitReport(place.placeId, wait, people)
      reporting = false
    }
  }
  if (reviewing) {
    WriteReviewDialog(place.name, onDismiss = { reviewing = false }, onSubmit = { rating, comment ->
      session.contributions.submitReview(place.placeId, rating, comment)
      reviewing = false
    })
  }

  Column(modifier = Modifier.fillMaxSize().wash()) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
      IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = TextPrimary) }
      Spacer(modifier = Modifier.weight(1f))
      IconButton(onClick = { sharePlace(context, place) }) {
        Icon(Icons.Outlined.Share, contentDescription = "Share ${place.name}", tint = TextPrimary)
      }
      IconButton(onClick = { session.favorites.toggleFavorite(place) }) {
        if (place.isFavorite) Icon(Icons.Filled.Favorite, contentDescription = "Remove from Saved", tint = BrandBlueDark)
        else Icon(Icons.Outlined.FavoriteBorder, contentDescription = "Save", tint = TextPrimary)
      }
    }

    Column(
      verticalArrangement = Arrangement.spacedBy(12.dp),
      modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 20.dp)
    ) {
      PlaceHeader(place)
      WaitCard(viewModel, place)
      HoursCard(viewModel)
      PhotosCard(session, place)
      ReportsCard(viewModel)
      ReviewsCard(session) { reviewing = true }
    }

    val checkedIn = checkInState is CheckInUiState.CheckedIn
    val busy = checkInState is CheckInUiState.Loading
    Surface(color = Color.White, shadowElevation = 12.dp, modifier = Modifier.fillMaxWidth()) {
      Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)
      ) {
        Button(
          onClick = { reporting = true },
          modifier = Modifier.weight(1f).heightIn(min = 52.dp),
          colors = ButtonDefaults.buttonColors(containerColor = BlueTint, contentColor = BrandBlueDark),
          contentPadding = PaddingValues(horizontal = 12.dp)
        ) { Text("Report wait") }
        Button(
          onClick = { if (checkedIn) viewModel.checkOut(place.placeId) else viewModel.checkIn(place.placeId) },
          modifier = Modifier.weight(1f).heightIn(min = 52.dp),
          contentPadding = PaddingValues(horizontal = 12.dp),
          enabled = !busy
        ) {
          if (busy) CircularProgressIndicator(color = Color.White, modifier = Modifier.size(22.dp))
          else Text(if (checkedIn) "Check out" else "Check in")
        }
      }
    }
  }
}

@Composable
private fun PlaceHeader(place: PlaceResponse) {
  val context = LocalContext.current
  fun open(intent: android.content.Intent, missing: String) = try {
    context.startActivity(intent)
  } catch (e: android.content.ActivityNotFoundException) {
    Toast.makeText(context, missing, Toast.LENGTH_SHORT).show()
  }

  Column(modifier = Modifier.padding(top = 4.dp, bottom = 4.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
        Text(place.name, style = MaterialTheme.typography.headlineMedium, color = TextPrimary, modifier = Modifier.semantics { heading() })
        if (place.alternateNames.isNotEmpty()) {
          Text(place.alternateNames.joinToString(" · "), style = MaterialTheme.typography.bodyLarge, color = TextSecondary)
        }
        val where = listOfNotNull(place.address.ifBlank { null }, formatDistance(place.distanceKm)).joinToString(" \u00b7 ")
        if (where.isNotEmpty()) Text(where, style = MaterialTheme.typography.bodyMedium, color = TextSecondary, modifier = Modifier.padding(top = 2.dp))
      }
      KindIcon(place.type)
    }
    Row(modifier = Modifier.padding(top = 6.dp)) {
      Text(
        if (place.isOpen) "Open" else "Closed", style = MaterialTheme.typography.labelLarge,
        color = if (place.isOpen) StatusGreen else StatusRed, modifier = Modifier.alignByBaseline()
      )
      Text(hoursText(place), style = MaterialTheme.typography.bodyMedium, color = TextSecondary, modifier = Modifier.alignByBaseline().padding(start = 8.dp))
    }
    if (place.type == "hospital") {
      Surface(color = Color(0xFFFDECEC), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(
          "In an emergency, call your local emergency number or go straight in. Waits here are only estimates.",
          style = MaterialTheme.typography.bodyMedium, color = StatusRed, modifier = Modifier.padding(14.dp)
        )
      }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 14.dp)) {
      QuickAction(Icons.Outlined.Directions, "Directions") {
        val uri = "geo:${place.latitude},${place.longitude}?q=${place.latitude},${place.longitude}(${android.net.Uri.encode(place.name)})".toUri()
        open(android.content.Intent(android.content.Intent.ACTION_VIEW, uri), "No maps app installed")
      }
      // This opens the dialer with the number filled in; it never places a call itself.
      if (!place.phone.isNullOrBlank()) QuickAction(Icons.Outlined.Call, "Call") {
        open(android.content.Intent(android.content.Intent.ACTION_DIAL, "tel:${place.phone}".toUri()), "No dialer app available")
      }
    }
  }
}

@Composable
private fun QuickAction(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, onClick: () -> Unit) = Surface(
  color = Color.White, shape = CircleShape, border = BorderStroke(1.dp, Hairline),
  modifier = Modifier.bouncingClickable(onClick = onClick)
) {
  Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 44.dp).padding(start = 14.dp, end = 18.dp)) {
    Icon(icon, contentDescription = null, tint = BrandBlueDark, modifier = Modifier.size(20.dp))
    Text(text, style = MaterialTheme.typography.labelLarge, color = TextPrimary, modifier = Modifier.padding(start = 8.dp))
  }
}

/** The answer people came for, then how sure it is. */
@Composable
private fun WaitCard(viewModel: PlaceDetailStateHolder, place: PlaceResponse) {
  val predictionState by viewModel.predictionState.collectAsState()
  val level = place.crowdLevel

  Card(padding = PaddingValues(20.dp)) {
    if (!place.isOpen) {
      Text(if (place.hoursListed) "Closed now" else "Likely closed now", style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
      Text("The hours below are for the next time it opens.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary, modifier = Modifier.padding(top = 4.dp))
      return@Card
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text("Estimated wait", style = MaterialTheme.typography.titleSmall, color = TextSecondary, modifier = Modifier.weight(1f))
      Surface(color = crowdColor(level).copy(alpha = 0.12f), shape = CircleShape) {
        Text(
          when (level) { "Low" -> "Quiet"; "Moderate" -> "Moderate"; else -> "Busy" },
          softWrap = false, style = MaterialTheme.typography.labelMedium, color = crowdColor(level),
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
        )
      }
    }
    Row {
      Text(
        "${place.estimatedWait}", color = TextPrimary, modifier = Modifier.alignByBaseline(),
        style = MaterialTheme.typography.displayLarge.copy(fontSize = 60.sp, lineHeight = 66.sp, letterSpacing = (-1.5).sp)
      )
      Text("min", style = MaterialTheme.typography.titleLarge, color = TextSecondary, modifier = Modifier.alignByBaseline().padding(start = 6.dp))
    }
    Text(place.waitSourceDetail(), style = MaterialTheme.typography.labelLarge, color = BrandBlueDark)
    val prediction = (predictionState as? PredictionUiState.Success)?.prediction
    if (prediction != null) {
      // Queue and explanation arrive independently. Never explain a different number.
      val note = if (prediction.predictedWait == place.estimatedWait) "${prediction.reason} ${prediction.confidence}"
        else prediction.confidence
      Text(note, style = MaterialTheme.typography.bodyMedium, color = TextSecondary, modifier = Modifier.padding(top = 4.dp))
    }
    val people = place.currentQueue
    if (people > 0) {
      Text(
        if (people == 1) "1 person is checked in here with Skip" else "$people people are checked in here with Skip",
        style = MaterialTheme.typography.labelMedium, color = BrandBlueDark, modifier = Modifier.padding(top = 8.dp)
      )
    }
  }
}

/** The wait for each hour it is open. Tapping a bar reads out that hour; it starts on the best one. */
@Composable
private fun HoursCard(viewModel: PlaceDetailStateHolder) {
  val state by viewModel.bestTimeState.collectAsState()
  val best = (state as? BestTimeUiState.Success)?.bestTime
  val slots = best?.allPredictions.orEmpty()
  val bestIndex = best?.recommendedIndex() ?: 0
  var picked by remember(best) { mutableIntStateOf(bestIndex) }

  Card(padding = PaddingValues(20.dp)) {
    val slot = slots.getOrNull(picked)
    Text(
      when {
        slot == null -> "Hours ahead"
        picked == bestIndex -> "Best time to go"
        else -> "If you go at"
      },
      style = MaterialTheme.typography.titleSmall, color = TextSecondary
    )
    if (slot == null || best == null) {
      Text(
        if (state is BestTimeUiState.Error) "Not available right now" else "Working it out\u2026",
        style = MaterialTheme.typography.bodyMedium, color = TextSecondary, modifier = Modifier.padding(top = 4.dp)
      )
      return@Card
    }
    Column(modifier = Modifier.padding(top = 2.dp, bottom = 16.dp)) {
      Text(best.slotLabel(picked), style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
      Text("about ${slot.wait} min", style = MaterialTheme.typography.bodyLarge, color = TextSecondary)
    }
    val longest = slots.maxOf { it.wait }.coerceAtLeast(1)
    val chart = rememberLazyListState(initialFirstVisibleItemIndex = bestIndex)
    LaunchedEffect(best) { chart.scrollToItem(bestIndex) }
    LazyRow(state = chart, modifier = Modifier.fillMaxWidth()) {
      items(slots.size) { index ->
        val it = slots[index]
        val chosen = index == picked
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          modifier = Modifier
            .width(if (':' in it.hour) 72.dp else 52.dp)
            .clickable(interactionSource = null, indication = null) { picked = index }
            .semantics(mergeDescendants = true) { contentDescription = "${best.slotLabel(index)}, about ${it.wait} minutes"; this.selected = chosen }
        ) {
          Box(contentAlignment = Alignment.BottomCenter, modifier = Modifier.height(88.dp)) {
            Box(
              modifier = Modifier
                .width(22.dp)
                .fillMaxHeight((it.wait / longest.toFloat()).coerceAtLeast(0.06f))
                .background(if (chosen) BrandBlueDark else ChartBar, RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))
            )
          }
          HorizontalDivider(color = Hairline)
          LimitTextSize(1.2f) {
            Text(
              it.hour.replace(" ", "").lowercase(), maxLines = 1, softWrap = false,
              style = MaterialTheme.typography.labelSmall, color = if (chosen) TextPrimary else TextSecondary,
              modifier = Modifier.padding(top = 6.dp)
            )
          }
        }
      }
    }
  }
}

/** A heading with, usually, something to do about it. */
@Composable
fun CardHeading(text: String, action: String? = null, onAction: () -> Unit = {}) = Row(
  verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp)
) {
  Text(text, style = MaterialTheme.typography.titleMedium, color = TextPrimary, modifier = Modifier.weight(1f).semantics { heading() })
  if (action != null) TextButton(onClick = onAction, contentPadding = PaddingValues(horizontal = 8.dp)) { Text(action) }
}

@Composable
private fun ReportsCard(viewModel: PlaceDetailStateHolder) {
  val state by viewModel.reportsState.collectAsState()
  Card(padding = PaddingValues(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 16.dp)) {
    CardHeading("What people waited")
    when (val current = state) {
      is ReportsUiState.Success -> {
        if (current.data.reports.isEmpty()) Text("No reports yet. Waited here? Yours will help the next person.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        current.data.reports.take(3).forEach { report ->
          Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp, horizontal = 0.dp).padding(end = 8.dp)) {
            Text("${report.waitMinutes} min", style = MaterialTheme.typography.titleSmall, color = TextPrimary, modifier = Modifier.weight(1f))
            Text(formatTimestamp(report.timestamp), style = MaterialTheme.typography.bodySmall, color = TextSecondary)
          }
        }
        val average = current.data.averageReportedWait
        if (average != null && current.data.reportCount > 1) {
          Text("${average.toInt()} min on average, from ${current.data.reportCount} reports", style = MaterialTheme.typography.bodySmall, color = TextSecondary, modifier = Modifier.padding(top = 4.dp))
        }
      }
      is ReportsUiState.Error -> Text(current.message, style = MaterialTheme.typography.bodySmall, color = StatusRed)
      else -> CircularProgressIndicator(color = BrandBlueDark, modifier = Modifier.size(20.dp))
    }
  }
}

@Composable
private fun ReviewsCard(session: SessionFeatures, onWrite: () -> Unit) {
  val state by session.detail.reviewsState.collectAsState()
  Card(padding = PaddingValues(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 16.dp)) {
    CardHeading("Reviews", "Write one", onWrite)
    when (val current = state) {
      is ReviewsUiState.Success ->
        if (current.data.reviewCount == 0) Text("No reviews yet.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        else {
          Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 4.dp)) {
            Text("${current.data.averageRating}", style = MaterialTheme.typography.titleLarge, color = TextPrimary)
            Spacer(modifier = Modifier.width(8.dp))
            StarRow(current.data.averageRating)
            Text("${current.data.reviewCount}", style = MaterialTheme.typography.bodySmall, color = TextSecondary, modifier = Modifier.padding(start = 6.dp))
          }
          current.data.reviews.take(2).forEach { review ->
            Row(modifier = Modifier.padding(vertical = 4.dp)) {
              Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                  Text(review.userName, style = MaterialTheme.typography.labelMedium, color = TextPrimary)
                  Spacer(modifier = Modifier.width(6.dp))
                  StarRow(review.rating.toDouble(), size = 12)
                }
                if (review.comment.isNotBlank()) Text(review.comment, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
              }
              PostMenu(session, "review", review.reviewId, review.userId, review.userName)
            }
          }
        }
      is ReviewsUiState.Error -> Text(current.message, style = MaterialTheme.typography.bodySmall, color = StatusRed)
      else -> CircularProgressIndicator(color = BrandBlueDark, modifier = Modifier.size(20.dp))
    }
  }
}

@Composable
fun StarRow(rating: Double, size: Int = 16) {
  Row {
    for (i in 1..5) {
      Icon(
        if (rating >= i - 0.25) Icons.Filled.Star else Icons.Outlined.StarBorder,
        contentDescription = null,
        tint = StatusOrange,
        modifier = Modifier.size(size.dp)
      )
    }
  }
}

@Composable
fun ReportWaitDialog(placeName: String, onDismiss: () -> Unit, onSubmit: (Int, Int?) -> Unit) {
  var waitText by remember { mutableStateOf("") }
  var peopleText by remember { mutableStateOf("") }
  val wait = waitText.toIntOrNull()
  val people = peopleText.toIntOrNull()
  val valid = wait != null && wait in 0..600

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Report your wait", color = TextPrimary) },
    text = {
      Column {
        Text("How long did you wait at $placeName?", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedTextField(
          value = waitText,
          onValueChange = { waitText = it.filter { c -> c.isDigit() }.take(3) },
          label = { Text("Wait in minutes") },
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
          value = peopleText,
          onValueChange = { peopleText = it.filter { c -> c.isDigit() }.take(4) },
          label = { Text("People in line (optional)") },
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          modifier = Modifier.fillMaxWidth()
        )
      }
    },
    confirmButton = {
      TextButton(onClick = { if (valid) onSubmit(wait, people) }, enabled = valid) {
        Text("Submit", color = if (valid) BrandBlueDark else TextPlaceholder)
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = TextSecondary) } }
  )
}

@Composable
fun WriteReviewDialog(
  placeName: String,
  onDismiss: () -> Unit,
  onSubmit: (Int, String) -> Unit,
  rating: Int = 0,
  comment: String = ""
) {
  var rating by remember { mutableIntStateOf(rating) }
  var comment by remember { mutableStateOf(comment) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Review $placeName", color = TextPrimary) },
    text = {
      Column {
        Row {
          for (i in 1..5) {
            IconButton(onClick = { rating = i }) {
              Icon(
                if (i <= rating) Icons.Filled.Star else Icons.Outlined.StarBorder,
                contentDescription = "$i star${if (i == 1) "" else "s"}",
                tint = StatusOrange,
                modifier = Modifier.size(28.dp)
              )
            }
          }
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
          value = comment,
          onValueChange = { comment = it.take(280) },
          label = { Text("Comment (optional)") },
          modifier = Modifier.fillMaxWidth(),
          maxLines = 3
        )
      }
    },
    confirmButton = {
      TextButton(onClick = { if (rating > 0) onSubmit(rating, comment) }, enabled = rating > 0) {
        Text("Post", color = if (rating > 0) BrandBlueDark else TextPlaceholder)
      }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = TextSecondary) } }
  )
}
