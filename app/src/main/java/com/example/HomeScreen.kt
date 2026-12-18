package com.example

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import com.example.viewmodel.*
import com.example.network.*
import com.example.data.Coordinates
import com.example.data.LocationProvider
import android.widget.Toast
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ui.theme.*
import kotlinx.coroutines.launch

// Signed-in shell (tabs) and the Home tab.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(viewModel: MainViewModel) {
  val session = viewModel.session
  val scope = rememberCoroutineScope()
  val context = LocalContext.current
  var selectedTab by remember { mutableStateOf(Tab.Home) }
  var profilePage by remember { mutableStateOf<ProfilePage?>(null) }
  var placeOpen by rememberSaveable { mutableStateOf(false) }

  // Ask once on entry. Whatever the answer, places still load - a denial just
  // means no distances, so the result is fed in either way.
  val locationPermission = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestMultiplePermissions()
  ) { granted ->
    if (granted.values.any { it }) {
      // Permission arrives asynchronously; fetch the fix on the granted path.
      session.home.awaitCoordinates()
      scope.launch {
        session.home.setCoordinates(LocationProvider.current(context))
      }
    } else {
      session.home.setCoordinates(null)
    }
  }

  LaunchedEffect(Unit) {
    session.messages.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
  }

  val coordinates by session.home.coordinates.collectAsState()
  val lifecycleOwner = LocalLifecycleOwner.current

  LaunchedEffect(Unit) {
    if (LocationProvider.hasPermission(context)) {
      session.home.awaitCoordinates()
      session.home.setCoordinates(LocationProvider.current(context))
    } else {
      session.home.loadPlaces()
      locationPermission.launch(
        arrayOf(
          android.Manifest.permission.ACCESS_COARSE_LOCATION,
          android.Manifest.permission.ACCESS_FINE_LOCATION
        )
      )
    }
  }

  // A first fix often isn't ready at cold start. Retry on each resume until we
  // have one, so distances appear as soon as the device locates itself instead
  // of staying blank until the app is restarted.
  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME &&
        coordinates == null &&
        LocationProvider.hasPermission(context)
      ) {
        scope.launch {
          LocationProvider.current(context)?.let { session.home.setCoordinates(it) }
        }
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  BackHandler(enabled = selectedTab != Tab.Home) { selectedTab = Tab.Home }

  val openPlace: (PlaceResponse) -> Unit = {
    session.detail.selectPlace(it)
    placeOpen = true
  }

  val link by viewModel.link.collectAsState()
  LaunchedEffect(link) {
    when (val target = link) {
      is LinkTarget.Place -> viewModel.loadLinked(target)?.let(openPlace)
      LinkTarget.SavedPlaces -> {
        placeOpen = false
        selectedTab = Tab.Saved
      }
      null -> return@LaunchedEffect
    }
    viewModel.linkFollowed() // last: changing the link cancels this effect
  }

  // Each page is pictured separately, or two would fight over one picture while they cross-fade.
  val homeBackdrop = rememberBackdrop()
  var pageBackdrop by remember { mutableStateOf<Backdrop?>(null) }
  val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

  CompositionLocalProvider(LocalBars provides PaddingValues(bottom = bottomInset + TAB_BAR_HEIGHT + 24.dp)) {
    Box(modifier = Modifier.fillMaxSize()) {
      // Home stays put beneath the other tabs, so its map never has to load again.
      val covered = selectedTab != Tab.Home || placeOpen
      Box(modifier = if (covered) Modifier.clearAndSetSemantics { } else Modifier) {
        HomeContent(session.home, homeBackdrop, openPlace)
      }

      AnimatedContent(
        targetState = selectedTab,
        transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
        label = "tab"
      ) { tab ->
        if (tab != Tab.Home) {
          val backdrop = rememberBackdrop()
          LaunchedEffect(backdrop) { pageBackdrop = backdrop }
          Box(modifier = Modifier.fillMaxSize().backdrop(backdrop).wash().pointerInput(Unit) { }) {
            when (tab) {
              Tab.Search -> SearchContent(session.search, openPlace)
              Tab.Saved -> SavedContent(session.favorites, openPlace) { selectedTab = Tab.Home }
              else -> ProfileContent(session, profilePage) { profilePage = it }
            }
          }
        }
      }

      TabBar(
        selected = selectedTab,
        backdrop = pageBackdrop.takeIf { selectedTab != Tab.Home } ?: homeBackdrop,
        onSelect = { selectedTab = it; profilePage = null },
        modifier = Modifier.align(Alignment.BottomCenter)
      )

      AnimatedVisibility(
        visible = placeOpen,
        enter = slideInHorizontally(tween(260)) { it / 4 } + fadeIn(tween(200)),
        exit = slideOutHorizontally(tween(200)) { it / 4 } + fadeOut(tween(160))
      ) {
        BackHandler { placeOpen = false }
        PlacePage(session) { placeOpen = false }
      }
    }
  }
}

enum class Tab(val label: String, val icon: ImageVector, val selectedIcon: ImageVector) {
  Home("Nearby", Icons.Outlined.Map, Icons.Filled.Map),
  Search("Search", Icons.Outlined.Search, Icons.Filled.Search),
  Saved("Saved", Icons.Outlined.FavoriteBorder, Icons.Filled.Favorite),
  Profile("Profile", Icons.Outlined.PersonOutline, Icons.Filled.Person)
}

private val TAB_BAR_HEIGHT = 64.dp

@Composable
private fun TabBar(selected: Tab, backdrop: Backdrop, onSelect: (Tab) -> Unit, modifier: Modifier) {
  // Content fades away beneath the bar instead of colliding with its edges.
  Box(
    modifier = modifier
      .fillMaxWidth()
      .background(Brush.verticalGradient(0f to Color.White.copy(alpha = 0f), 0.55f to Color.White.copy(alpha = 0.9f), 1f to Color.White))
      .navigationBarsPadding()
      .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp)
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .frosted(backdrop, RoundedCornerShape(24.dp))
        .pointerInput(Unit) { }
        .selectableGroup()
    ) {
      Tab.entries.forEach { tab ->
        val isSelected = tab == selected
        val color by animateColorAsState(if (isSelected) BrandBlueDark else TextSecondary, label = "tab")
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.Center,
          modifier = Modifier
            .weight(1f)
            .heightIn(min = TAB_BAR_HEIGHT)
            .selectable(isSelected, role = Role.Tab, interactionSource = null, indication = null) { onSelect(tab) }
        ) {
          Icon(if (isSelected) tab.selectedIcon else tab.icon, contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
          // Four labels share one row, so they stop growing before they would be cut off.
          LimitTextSize(1.5f) {
            Text(tab.label, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1, modifier = Modifier.padding(top = 3.dp))
          }
        }
      }
    }
  }
}

/** Where Skip has places so far, for people who open it somewhere else. */
private val CITIES = listOf(
  Area("T. Nagar, Chennai", Coordinates(13.0418, 80.2341)),
  Area("Times Square, New York", Coordinates(40.758, -73.9855))
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeContent(viewModel: HomeStateHolder, backdrop: Backdrop, onOpenPlace: (PlaceResponse) -> Unit) {
  val state by viewModel.placesState.collectAsState()
  val placeType by viewModel.placeType.collectAsState()
  val coordinates by viewModel.coordinates.collectAsState()
  val area by viewModel.area.collectAsState()

  // Keep the last results on the map while the next ones load.
  var shown by remember { mutableStateOf<PlacesUiState.Success?>(null) }
  (state as? PlacesUiState.Success)?.let { shown = it }
  var movedTo by remember(state) { mutableStateOf<Coordinates?>(null) }

  val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
  var controlsHeight by remember { mutableIntStateOf(0) }
  val controls = with(LocalDensity.current) { controlsHeight.toDp() }
  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val height = maxHeight
    val peek = height * 0.48f
    val sheet = rememberBottomSheetScaffoldState()
    BottomSheetScaffold(
      scaffoldState = sheet,
      sheetPeekHeight = peek,
      sheetShape = SheetShape,
      sheetContainerColor = WashBase,
      sheetShadowElevation = 12.dp,
      sheetMaxWidth = Dp.Unspecified,
      sheetDragHandle = null,
      containerColor = WashBase,
      sheetContent = {
        Column(modifier = Modifier.fillMaxWidth().height(maxOf(peek, height - top - 72.dp)).backdrop(backdrop).wash()) {
          PlacesSheet(viewModel, state, area, placeType != null, onOpenPlace)
        }
      }
    ) {
      // The map stops just under the sheet, so it has less to draw.
      Box(modifier = Modifier.fillMaxWidth().height(height - peek + 24.dp)) {
        PlacesMap(
          places = shown?.places.orEmpty(),
          center = shown?.center ?: coordinates,
          me = coordinates,
          covered = controls,
          onOpenPlace = onOpenPlace,
          onMoved = { movedTo = it },
          modifier = Modifier.fillMaxSize()
        )
        Box(modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 28.dp)) { LimitTextSize(1.3f) { MapCredits() } }
      }
    }

    // The actual header height keeps pins clear of the controls, including at larger text sizes.
    Column(Modifier.onSizeChanged { controlsHeight = it.height }.padding(top = top)) {
      AnimatedVisibility(visible = sheet.bottomSheetState.targetValue != SheetValue.Expanded, enter = fadeIn(), exit = fadeOut()) {
        Column(
          modifier = Modifier.fillMaxWidth(),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp)
              .tabHeader().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            TabHeading("Nearby")
            AreaField(area = area, hasLocation = coordinates != null, onPick = { viewModel.setArea(it) })
          }
          KindChips(placeType) { viewModel.setPlaceType(it) }
          movedTo?.let { here ->
            FloatingGlass(shape = CircleShape, color = BrandBlueDark) {
              Text(
                  "Search this area", style = MaterialTheme.typography.labelMedium, color = Color.White,
                modifier = Modifier.clickable { viewModel.setArea(Area("Map area", here)) }.padding(horizontal = 18.dp, vertical = 12.dp)
              )
            }
          }
        }
      }
    }
  }
}

/** The list that pulls up over the map. */
@Composable
private fun PlacesSheet(viewModel: HomeStateHolder, state: PlacesUiState, area: Area?, filtered: Boolean, onOpenPlace: (PlaceResponse) -> Unit) {
  val places = remember(state) {
    (state as? PlacesUiState.Success)?.places?.sortedWith(compareBy({ !it.isOpen }, { it.estimatedWait }, { it.distanceKm })).orEmpty()
  }
  Box(
    modifier = Modifier.fillMaxWidth().padding(top = 10.dp).semantics { contentDescription = "Pull up for the whole list" },
    contentAlignment = Alignment.Center
  ) { Box(modifier = Modifier.size(36.dp, 4.dp).background(Color(0xFFCBD5E3), CircleShape)) }
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 6.dp)
  ) {
    Text(
      if (area == null) "Shortest waits nearby" else "Shortest waits here",
      style = MaterialTheme.typography.titleLarge, color = TextPrimary,
      modifier = Modifier.weight(1f).semantics { heading() }
    )
    if (places.isNotEmpty()) {
      val openCount = places.count { it.isOpen }
      Surface(
        shape = CircleShape,
        color = if (openCount > 0) StatusGreen.copy(alpha = 0.10f) else Color.White,
        modifier = Modifier.padding(start = 8.dp)
      ) {
        Text("$openCount open", style = MaterialTheme.typography.labelMedium,
          color = if (openCount > 0) StatusGreen else TextSecondary,
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
      }
    }
  }
  val cities = @Composable {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp).horizontalScroll(rememberScrollState())) {
      CITIES.forEach { city -> Button(onClick = { viewModel.setArea(city) }) { Text(city.name.substringAfterLast(", ")) } }
    }
  }
  when {
    state is PlacesUiState.Success && places.isEmpty() && filtered ->
      EmptyState(Icons.Outlined.SearchOff, "None of these nearby", "Try another kind of place, or move the map.", "Show everything") { viewModel.setPlaceType(null) }
    state is PlacesUiState.Success && places.isEmpty() ->
      EmptyState(Icons.Outlined.Explore, "Skip isn't here yet", "It covers Chennai and New York so far. Have a look around:", extra = cities)
    state is PlacesUiState.Success -> LazyColumn(
      contentPadding = PaddingValues(top = 4.dp, bottom = LocalBars.current.calculateBottomPadding()),
      verticalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.fillMaxSize()
    ) {
      items(places, key = { it.placeId }) { PlaceCard(it, onClick = { onOpenPlace(it) }) }
    }
    state is PlacesUiState.NeedsArea ->
      EmptyState(Icons.Outlined.LocationOn, "Where are you headed?", "Enter an area above, or look around a city Skip covers:", extra = cities)
    state is PlacesUiState.Error ->
      EmptyState(Icons.Outlined.CloudOff, "Couldn't load places", state.message, "Try again") { viewModel.loadPlaces() }
    else -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(32.dp)) {
      CircularProgressIndicator(color = BrandBlueDark)
      if (state is PlacesUiState.Locating) {
        Text("Finding where you are", style = MaterialTheme.typography.bodyMedium, color = TextSecondary, modifier = Modifier.padding(top = 12.dp))
      } else SlowServerHint(Modifier.padding(top = 12.dp))
    }
  }
}

/** The map data's licences ask for this to be visible. */
@Composable
private fun MapCredits() {
  val context = LocalContext.current
  Text(
    "OpenFreeMap \u00a9 OpenMapTiles \u00a9 OpenStreetMap",
    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, lineHeight = 14.sp), color = TextSecondary,
    modifier = Modifier
      .background(Color.White.copy(alpha = 0.8f), RoundedCornerShape(6.dp))
      .clickable { openLink(context, "https://www.openstreetmap.org/copyright") }
      .padding(horizontal = 6.dp, vertical = 2.dp)
  )
}

/** Where to look: an area typed in, or the device's own location. */
@Composable
private fun AreaField(area: Area?, hasLocation: Boolean, onPick: (Area?) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var text by remember(area) { mutableStateOf(area?.name.orEmpty()) }
  var searching by remember { mutableStateOf(false) }

  val focus = LocalFocusManager.current

  fun submit() {
    val query = text.trim()
    if (query.isEmpty() || searching) return
    searching = true
    scope.launch {
      val found = LocationProvider.find(context, query)
      searching = false
      if (found != null) onPick(Area(query, found))
      else Toast.makeText(context, "Couldn't find \"$query\"", Toast.LENGTH_SHORT).show()
    }
  }

  HeaderGlass(Modifier.fillMaxWidth()) {
    TextField(
      value = text,
      onValueChange = { text = it },
      textStyle = MaterialTheme.typography.bodyLarge,
      placeholder = {
        Text(
          if (hasLocation) "Near you. Try another area" else "City, neighborhood or address",
          style = MaterialTheme.typography.bodyLarge, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
      },
      leadingIcon = {
        Icon(Icons.Outlined.LocationOn, contentDescription = null, tint = BrandBlueDark)
      },
      trailingIcon = {
        when {
          searching -> CircularProgressIndicator(color = BrandBlueDark, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
          area != null -> IconButton(onClick = { onPick(null) }) {
            if (hasLocation) Icon(Icons.Outlined.MyLocation, contentDescription = "Use my location", tint = BrandBlueDark)
            else Icon(Icons.Filled.Close, contentDescription = "Clear area", tint = TextSecondary)
          }
        }
      },
      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
      keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); submit() }),
      colors = plainFieldColors(),
      singleLine = true,
      modifier = Modifier.fillMaxWidth()
    )
  }
}
