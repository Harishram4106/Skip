package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import com.example.network.PhotoResponse
import com.example.network.PlaceResponse
import com.example.ui.theme.*
import com.example.viewmodel.SessionFeatures
import com.example.viewmodel.PhotosUiState
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Photos of a place, and reporting or blocking what other people post.

/** In development a photo's address is a path on the backend itself. */
fun photoAddress(url: String): String =
  if (url.startsWith("/")) BuildConfig.API_BASE_URL.trimEnd('/') + url else url

/**
 * The picked photo, upright and small enough to send. Null if it can't be read.
 *
 * It is redrawn here rather than only on the server, so the location a camera saves
 * inside a photo never leaves the phone.
 */
suspend fun readPhoto(context: Context, uri: Uri): ByteArray? {
  val request = ImageRequest.Builder(context)
    .data(uri)
    .size(1600)
    .precision(Precision.INEXACT) // never enlarges
    .allowHardware(false)
    .memoryCachePolicy(CachePolicy.DISABLED)
    .build()
  val bitmap = (context.imageLoader.execute(request).drawable as? BitmapDrawable)?.bitmap ?: return null
  return withContext(Dispatchers.Default) {
    ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
  }
}

@Composable
fun PhotosCard(session: SessionFeatures, place: PlaceResponse) {
  val context = LocalContext.current.applicationContext
  val state by session.detail.photosState.collectAsState()
  val uploading by session.contributions.uploadingPhoto.collectAsState()
  var open by remember(place.placeId) { mutableStateOf<PhotoResponse?>(null) }
  // Android's own picker: the app only ever sees the photo that was picked.
  val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
    if (uri != null) session.contributions.addPhoto(place.placeId) { readPhoto(context, uri) }
  }

  open?.let { PhotoViewer(session, it) { open = null } }

  Card(padding = PaddingValues(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 16.dp)) {
      if (uploading) CardHeading("Photos", "Adding\u2026")
      else CardHeading("Photos", "Add one") { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
      when (val current = state) {
        is PhotosUiState.Success ->
          if (current.photos.isEmpty()) {
            Text("No photos yet.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
          } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              items(current.photos, key = { it.photoId }) { photo ->
                AsyncImage(
                  model = photoAddress(photo.thumbUrl),
                  contentDescription = "Photo by ${photo.userName}",
                  contentScale = ContentScale.Crop,
                  modifier = Modifier
                    .size(120.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(ChipBackground)
                    .clickable(onClickLabel = "Open") { open = photo }
                )
              }
            }
          }
        is PhotosUiState.Error -> Text(current.message, style = MaterialTheme.typography.bodySmall, color = StatusRed)
        PhotosUiState.Loading -> CircularProgressIndicator(color = BrandBlue, modifier = Modifier.size(20.dp))
      }
  }
}

@Composable
private fun PhotoViewer(session: SessionFeatures, photo: PhotoResponse, onClose: () -> Unit) {
  Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
    // Black behind the clock too, not just the page dimmed.
    (LocalView.current.parent as? DialogWindowProvider)?.window?.setDimAmount(1f)
    Column(modifier = Modifier.fillMaxSize().background(Color.Black)) {
      Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(8.dp)) {
        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color.White) }
        Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
          Text(photo.userName, color = Color.White, style = MaterialTheme.typography.titleMedium)
          Text(formatTimestamp(photo.timestamp), color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
        }
        PostMenu(
          session, "photo", photo.photoId, photo.userId, photo.userName,
          tint = Color.White,
          onDelete = { session.contributions.deletePhoto(photo); onClose() },
          onBlocked = onClose
        )
      }
      AsyncImage(
        model = photoAddress(photo.url),
        contentDescription = "Photo of ${photo.placeName} by ${photo.userName}",
        contentScale = ContentScale.Fit,
        modifier = Modifier.weight(1f).fillMaxWidth()
      )
    }
  }
}

private val REPORT_REASONS = listOf(
  "offensive" to "Offensive or sexual",
  "wrong_place" to "Not about this place",
  "privacy" to "Shows or names someone without permission",
  "spam" to "Spam or advertising",
  "other" to "Something else"
)

private enum class Asking { Report, Block, Delete }

/** The menu on a review or photo. Nothing is shown on your own unless it can be deleted here. */
@Composable
fun PostMenu(
  session: SessionFeatures,
  kind: String,
  postId: String,
  userId: String,
  userName: String,
  tint: Color = TextSecondary,
  onDelete: (() -> Unit)? = null,
  onBlocked: () -> Unit = {}
) {
  val me by session.auth.currentUser.collectAsState()
  val mine = me?.userId == userId
  if (mine && onDelete == null) return
  var expanded by remember { mutableStateOf(false) }
  var asking by remember { mutableStateOf<Asking?>(null) }

  @Composable
  fun Item(text: String, next: Asking) = DropdownMenuItem(
    text = { Text(text, color = TextPrimary) },
    onClick = { expanded = false; asking = next }
  )

  Box {
    IconButton(onClick = { expanded = true }) {
      Icon(Icons.Filled.MoreVert, contentDescription = "Options for $userName's $kind", tint = tint)
    }
    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, containerColor = BackgroundLight) {
      if (mine) {
        Item("Delete $kind", Asking.Delete)
      } else {
        Item("Report $kind", Asking.Report)
        Item("Block $userName", Asking.Block)
      }
    }
  }

  val close = { asking = null }
  when (asking) {
    Asking.Report -> {
      var reason by remember { mutableStateOf<String?>(null) }
      Question("Report this $kind?", "Report", close, enabled = reason != null, onYes = {
        session.contributions.reportPost(kind, postId, reason!!)
      }) {
        Column {
          REPORT_REASONS.forEach { (id, label) ->
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .selectable(selected = reason == id, role = Role.RadioButton) { reason = id }
            ) {
              RadioButton(selected = reason == id, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = BrandBlue))
              Text(label, style = MaterialTheme.typography.bodyMedium, color = TextPrimary, modifier = Modifier.padding(start = 12.dp))
            }
          }
          Text("$userName won't know it was you.", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
      }
    }
    Asking.Block -> Question("Block $userName?", "Block", close, onYes = { session.contributions.block(userId); onBlocked() }) {
      Text(
        "You won't see their reviews or photos, and they won't be told. You can undo this in Profile, under Blocked people.",
        color = TextSecondary
      )
    }
    Asking.Delete -> Question("Delete this $kind?", "Delete", close, onYes = { onDelete?.invoke() }) {
      Text("This can't be undone.", color = TextSecondary)
    }
    null -> {}
  }
}

@Composable
private fun Question(
  title: String,
  action: String,
  onClose: () -> Unit,
  enabled: Boolean = true,
  onYes: () -> Unit,
  text: @Composable () -> Unit
) = AlertDialog(
  onDismissRequest = onClose,
  title = { Text(title, color = TextPrimary) },
  text = text,
  confirmButton = {
    TextButton(onClick = { onClose(); onYes() }, enabled = enabled) {
      Text(action, color = if (enabled) StatusRed else TextPlaceholder)
    }
  },
  dismissButton = { TextButton(onClick = onClose) { Text("Cancel", color = TextSecondary) } }
)
