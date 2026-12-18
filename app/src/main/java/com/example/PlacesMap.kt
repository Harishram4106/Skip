package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.createBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.Coordinates
import com.example.network.PlaceResponse
import com.example.ui.theme.*
import kotlin.math.hypot
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.*
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

// The map on Home, drawn by MapLibre. Its look is in assets/map-style.json: a light style
// with few layers, because every layer is drawn again on every frame.

private val LEVELS = mapOf("Low" to StatusGreen, "Moderate" to StatusOrange, "High" to StatusRed)

/** The places as GeoJSON. Closed ones have no label, so they stay plain dots. */
fun placesGeoJson(places: List<PlaceResponse>): String = JSONObject()
  .put("type", "FeatureCollection")
  .put("features", JSONArray(places.map {
    point(
      Coordinates(it.latitude, it.longitude),
      JSONObject()
        .put("id", it.placeId)
        .put("wait", it.estimatedWait)
        .put("level", if (it.isOpen) it.crowdLevel else "Closed")
        .put("label", if (it.isOpen) "${it.estimatedWait} min\n${it.waitSource()}" else "")
    )
  }))
  .toString()

private fun point(at: Coordinates, properties: JSONObject = JSONObject()) = JSONObject()
  .put("type", "Feature")
  .put("properties", properties)
  .put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray(listOf(at.longitude, at.latitude))))

/** A coloured pill for a wait to sit in. */
private fun pill(color: Int, density: Float): Bitmap {
  val width = 88 * density
  val height = 40 * density
  val edge = 1.5f * density
  return createBitmap(width.toInt(), height.toInt()).also {
    val canvas = Canvas(it)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = android.graphics.Color.WHITE
    canvas.drawRoundRect(0f, 0f, width, height, height / 2, height / 2, paint)
    paint.color = color
    canvas.drawRoundRect(edge, edge, width - edge, height - edge, height / 2, height / 2, paint)
  }
}

private fun Style.addPlaces(density: Float) {
  addSource(GeoJsonSource("places"))
  addSource(GeoJsonSource("me"))
  LEVELS.forEach { (level, color) -> addImage(level, pill(color.toArgb(), density)) }

  val isOpen = neq(get("level"), literal("Closed"))
  addLayer(
    CircleLayer("closed", "places").withFilter(not(isOpen)).withProperties(
      circleRadius(4f), circleColor("#9AA8BD"), circleStrokeWidth(1.5f), circleStrokeColor("#FFFFFF")
    )
  )
  addLayer(
    CircleLayer("open", "places").withFilter(isOpen).withProperties(
      circleRadius(6f), circleStrokeWidth(2f), circleStrokeColor("#FFFFFF"),
      circleColor(
        match(
          get("level"), color(StatusRed.toArgb()),
          stop("Low", color(StatusGreen.toArgb())), stop("Moderate", color(StatusOrange.toArgb()))
        )
      )
    )
  )
  // Where pills would overlap only the shortest wait shows; the rest stay dots until there is room.
  addLayer(
    SymbolLayer("waits", "places").withFilter(isOpen).withProperties(
      iconImage(get("level")), iconOffset(arrayOf(0f, -27f)),
      textField(get("label")), textFont(arrayOf("Noto Sans Bold")), textSize(11f), textColor("#FFFFFF"),
      textOffset(arrayOf(0f, -2.45f)), symbolSortKey(get("wait"))
    )
  )
  // On top, so you can always find yourself.
  addLayer(
    CircleLayer("me", "me").withProperties(
      circleRadius(8f), circleColor(BrandBlue.toArgb()), circleStrokeWidth(3f), circleStrokeColor("#FFFFFF")
    )
  )
}

/**
 * [covered] is how much of the top is under the app's own controls; places are kept clear of it.
 * [onMoved] gets the middle of the visible part whenever a person, not the app, moves the map.
 */
@Composable
fun PlacesMap(
  places: List<PlaceResponse>,
  center: Coordinates?,
  me: Coordinates?,
  covered: Dp,
  onOpenPlace: (PlaceResponse) -> Unit,
  onMoved: (Coordinates) -> Unit,
  modifier: Modifier = Modifier
) {
  val context = LocalContext.current
  val density = LocalDensity.current
  val currentPlaces by rememberUpdatedState(places)
  val openPlace by rememberUpdatedState(onOpenPlace)
  val moved by rememberUpdatedState(onMoved)
  val top by rememberUpdatedState(with(density) { covered.roundToPx() })
  var ready by remember { mutableStateOf<Pair<MapLibreMap, Style>?>(null) }

  val view = remember {
    createMapView(context).apply {
      getMapAsync { map ->
        var byHand = false
        map.addOnCameraMoveStartedListener { byHand = it == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE }
        map.addOnCameraIdleListener {
          if (byHand) {
            val middle = map.projection.fromScreenLocation(PointF(width / 2f, (top + height) / 2f))
            moved(Coordinates(middle.latitude, middle.longitude))
          }
          byHand = false
        }
        map.addOnMapClickListener { at ->
          // A finger covers about 44dp, so accept a near miss and take the closest place.
          val tap = map.projection.toScreenLocation(at)
          val reach = 22 * density.density
          val id = map.queryRenderedFeatures(
            RectF(tap.x - reach, tap.y - reach, tap.x + reach, tap.y + reach), "waits", "open", "closed"
          ).minByOrNull {
            val place = it.geometry() as org.maplibre.geojson.Point
            val spot = map.projection.toScreenLocation(LatLng(place.latitude(), place.longitude()))
            hypot(spot.x - tap.x, spot.y - tap.y)
          }?.getStringProperty("id")
          currentPlaces.find { it.placeId == id }?.let(openPlace)
          id != null
        }
        map.setStyle(Style.Builder().fromUri("asset://map-style.json")) { style ->
          style.addPlaces(density.density)
          ready = map to style
        }
      }
    }
  }

  val lifecycle = LocalLifecycleOwner.current.lifecycle
  DisposableEffect(lifecycle, view) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_START -> view.onStart()
        Lifecycle.Event.ON_RESUME -> view.onResume()
        Lifecycle.Event.ON_PAUSE -> view.onPause()
        Lifecycle.Event.ON_STOP -> view.onStop()
        else -> {}
      }
    }
    lifecycle.addObserver(observer)
    onDispose {
      lifecycle.removeObserver(observer)
      if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onPause()
      if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStop()
      view.onDestroy()
    }
  }

  LaunchedEffect(ready, places) {
    ready?.second?.getSourceAs<GeoJsonSource>("places")?.setGeoJson(placesGeoJson(places))
  }
  LaunchedEffect(ready, me) {
    val features = JSONArray(listOfNotNull(me?.let { point(it) }))
    ready?.second?.getSourceAs<GeoJsonSource>("me")
      ?.setGeoJson(JSONObject().put("type", "FeatureCollection").put("features", features).toString())
  }

  // Frames the places each time the list changes: at once the first time, then gliding.
  var framed by remember { mutableStateOf(false) }
  LaunchedEffect(ready, places.map { it.placeId }.toSet(), center) {
    val map = ready?.first ?: return@LaunchedEffect
    val edge = with(density) { 36.dp.roundToPx() }
    val camera = if (places.size > 1) {
      val bounds = LatLngBounds.Builder().includes(places.map { LatLng(it.latitude, it.longitude) }).build()
      // The wait bubble sits above the pin, so leave room for its label as well.
      val labelClearance = with(density) { 26.dp.roundToPx() }
      val topPadding = (top + edge + labelClearance).coerceAtMost((view.height - edge * 2).coerceAtLeast(edge))
      map.getCameraForLatLngBounds(bounds, intArrayOf(edge, topPadding, edge, edge))
    } else {
      center?.let { CameraPosition.Builder().target(LatLng(it.latitude, it.longitude)).zoom(13.0).build() }
    } ?: return@LaunchedEffect
    val update = CameraUpdateFactory.newCameraPosition(camera)
    if (framed) map.animateCamera(update, 500) else map.moveCamera(update)
    framed = true
  }

  AndroidView(factory = { view }, modifier = modifier.semantics { contentDescription = "Map of places and their waits" })
}

private fun createMapView(context: Context): MapView {
  MapLibre.getInstance(context)
  val options = MapLibreMapOptions.createFromAttributes(context)
    .attributionEnabled(false).logoEnabled(false) // Home shows the credits itself
    .compassEnabled(false).rotateGesturesEnabled(false).tiltGesturesEnabled(false)
    .foregroundLoadColor(WashBase.toArgb())
    .camera(CameraPosition.Builder().target(LatLng(30.0, -30.0)).zoom(1.0).build())
  return MapView(context, options).apply { onCreate(null) }
}
