package com.example

import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import com.example.viewmodel.*
import com.example.network.*
import com.example.ui.theme.*
import java.time.DateTimeException
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.text.Normalizer

// Display formatting helpers shared across screens.

/** Show why a search in a different script found this place. */
fun PlaceResponse.matchedName(query: String): String? {
  val text = Normalizer.normalize(query.trim(), Normalizer.Form.NFC)
  if (text.isEmpty() || name.contains(text, ignoreCase = true)) return null
  return alternateNames.firstOrNull { it.contains(text, ignoreCase = true) }
}

/** Miles where road signs use them, going by the phone's region, and kilometres elsewhere. */
fun formatDistance(km: Double?, country: String = java.util.Locale.getDefault().country): String? {
  if (km == null) return null
  val (distance, unit) = if (country in setOf("US", "GB", "LR")) km * 0.621371 to "mi" else km to "km"
  return if (distance < 0.1) "nearby" else String.format(java.util.Locale.US, "%.1f %s", distance, unit)
}

fun crowdColor(crowdLevel: String): Color = when (crowdLevel) {
  "Low" -> StatusGreen
  "Moderate" -> StatusOrange
  else -> StatusRed
}

fun waitLabel(place: PlaceResponse): String =
  when {
    place.isOpen -> "${place.estimatedWait} min wait"
    place.hoursListed -> "Closed"
    else -> "Likely closed" // going by the usual hours for this kind of place
  }

/** Where it is (which also tells branches of a chain apart), how far, and how it is rated. */
fun placeLine(place: PlaceResponse): String = listOfNotNull(
  place.address.substringBefore(",").ifBlank { place.type.replaceFirstChar { it.uppercase() } },
  formatDistance(place.distanceKm),
  if (place.reviewCount > 0) "\u2605 ${place.rating}" else null
).joinToString(" \u00b7 ")

/** Opening hours, one rule per line: "Mo-Fr 09:00-17:00; Sa 10:00-14:00" has two. */
fun hoursText(place: PlaceResponse): String =
  place.openingHours?.split(";")?.joinToString("\n") { it.trim() }
    ?: "Hours not listed - assuming the usual ones"

fun waitColor(place: PlaceResponse): Color =
  if (place.isOpen) crowdColor(place.crowdLevel) else TextSecondary

/** Older servers omit the count, so we can't infer the source in that case. */
fun PlaceResponse.waitSource(): String = when (recentReportCount) {
  null -> "Estimate"
  0 -> "Typical wait"
  1 -> "1 report"
  else -> "$recentReportCount reports"
}

/** Use the venue's clock, like the opening hours. Absolute times stay accurate on an idle screen. */
fun PlaceResponse.waitSourceDetail(): String {
  val reported = (recentReportCount ?: 0) > 0
  val timestamp = (if (reported) latestReportAt else estimatedAt) ?: return waitSource()
  return try {
    val time = OffsetDateTime.parse(timestamp)
    val zone = timezone?.let { ZoneId.of(it) } ?: time.offset
    val local = time.atZoneSameInstant(zone)
    val pattern = if (local.toLocalDate() == LocalDate.now(zone)) "h:mm a" else "MMM d, h:mm a"
    val label = if (reported) "latest" else "as of"
    "${waitSource()} · $label ${local.format(DateTimeFormatter.ofPattern(pattern))}"
  } catch (_: DateTimeException) {
    waitSource()
  }
}

/** Use the server's selected instant, including when the clock repeats an hour. */
fun BestTimeResponse.recommendedIndex(): Int {
  val index = allPredictions.indexOfFirst {
    if (bestAt != null) it.at == bestAt else it.hour == bestTime && it.wait == expectedWait
  }
  return if (index >= 0) index else allPredictions.indices.minByOrNull { allPredictions[it].wait } ?: 0
}

fun BestTimeResponse.slotLabel(index: Int): String {
  val slot = allPredictions[index]
  val day = if (slot.at == null && index == recommendedIndex()) bestDay else slot.day
  val repeated = allPredictions.count { it.hour == slot.hour && it.day == slot.day } > 1
  val offset = if (repeated) slot.at?.takeLast(6)?.let { "UTC$it" } else null
  return listOfNotNull(day, slot.hour, offset).joinToString(" ")
}

fun formatTimestamp(iso: String): String = try {
  // Not Instant.parse: before Android 14 it rejects the "+00:00" the backend sends.
  val instant = java.time.OffsetDateTime.parse(iso).toInstant()
  java.time.format.DateTimeFormatter
    .ofPattern("MMM d, h:mm a")
    .withZone(java.time.ZoneId.systemDefault())
    .format(instant)
} catch (e: Exception) {
  iso
}

fun timeSaved(stats: StatsResponse): String {
  val minutes = stats.minutesSaved
  return when {
    minutes <= 0 -> "None yet"
    minutes < 60 -> "About $minutes min"
    minutes % 60 == 0 -> "About ${minutes / 60} h"
    else -> "About ${minutes / 60} h ${minutes % 60} min"
  }
}

fun timeSavedNote(stats: StatsResponse): String {
  if (stats.visits == 0) return "Check in when you visit a place, ideally when its wait is shorter than usual."
  val visits = "${stats.visits} visit${if (stats.visits == 1) "" else "s"}"
  return if (stats.minutesSaved > 0) "Estimated from $visits, compared with the average wait there that day."
  else "Overall, the waits on your $visits weren't shorter than average."
}
