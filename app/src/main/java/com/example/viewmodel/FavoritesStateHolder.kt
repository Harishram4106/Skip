package com.example.viewmodel

import com.example.data.ApiResult
import com.example.data.SkipRepository
import com.example.network.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class FavoritesStateHolder internal constructor(
    private val scope: CoroutineScope,
    private val repository: SkipRepository,
    private val messages: SendChannel<String>,
    private val onChanged: (String) -> Unit
) {
    private val _favoritesState = MutableStateFlow<FavoritesUiState>(FavoritesUiState.Idle)
    val favoritesState: StateFlow<FavoritesUiState> = _favoritesState.asStateFlow()

    private var loadJob: Job? = null

    fun loadFavorites() {
        loadJob?.cancel()
        _favoritesState.value = FavoritesUiState.Loading
        loadJob = scope.launch {
            _favoritesState.value = when (val result = repository.getFavorites()) {
                is ApiResult.Success -> FavoritesUiState.Success(result.data)
                is ApiResult.Error -> FavoritesUiState.Error(result.message)
                ApiResult.Loading -> FavoritesUiState.Loading
            }
        }
    }

    internal fun refreshIfLoaded() {
        if (_favoritesState.value !is FavoritesUiState.Idle) loadFavorites()
    }

    fun toggleFavorite(place: PlaceResponse) {
        scope.launch {
            val result = if (place.isFavorite) repository.removeFavorite(place.placeId)
                         else repository.addFavorite(place.placeId)
            when (result) {
                is ApiResult.Success -> onChanged(place.placeId)
                is ApiResult.Error -> messages.send(result.message)
                ApiResult.Loading -> Unit
            }
        }
    }
}

sealed class FavoritesUiState {
    data object Idle    : FavoritesUiState()
    data object Loading : FavoritesUiState()
    data class  Success(val places: List<PlaceResponse>) : FavoritesUiState()
    data class  Error(val message: String)               : FavoritesUiState()
}
