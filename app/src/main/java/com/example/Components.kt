package com.example

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.net.toUri
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import coil.compose.AsyncImage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import android.os.Build
import android.view.WindowManager
import kotlinx.coroutines.delay
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import com.example.viewmodel.*
import com.example.network.*
import com.example.ui.theme.*

// Shared widgets: pages, chips, dialogs, press-animated buttons and the bouncing-click modifier.

/** The room the tab bar takes up. Pages scroll beneath it, so each leaves this much clear. */
val LocalBars = compositionLocalOf { PaddingValues() }

/** A tab or page that scrolls as a whole. */
@Composable
fun Page(
    scrollState: androidx.compose.foundation.ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit
) = Column(
    modifier = Modifier
        .fillMaxSize()
        .statusBarsPadding()
        .verticalScroll(scrollState)
        .padding(LocalBars.current)
        .padding(horizontal = 20.dp),
    content = content
)

@Composable
fun PageTitle(text: String, modifier: Modifier = Modifier) = Text(
    text, style = MaterialTheme.typography.headlineMedium, color = TextPrimary,
    modifier = modifier.padding(top = 12.dp, bottom = 12.dp).semantics { heading() }
)

/** Headers scroll with the list so results still fit above the keyboard and at larger text sizes. */
@Composable
fun ListPage(state: LazyListState = rememberLazyListState(), list: LazyListScope.() -> Unit) = LazyColumn(
    state = state,
    modifier = Modifier.fillMaxSize().statusBarsPadding(),
    verticalArrangement = Arrangement.spacedBy(8.dp),
    contentPadding = PaddingValues(top = 12.dp, bottom = LocalBars.current.calculateBottomPadding()),
    content = list
)

@Composable
fun TabHeading(text: String) = Text(
    text, style = MaterialTheme.typography.headlineSmall, color = Color.White,
    modifier = Modifier.semantics { heading() }
)

/** For labels with no room to grow: they follow the phone's text size, but only up to [max]. */
@Composable
fun LimitTextSize(max: Float, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(max)), content = content)
}

/** One of a row of choices. */
@Composable
fun Chip(text: String, selected: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    val color = if (selected) Color.White else TextPrimary
    Surface(
        color = if (selected) BrandBlueDark else Color.White.copy(alpha = 0.94f),
        shape = CircleShape,
        border = if (selected) null else BorderStroke(1.dp, Hairline),
        modifier = Modifier.semantics { this.selected = selected }.bouncingClickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.heightIn(min = 40.dp).padding(horizontal = 14.dp)
        ) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(17.dp), tint = if (selected) color else BrandBlueDark)
            Text(text, style = MaterialTheme.typography.labelMedium, color = color)
        }
    }
}

/** The kinds of place Skip knows, in the order people look for them. */
enum class Kind(val type: String, val label: String, val icon: ImageVector) {
    Restaurant("restaurant", "Restaurants", Icons.Outlined.Restaurant),
    Cafe("cafe", "Cafes", Icons.Outlined.LocalCafe),
    Hospital("hospital", "Hospitals", Icons.Outlined.LocalHospital),
    Bank("bank", "Banks", Icons.Outlined.AccountBalance),
    Government("government", "Government", Icons.Outlined.Gavel),
    Mall("mall", "Malls", Icons.Outlined.LocalMall)
}

@Composable
fun KindChips(selected: String?, onSelect: (String?) -> Unit) = LazyRow(
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    contentPadding = PaddingValues(horizontal = 20.dp)
) {
    item { Chip("All", selected == null) { onSelect(null) } }
    items(Kind.entries) { Chip(it.label, selected == it.type, it.icon) { onSelect(it.type) } }
}

@Composable
fun KindIcon(type: String, modifier: Modifier = Modifier) = Surface(color = BlueTint, shape = RoundedCornerShape(14.dp), modifier = modifier.size(46.dp)) {
    Box(contentAlignment = Alignment.Center) {
        Icon(
            Kind.entries.find { it.type == type }?.icon ?: Icons.Outlined.Place,
            contentDescription = type, tint = BrandBlueDark, modifier = Modifier.size(22.dp)
        )
    }
}

/** A place in a list. [onRemove] adds a heart that takes it out of Saved. */
@Composable
fun PlaceCard(
    place: PlaceResponse, onClick: () -> Unit, onRemove: (() -> Unit)? = null, matchedName: String? = null
) = Surface(
    onClick = onClick,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
    color = Color.White, shape = CardShape, border = BorderStroke(1.dp, Hairline)
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.padding(12.dp)
    ) {
        if (place.photoUrl != null) {
            AsyncImage(
                model = photoAddress(place.photoUrl), contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(ChipBackground)
            )
        } else KindIcon(place.type)
        Column(modifier = Modifier.weight(1f)) {
            Text(matchedName ?: place.name, style = MaterialTheme.typography.titleMedium, color = TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (matchedName != null) Text(place.name, style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(placeLine(place), style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (place.isOpen) Text(
                place.waitSourceDetail(), style = MaterialTheme.typography.labelSmall,
                color = if ((place.recentReportCount ?: 0) > 0) BrandBlueDark else TextSecondary
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            if (onRemove != null) {
                IconButton(onClick = onRemove) {
                    Icon(Icons.Filled.Favorite, contentDescription = "Remove ${place.name} from Saved", tint = BrandBlueDark, modifier = Modifier.size(22.dp))
                }
            }
            val wait = waitLabel(place)
            Surface(
                modifier = Modifier.widthIn(max = 84.dp).clearAndSetSemantics { contentDescription = wait },
                shape = RoundedCornerShape(12.dp),
                color = waitColor(place).copy(alpha = 0.10f)
            ) {
                Text(
                    if (place.isOpen) "${place.estimatedWait} min" else wait,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelMedium, color = waitColor(place), textAlign = TextAlign.Center
                )
            }
        }
    }
}

/** What a list shows instead of nothing: what's going on, and what to do about it. */
@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, action: String? = null, extra: @Composable () -> Unit = {}, onAction: () -> Unit = {}) = Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 28.dp)
) {
    Surface(color = BlueTint, shape = CircleShape, modifier = Modifier.size(60.dp)) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null, tint = BrandBlueDark, modifier = Modifier.size(28.dp)) }
    }
    Text(title, style = MaterialTheme.typography.titleMedium, color = TextPrimary, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 14.dp))
    Text(text, style = MaterialTheme.typography.bodyMedium, color = TextSecondary, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
    if (action != null) {
        Button(onClick = onAction, modifier = Modifier.padding(top = 16.dp)) { Text(action) }
    }
    extra()
}

/** Material's dialog, over a blurred page on phones that can do that. */
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null
) = androidx.compose.material3.AlertDialog(
    onDismissRequest = onDismissRequest,
    confirmButton = confirmButton,
    dismissButton = dismissButton,
    title = {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        LaunchedEffect(window) {
            if (window == null || Build.VERSION.SDK_INT < 31) return@LaunchedEffect
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply { blurBehindRadius = 60 }
            // The blur sets the dialog apart, so it needs less dimming. Battery saver can turn blur off.
            if (window.windowManager.isCrossWindowBlurEnabled) window.setDimAmount(0.3f)
        }
        title()
    },
    text = text,
    shape = RoundedCornerShape(28.dp),
    containerColor = Color.White.copy(alpha = 0.94f)
)

@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: androidx.compose.ui.graphics.Shape = ButtonDefaults.shape,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    elevation: ButtonElevation? = ButtonDefaults.buttonElevation(),
    border: androidx.compose.foundation.BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: androidx.compose.foundation.interaction.MutableInteractionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
    content: @Composable RowScope.() -> Unit
) {
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(targetValue = if (isPressed) 0.95f else 1f, animationSpec = tween(150), label = "")
    androidx.compose.material3.Button(
        onClick = onClick,
        modifier = modifier.graphicsLayer { scaleX = scale; scaleY = scale },
        enabled = enabled,
        shape = shape,
        colors = colors,
        elevation = elevation,
        border = border,
        contentPadding = contentPadding,
        interactionSource = interactionSource,
        content = content
    )
}

@Composable
fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: androidx.compose.ui.graphics.Shape = ButtonDefaults.outlinedShape,
    colors: ButtonColors = ButtonDefaults.outlinedButtonColors(),
    elevation: ButtonElevation? = null,
    border: androidx.compose.foundation.BorderStroke? = ButtonDefaults.outlinedButtonBorder(enabled),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: androidx.compose.foundation.interaction.MutableInteractionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
    content: @Composable RowScope.() -> Unit
) {
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(targetValue = if (isPressed) 0.95f else 1f, animationSpec = tween(150), label = "")
    androidx.compose.material3.OutlinedButton(
        onClick = onClick,
        modifier = modifier.graphicsLayer { scaleX = scale; scaleY = scale },
        enabled = enabled,
        shape = shape,
        colors = colors,
        elevation = elevation,
        border = border,
        contentPadding = contentPadding,
        interactionSource = interactionSource,
        content = content
    )
}

@Composable
fun IconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
    interactionSource: androidx.compose.foundation.interaction.MutableInteractionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
    content: @Composable () -> Unit
) {
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(targetValue = if (isPressed) 0.85f else 1f, animationSpec = tween(150), label = "")
    androidx.compose.material3.IconButton(
        onClick = onClick,
        modifier = modifier.graphicsLayer { scaleX = scale; scaleY = scale },
        enabled = enabled,
        colors = colors,
        interactionSource = interactionSource,
        content = content
    )
}

fun Modifier.bouncingClickable(
    enabled: Boolean = true,
    onClick: () -> Unit
) = composed {
    val interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.95f else 1f,
        animationSpec = tween(durationMillis = 150),
        label = "scale"
    )

    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            interactionSource = interactionSource,
            indication = androidx.compose.foundation.LocalIndication.current,
            enabled = enabled,
            onClick = onClick
        )
}

/** Shown beside a spinner: explains a long first load instead of looking frozen. */
@Composable
fun SlowServerHint(modifier: Modifier = Modifier) {
    var isSlow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(6_000)
        isSlow = true
    }
    if (isSlow) {
        Text(
            if (BuildConfig.USES_LOCAL_BACKEND) "Connecting to the local test server…"
            else "Waiting for the server. This can take a minute.",
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
            modifier = modifier
        )
    }
}

/** A field with no box of its own, for putting inside something that has one. */
@Composable
fun plainFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
    cursorColor = BrandBlueDark
)

/** Opens one of the backend's web pages, such as "privacy", in the browser. */
fun openPage(context: Context, page: String) = openLink(context, BuildConfig.API_BASE_URL + page)

fun openLink(context: Context, address: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, address.toUri()))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "No browser installed", Toast.LENGTH_SHORT).show()
    }
}

/** Offers the place, and its wait right now, to whichever app the person picks. */
fun sharePlace(context: Context, place: PlaceResponse) {
    val wait = if (place.isOpen) "about ${place.estimatedWait} min wait · ${place.waitSourceDetail()}" else waitLabel(place)
    val link = BuildConfig.API_BASE_URL + "place/" + Uri.encode(place.placeId)
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, "${place.name}: $wait\n$link")
    context.startActivity(Intent.createChooser(send, null))
}
