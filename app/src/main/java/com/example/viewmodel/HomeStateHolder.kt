package com.example.viewmodel

import com.example.data.ApiResult
import com.example.data.Coordinates
import com.example.data.SkipRepository
import com.example.network.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class HomeStateHolder internal constructor(
    private val scope: CoroutineScope,
    private val repository: SkipRepository,
    private val onCenterChanged: () -> Unit
) {
    // ── Device location (optional - the app works fine without it) ────────────

    private val _coordinates = MutableStateFlow<Coordinates?>(null)
    val coordinates: StateFlow<Coordinates?> = _coordinates.asStateFlow()

    /** An area picked instead of the device's own location, and what to call it. */
    private val _area = MutableStateFlow<Area?>(null)
    val area: StateFlow<Area?> = _area.asStateFlow()

    /** Where to look for places: the picked area, else the device. */
    internal val searchCenter: Coordinates?
        get() = _area.value?.center ?: _coordinates.value?.approximate()

    /** Says a location is on its way, so people aren't asked to type an area meanwhile. */
    fun awaitCoordinates() {
        if (searchCenter == null) _placesState.value = PlacesUiState.Locating
    }

    /** Records the device location; null means permission was denied or there is no fix. */
    fun setCoordinates(coords: Coordinates?) {
        _coordinates.value = coords
        reloadLists()
    }

    /** Looks around [area] instead of the device; null goes back to the device. */
    fun setArea(area: Area?) {
        _area.value = area
        reloadLists()
    }

    private fun reloadLists() {
        loadPlaces()
        onCenterChanged()
    }

    /**
     * The server measures from the search centre, which is approximate or somewhere else
     * entirely. Only the phone knows the real distance.
     */
    internal fun fromHere(places: List<PlaceResponse>): List<PlaceResponse> {
        val here = _coordinates.value
        return places.map { it.copy(distanceKm = here?.distanceKmTo(it.latitude, it.longitude)) }
    }

    // ── Places state ──────────────────────────────────────────────────────────

    private val _placesState = MutableStateFlow<PlacesUiState>(PlacesUiState.Idle)
    val placesState: StateFlow<PlacesUiState> = _placesState.asStateFlow()

    // ── Places actions ────────────────────────────────────────────────────────

    /** Backend place type the Home tab is limited to, or null for all. */
    private val _placeType = MutableStateFlow<String?>(null)
    val placeType: StateFlow<String?> = _placeType.asStateFlow()

    fun setPlaceType(type: String?) {
        _placeType.value = type
        loadPlaces()
    }

    private var placesJob: Job? = null

    fun loadPlaces() {
        // A slow answer for the previous area must not replace a newer one.
        placesJob?.cancel()
        val center = searchCenter
        if (center == null) {
            _placesState.value = PlacesUiState.NeedsArea
            return
        }
        _placesState.value = PlacesUiState.Loading
        placesJob = scope.launch {
            when (val result = repository.getPlaces(center.latitude, center.longitude, _placeType.value)) {
                is ApiResult.Success -> _placesState.value = PlacesUiState.Success(fromHere(result.data), center)
                is ApiResult.Error   -> _placesState.value = PlacesUiState.Error(result.message)
                else -> {}
            }
        }
    }
}

data class Area(val name: String, val center: Coordinates)

sealed class PlacesUiState {
    data object Idle    : PlacesUiState()
    data object Loading : PlacesUiState()
    /** Waiting for the phone to work out where it is. */
    data object Locating : PlacesUiState()
    /** No location and no area picked, so there is nowhere to look. */
    data object NeedsArea : PlacesUiState()
    data class  Success(val places: List<PlaceResponse>, val center: Coordinates) : PlacesUiState()
    data class  Error(val message: String)               : PlacesUiState()
}
