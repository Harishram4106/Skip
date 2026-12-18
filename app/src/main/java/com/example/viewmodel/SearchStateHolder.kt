package com.example.viewmodel

import com.example.data.ApiResult
import com.example.data.SkipRepository
import com.example.network.PlaceResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SearchFilters(
    val query: String = "",
    val type: String? = null,
    val openNow: Boolean = false,
    val sort: String = "queue"
)

sealed class SearchUiState {
    data object Idle : SearchUiState()
    data object Loading : SearchUiState()
    data class Error(val message: String) : SearchUiState()
    data class Success(
        val places: List<PlaceResponse>,
        val total: Int,
        val nextOffset: Int,
        val loadingMore: Boolean = false,
        val pageError: String? = null
    ) : SearchUiState() {
        val hasMore get() = nextOffset < total
    }
}

/** Own the filters and the pages together so re-entering Search keeps the same results. */
class SearchStateHolder internal constructor(
    private val scope: CoroutineScope,
    private val repository: SkipRepository,
    private val home: HomeStateHolder
) {
    private val _filters = MutableStateFlow(SearchFilters())
    val filters = _filters.asStateFlow()
    private val _state = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
    val searchState = _state.asStateFlow()
    private var job: Job? = null

    fun search(filters: SearchFilters = _filters.value) {
        val typing = _filters.value.query != filters.query
        _filters.value = filters
        requestPage(debounce = typing)
    }

    internal fun refresh() {
        if (_state.value != SearchUiState.Idle) search()
    }

    fun loadMore() {
        val page = _state.value as? SearchUiState.Success ?: return
        if (page.hasMore && !page.loadingMore) requestPage(page)
    }

    private fun requestPage(previous: SearchUiState.Success? = null, debounce: Boolean = false) {
        job?.cancel()
        val params = _filters.value
        val center = home.searchCenter
        val offset = previous?.nextOffset ?: 0
        _state.value = previous?.copy(loadingMore = true, pageError = null) ?: SearchUiState.Loading
        job = scope.launch {
            if (debounce) delay(250)
            val result = repository.searchPlaces(
                q = params.query.trim().ifEmpty { null },
                type = params.type,
                openNow = params.openNow,
                sort = params.sort,
                offset = offset,
                limit = 20,
                lat = center?.latitude,
                lng = center?.longitude
            )
            if (!isActive) return@launch
            _state.value = when (result) {
                is ApiResult.Success -> {
                    val page = result.data
                    // Live waits can reorder hits between requests. Advance by rows consumed,
                    // even if we have already shown one of those places.
                    val places = (previous?.places.orEmpty() + home.fromHere(page.items)).distinctBy { it.placeId }
                    val next = if (page.items.isEmpty()) page.total else offset + page.items.size
                    SearchUiState.Success(places, page.total, next)
                }
                is ApiResult.Error -> previous?.copy(pageError = result.message)
                    ?: SearchUiState.Error(result.message)
                ApiResult.Loading -> return@launch
            }
        }
    }
}
