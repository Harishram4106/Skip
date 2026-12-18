package com.example

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.ApiResult
import com.example.data.SessionStore
import com.example.data.SkipRepository
import com.example.network.PlaceResponse
import com.example.network.SkipApiClient
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

// Alerts for saved places that have become quiet. The phone checks by itself, so this
// needs no push service, and works with a server that sleeps when idle.

private const val WORK_NAME = "quiet-places"
private const val CHANNEL = "quiet-places"
private const val NOTIFICATION_ID = 1
private const val FIRST_HOUR = 8
private const val LAST_HOUR = 20 // checks up to 8:59 PM

// ─── Deciding what is worth an alert ──────────────────────────────────────────

/** What the last check saw, and who has been alerted about on [date]. */
data class AlertHistory(
  val quiet: Set<String> = emptySet(),
  val date: String = "",
  val alerted: Set<String> = emptySet()
)

private fun PlaceResponse.shorterThanUsual(): Boolean {
  val baseline = usualWait ?: return false
  return baseline > 0 && estimatedWait * 10 <= baseline * 7
}

internal fun PlaceResponse.alertText(): String {
  val comparison = if (shorterThanUsual()) " · usually $usualWait min" else ""
  return "About $estimatedWait min$comparison · ${waitSourceDetail()}"
}

/**
 * Saved places that have just become quiet, and the history to keep for next time.
 * Each place gets at most one alert a day, so a wait hovering around the limit can't nag.
 */
fun newlyQuiet(places: List<PlaceResponse>, history: AlertHistory, today: String): Pair<List<PlaceResponse>, AlertHistory> {
  val alerted = if (history.date == today) history.alerted else emptySet()
  val quiet = places.filter { it.isOpen && (it.crowdLevel == "Low" || it.shorterThanUsual()) }
  val fresh = quiet.filter { it.placeId !in history.quiet && it.placeId !in alerted }
  return fresh to AlertHistory(quiet.ids(), today, alerted + fresh.ids())
}

private fun List<PlaceResponse>.ids() = map { it.placeId }.toSet()

// ─── Settings ─────────────────────────────────────────────────────────────────

private val Context.alertStore by preferencesDataStore(name = "skip_alerts")
private val ENABLED = booleanPreferencesKey("enabled")
private val QUIET = stringSetPreferencesKey("quiet")
private val ALERTED = stringSetPreferencesKey("alerted")
private val DATE = stringPreferencesKey("date")

object QuietPlaces {
  fun enabled(context: Context) = context.alertStore.data.map { it[ENABLED] ?: false }

  suspend fun setEnabled(context: Context, on: Boolean) {
    context.alertStore.edit {
      it.clear() // start afresh, so turning it on reports what is quiet right now
      it[ENABLED] = on
    }
    val work = WorkManager.getInstance(context)
    if (!on) {
      work.cancelUniqueWork(WORK_NAME)
      return
    }
    work.enqueueUniquePeriodicWork(
      WORK_NAME,
      ExistingPeriodicWorkPolicy.UPDATE,
      PeriodicWorkRequestBuilder<QuietPlacesWorker>(30, TimeUnit.MINUTES)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .build()
    )
  }

  fun canNotify(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

  internal suspend fun check(context: Context) {
    if (!canReachConfiguredBackend(context)) return
    if (!enabled(context).first() || !canNotify(context)) return
    if (LocalTime.now().hour !in FIRST_HOUR..LAST_HOUR) return
    // With the app closed there is no session in memory yet.
    if (SkipApiClient.authToken == null) {
      val session = SessionStore.load(context) ?: return
      SkipApiClient.authToken = session.token
      SkipApiClient.refreshToken = session.refreshToken
    }
    // On any failure, simply try again at the next check.
    val saved = (SkipRepository().getFavorites() as? ApiResult.Success)?.data ?: return

    val stored = context.alertStore.data.first()
    if (stored[ENABLED] != true || !canNotify(context)) return
    val history = AlertHistory(stored[QUIET].orEmpty(), stored[DATE].orEmpty(), stored[ALERTED].orEmpty())
    val (fresh, next) = newlyQuiet(saved, history, LocalDate.now().toString())
    context.alertStore.edit {
      it[QUIET] = next.quiet
      it[DATE] = next.date
      it[ALERTED] = next.alerted
    }
    if (fresh.isNotEmpty()) notify(context, fresh)
  }

  private fun notify(context: Context, places: List<PlaceResponse>) {
    if (Build.VERSION.SDK_INT >= 33 &&
      ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return
    if (Build.VERSION.SDK_INT >= 26) {
      context.getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(CHANNEL, "Quiet saved places", NotificationManager.IMPORTANCE_DEFAULT)
      )
    }
    val only = places.singleOrNull()
    val text = only?.alertText() ?: places.joinToString("\n") { "${it.name} · ${it.alertText()}" }
    val title = when {
      only == null -> "Short waits at ${places.size} saved places"
      only.shorterThanUsual() -> "Shorter wait than usual at ${only.name}"
      else -> "${only.name} is quiet now"
    }
    val open = Intent(context, MainActivity::class.java)
      .setAction(Intent.ACTION_VIEW)
      .setData((only?.let { LinkTarget.Place(it.placeId) } ?: LinkTarget.SavedPlaces).uri)
    NotificationManagerCompat.from(context).notify(
      NOTIFICATION_ID,
      NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setColor(context.getColor(R.color.brand))
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setContentIntent(
          PendingIntent.getActivity(
            context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
          )
        )
        .setAutoCancel(true)
        .build()
    )
  }
}

class QuietPlacesWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    QuietPlaces.check(applicationContext)
    return Result.success()
  }
}

// ─── Links into the app ───────────────────────────────────────────────────────

/** Where a notification or a shared link leads. */
sealed class LinkTarget(val uri: Uri) {
  data class Place(val id: String) : LinkTarget("skip://place/${Uri.encode(id)}".toUri())
  data object SavedPlaces : LinkTarget("skip://saved".toUri())

  companion object {
    fun from(uri: Uri?): LinkTarget? = when {
      uri?.scheme != "skip" -> null
      uri.host == "saved" -> SavedPlaces
      uri.host == "place" -> uri.lastPathSegment?.takeIf { it.isNotBlank() }?.let(::Place)
      else -> null
    }
  }
}
