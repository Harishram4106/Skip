package com.example

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.network.PlaceResponse
import com.example.ui.theme.*
import com.example.viewmodel.FavoritesStateHolder
import com.example.viewmodel.FavoritesUiState
import com.example.viewmodel.SearchStateHolder
import com.example.viewmodel.SearchUiState

private val SORTS = listOf("queue" to "Shortest wait", "near" to "Nearest", "rating" to "Top rated")

@Composable
fun SearchContent(viewModel: SearchStateHolder, onOpenPlace: (PlaceResponse) -> Unit) {
  val state by viewModel.searchState.collectAsState()
  val filters by viewModel.filters.collectAsState()
  val (query, type, openNow, sort) = filters
  val scroll = rememberLazyListState()

  LaunchedEffect(viewModel) {
    if (viewModel.searchState.value == SearchUiState.Idle) viewModel.search()
  }
  LaunchedEffect(filters) { scroll.scrollToItem(0) }

  ListPage(state = scroll) {
    item(key = "search-header") {
      SearchHeader(query) { viewModel.search(filters.copy(query = it)) }
    }
    item(key = "categories") {
      KindChips(type) { viewModel.search(filters.copy(type = it)) }
    }
    item(key = "filters") {
      FlowRow(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)
      ) {
        Chip("Open now", openNow, if (openNow) Icons.Filled.Check else Icons.Outlined.Schedule) {
          viewModel.search(filters.copy(openNow = !openNow))
        }
        SortMenu(sort) { viewModel.search(filters.copy(sort = it)) }
      }
    }

    when (val current = state) {
      is SearchUiState.Success -> {
        if (current.places.isEmpty()) item {
          val resettable = type != null || openNow
          EmptyState(
            Icons.Outlined.SearchOff, "No places match", "Try another name or change the filters.",
            action = "Clear filters".takeIf { resettable },
            onAction = { viewModel.search(filters.copy(type = null, openNow = false)) }
          )
        } else {
          item(key = "results-heading") { ResultHeading(current.total) }
          items(current.places, key = { "place-${it.placeId}" }) { place ->
            PlaceCard(place, onClick = { onOpenPlace(place) }, matchedName = place.matchedName(query))
          }
        }
        if (current.hasMore) item(key = "more-results") {
          Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
          ) {
            if (current.loadingMore) Loading() else {
              current.pageError?.let { Text(it, color = StatusRed, style = MaterialTheme.typography.bodySmall) }
              OutlinedButton(onClick = viewModel::loadMore) {
                Text(if (current.pageError != null) "Try again" else "Show more (${current.places.size} of ${current.total})")
              }
            }
          }
        }
      }
      is SearchUiState.Error -> item {
        EmptyState(Icons.Outlined.CloudOff, "Couldn't search", current.message, "Try again") { viewModel.search() }
      }
      else -> item { Loading() }
    }
  }
}

@Composable
private fun SearchHeader(query: String, onChange: (String) -> Unit) {
  val focus = LocalFocusManager.current
  Column(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).tabHeader().padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    TabHeading("Search")
    HeaderGlass(Modifier.fillMaxWidth()) {
      TextField(
        value = query,
        onValueChange = onChange,
        textStyle = MaterialTheme.typography.bodyLarge,
        placeholder = { Text("Name or kind of place", maxLines = 1) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, tint = BrandBlueDark) },
        trailingIcon = {
          if (query.isNotEmpty()) IconButton(onClick = { onChange("") }) {
            Icon(Icons.Filled.Close, contentDescription = "Clear search", tint = TextSecondary, modifier = Modifier.size(20.dp))
          }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        colors = plainFieldColors(),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
      )
    }
  }
}

@Composable
private fun ResultHeading(total: Int) {
  Row(
    Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 6.dp, bottom = 2.dp),
    verticalAlignment = Alignment.CenterVertically
  ) {
    Text("Results", style = MaterialTheme.typography.titleMedium, color = TextPrimary,
      modifier = Modifier.weight(1f).semantics { heading() })
    Text(if (total == 1) "1 match" else "$total matches", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
  }
}

@Composable
private fun Loading() = Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
  CircularProgressIndicator(color = BrandBlueDark)
}

@Composable
private fun SortMenu(selected: String, onSelect: (String) -> Unit) {
  var open by remember { mutableStateOf(false) }
  Box {
    TextButton(onClick = { open = true }) {
      Text(SORTS.first { it.first == selected }.second, style = MaterialTheme.typography.labelMedium)
      Icon(Icons.Filled.ArrowDropDown, contentDescription = "Change sort order")
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = Color.White, shape = CardShape) {
      SORTS.forEach { (id, label) ->
        DropdownMenuItem(
          text = { Text(label, color = TextPrimary) },
          trailingIcon = { if (id == selected) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = BrandBlueDark) },
          onClick = { open = false; onSelect(id) }
        )
      }
    }
  }
}

@Composable
fun SavedContent(viewModel: FavoritesStateHolder, onOpenPlace: (PlaceResponse) -> Unit, onExplore: () -> Unit) {
  val state by viewModel.favoritesState.collectAsState()
  val alerts by QuietPlaces.enabled(LocalContext.current).collectAsState(initial = false)
  var showAlerts by rememberSaveable { mutableStateOf(false) }
  val scroll = rememberLazyListState()
  LaunchedEffect(viewModel) { viewModel.loadFavorites() }

  if (showAlerts) return NotificationsPage { showAlerts = false }

  ListPage(state = scroll) {
    item(key = "saved-header") {
      SavedHeader((state as? FavoritesUiState.Success)?.places?.size, alerts) { showAlerts = true }
    }
    when (val current = state) {
      is FavoritesUiState.Success ->
        if (current.places.isEmpty()) item {
          EmptyState(Icons.Outlined.FavoriteBorder, "Nothing saved yet", "Tap the heart on a place to keep an eye on its wait here.", "Find a place", onAction = onExplore)
        } else items(current.places, key = { "place-${it.placeId}" }) { place ->
          PlaceCard(place, onClick = { onOpenPlace(place) }, onRemove = { viewModel.toggleFavorite(place) })
        }
      is FavoritesUiState.Error -> item {
        EmptyState(Icons.Outlined.CloudOff, "Couldn't load your places", current.message, "Try again") { viewModel.loadFavorites() }
      }
      else -> item { Loading() }
    }
  }
}

@Composable
private fun SavedHeader(count: Int?, alerts: Boolean, onAlerts: () -> Unit) {
  Column(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).tabHeader().padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      TabHeading("Saved")
      if (count != null && count > 0) {
        Text(if (count == 1) "1 place" else "$count places", color = HeaderText, style = MaterialTheme.typography.bodySmall)
      }
    }
    HeaderGlass(Modifier.fillMaxWidth()) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onAlerts).padding(12.dp)
      ) {
        Icon(Icons.Outlined.Notifications, contentDescription = null, tint = BrandBlueDark, modifier = Modifier.size(22.dp))
        Text("Quiet alerts", style = MaterialTheme.typography.titleSmall, color = TextPrimary, modifier = Modifier.weight(1f))
        Surface(color = if (alerts) StatusGreen.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.75f), shape = CircleShape) {
          Text(
            if (alerts) "On" else "Off", style = MaterialTheme.typography.labelMedium,
            color = if (alerts) StatusGreen else TextSecondary,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
          )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = BrandBlueDark, modifier = Modifier.size(18.dp))
      }
    }
  }
}
