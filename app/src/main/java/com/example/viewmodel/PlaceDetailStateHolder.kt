package com.example.viewmodel

import com.example.data.ApiResult
import com.example.data.SkipRepository
import com.example.network.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class PlaceDetailStateHolder internal constructor(
    private val scope: CoroutineScope,
    private val repository: SkipRepository,
    private val currentUser: StateFlow<UserResponse?>,
    private val reloadLists: () -> Unit
) {
    // ── Selected place detail / Check-in state ────────────────────────────────

    private val _selectedPlace = MutableStateFlow<PlaceResponse?>(null)
    val selectedPlace: StateFlow<PlaceResponse?> = _selectedPlace.asStateFlow()

    private val _queueState = MutableStateFlow<QueueUiState>(QueueUiState.Idle)
    val queueState: StateFlow<QueueUiState> = _queueState.asStateFlow()

    private val _predictionState = MutableStateFlow<PredictionUiState>(PredictionUiState.Idle)
    val predictionState: StateFlow<PredictionUiState> = _predictionState.asStateFlow()

    private val _bestTimeState = MutableStateFlow<BestTimeUiState>(BestTimeUiState.Idle)
    val bestTimeState: StateFlow<BestTimeUiState> = _bestTimeState.asStateFlow()

    private val _checkInState = MutableStateFlow<CheckInUiState>(CheckInUiState.Idle)
    val checkInState: StateFlow<CheckInUiState> = _checkInState.asStateFlow()

    private val _reviewsState = MutableStateFlow<ReviewsUiState>(ReviewsUiState.Idle)
    val reviewsState: StateFlow<ReviewsUiState> = _reviewsState.asStateFlow()

    private val _reportsState = MutableStateFlow<ReportsUiState>(ReportsUiState.Idle)
    val reportsState: StateFlow<ReportsUiState> = _reportsState.asStateFlow()

    private val _photosState = MutableStateFlow<PhotosUiState>(PhotosUiState.Loading)
    val photosState: StateFlow<PhotosUiState> = _photosState.asStateFlow()

    // Each section may refresh independently. Cancel reads, never a submitted write.
    private val detailReads = mutableMapOf<MutableStateFlow<*>, Job>()

    private fun cancelDetailReads() {
        detailReads.values.forEach { it.cancel() }
        detailReads.clear()
    }

    private fun <S, T> readDetail(
        placeId: String,
        state: MutableStateFlow<S>,
        loading: S,
        request: suspend () -> ApiResult<T>,
        apply: (ApiResult<T>) -> Unit
    ) {
        if (_selectedPlace.value?.placeId != placeId) return
        detailReads[state]?.cancel()
        state.value = loading
        detailReads[state] = scope.launch {
            val result = request()
            if (isActive && _selectedPlace.value?.placeId == placeId) apply(result)
        }
    }

    internal fun refreshSelectedPlace(placeId: String) {
        readDetail(placeId, _selectedPlace, _selectedPlace.value, { repository.getPlace(placeId) }) {
            if (it is ApiResult.Success) _selectedPlace.value = it.data
        }
    }

    fun selectPlace(place: PlaceResponse) {
        cancelDetailReads()
        _checkInState.value = CheckInUiState.Idle
        _selectedPlace.value = place
        loadDetails(place.placeId)
        loadReviews(place.placeId)
        loadReports(place.placeId)
        loadPhotos(place.placeId)
    }

    private fun loadReviews(placeId: String) {
        readDetail(placeId, _reviewsState, ReviewsUiState.Loading, { repository.getReviews(placeId) }) { result ->
            _reviewsState.value = when (result) {
                is ApiResult.Success -> ReviewsUiState.Success(result.data)
                is ApiResult.Error -> ReviewsUiState.Error(result.message)
                ApiResult.Loading -> ReviewsUiState.Loading
            }
        }
    }

    private fun loadReports(placeId: String) {
        readDetail(placeId, _reportsState, ReportsUiState.Loading, { repository.getReports(placeId) }) { result ->
            _reportsState.value = when (result) {
                is ApiResult.Success -> ReportsUiState.Success(result.data)
                is ApiResult.Error -> ReportsUiState.Error(result.message)
                ApiResult.Loading -> ReportsUiState.Loading
            }
        }
    }

    private fun loadPhotos(placeId: String) {
        readDetail(placeId, _photosState, PhotosUiState.Loading, { repository.getPhotos(placeId) }) { result ->
            _photosState.value = when (result) {
                is ApiResult.Success -> PhotosUiState.Success(result.data)
                is ApiResult.Error -> PhotosUiState.Error(result.message)
                ApiResult.Loading -> PhotosUiState.Loading
            }
        }
    }

    internal fun refreshCommunity() {
        val id = selectedPlace.value?.placeId ?: return
        loadReviews(id)
        loadPhotos(id)
    }

    internal fun reviewsChanged(placeId: String) {
        loadReviews(placeId)
        refreshSelectedPlace(placeId)
        reloadLists()
    }

    internal fun reportsChanged(placeId: String) {
        loadReports(placeId)
        refreshEstimates(placeId)
    }

    internal fun photosChanged(placeId: String) {
        loadPhotos(placeId)
        reloadLists()
    }

    // ── Queue / Prediction actions ─────────────────────────────────────────────

    /** Check-ins and reports move the estimate, which every one of these shows. */
    private fun refreshEstimates(placeId: String) {
        loadDetails(placeId)
        reloadLists()
    }

    private fun loadDetails(placeId: String) {
        if (_selectedPlace.value?.placeId != placeId) return
        _predictionState.value = PredictionUiState.Loading
        _bestTimeState.value = BestTimeUiState.Loading
        readDetail(placeId, _queueState, QueueUiState.Loading, { repository.getDetails(placeId) }) { result ->
            when (result) {
                is ApiResult.Success -> {
                    val details = result.data
                    _predictionState.value = PredictionUiState.Success(details.prediction)
                    _bestTimeState.value = details.bestTime?.let { BestTimeUiState.Success(it) }
                        ?: BestTimeUiState.Error("Not open in the next week")
                    applyActiveCheckIn(placeId, details.activeCheckIn)
                    _queueState.value = QueueUiState.Success(details.queue)
                }
                is ApiResult.Error -> {
                    if (result.code == 404) {
                        // Older API deployments still serve the individual endpoints.
                        loadQueueStatus(placeId)
                        loadPrediction(placeId)
                        loadBestTime(placeId)
                    } else {
                        _predictionState.value = PredictionUiState.Error(result.message)
                        _bestTimeState.value = BestTimeUiState.Error(result.message)
                        _queueState.value = QueueUiState.Error(result.message)
                    }
                    if (_checkInState.value == CheckInUiState.Idle) refreshActiveCheckIn(placeId)
                }
                ApiResult.Loading -> Unit
            }
        }
    }

    private fun loadQueueStatus(placeId: String) {
        readDetail(placeId, _queueState, QueueUiState.Loading, { repository.getQueue(placeId) }) { result ->
            _queueState.value = when (result) {
                is ApiResult.Success -> QueueUiState.Success(result.data)
                is ApiResult.Error -> QueueUiState.Error(result.message)
                ApiResult.Loading -> QueueUiState.Loading
            }
        }
    }

    private fun loadPrediction(placeId: String) {
        readDetail(placeId, _predictionState, PredictionUiState.Loading, { repository.getPrediction(placeId) }) { result ->
            _predictionState.value = when (result) {
                is ApiResult.Success -> PredictionUiState.Success(result.data)
                is ApiResult.Error -> PredictionUiState.Error(result.message)
                ApiResult.Loading -> PredictionUiState.Loading
            }
        }
    }

    private fun loadBestTime(placeId: String) {
        readDetail(placeId, _bestTimeState, BestTimeUiState.Loading, { repository.getBestTime(placeId) }) { result ->
            _bestTimeState.value = when (result) {
                is ApiResult.Success -> BestTimeUiState.Success(result.data)
                is ApiResult.Error -> BestTimeUiState.Error(result.message)
                ApiResult.Loading -> BestTimeUiState.Loading
            }
        }
    }

    private fun refreshActiveCheckIn(placeId: String) {
        readDetail(placeId, _checkInState, _checkInState.value, repository::activeCheckIn) { result ->
            if (result is ApiResult.Success) applyActiveCheckIn(placeId, result.data)
        }
    }

    private fun applyActiveCheckIn(placeId: String, active: ActiveCheckInResponse) {
        // A read started before a button press must never undo that write.
        if (_checkInState.value != CheckInUiState.Idle || !active.active || active.placeId != placeId) return
        _checkInState.value = CheckInUiState.CheckedIn(
            CheckInResponse(
                checkInId = active.checkInId.orEmpty(),
                userId = currentUser.value?.userId.orEmpty(),
                placeId = placeId,
                timestamp = active.timestamp.orEmpty(),
                status = "checked_in"
            )
        )
    }

    // ── Check-in / Check-out actions ──────────────────────────────────────────

    fun checkIn(placeId: String) {
        val userId = currentUser.value?.userId ?: run {
            _checkInState.value = CheckInUiState.Error("You must be logged in to check in")
            return
        }
        detailReads.remove(_checkInState)?.cancel()
        _checkInState.value = CheckInUiState.Loading
        scope.launch {
            val result = repository.checkIn(userId, placeId)
            if (currentUser.value?.userId != userId) return@launch
            if (_selectedPlace.value?.placeId != placeId) {
                if (result is ApiResult.Success) reloadLists()
                return@launch
            }
            when (result) {
                is ApiResult.Success -> {
                    _checkInState.value = CheckInUiState.CheckedIn(result.data)
                    refreshEstimates(placeId)
                }
                is ApiResult.Error -> _checkInState.value = CheckInUiState.Error(result.message)
                else -> {}
            }
        }
    }

    fun checkOut(placeId: String) {
        val userId = currentUser.value?.userId ?: run {
            _checkInState.value = CheckInUiState.Error("You must be logged in to check out")
            return
        }
        detailReads.remove(_checkInState)?.cancel()
        _checkInState.value = CheckInUiState.Loading
        scope.launch {
            val result = repository.checkOut(userId, placeId)
            if (currentUser.value?.userId != userId) return@launch
            if (_selectedPlace.value?.placeId != placeId) {
                if (result is ApiResult.Success) reloadLists()
                return@launch
            }
            when (result) {
                is ApiResult.Success -> {
                    _checkInState.value = CheckInUiState.CheckedOut(result.data)
                    refreshEstimates(placeId)
                }
                is ApiResult.Error -> _checkInState.value = CheckInUiState.Error(result.message)
                else -> {}
            }
        }
    }
}

sealed class QueueUiState {
    data object Idle    : QueueUiState()
    data object Loading : QueueUiState()
    data class  Success(val queue: QueueResponse)  : QueueUiState()
    data class  Error(val message: String)         : QueueUiState()
}

sealed class PredictionUiState {
    data object Idle    : PredictionUiState()
    data object Loading : PredictionUiState()
    data class  Success(val prediction: PredictionResponse) : PredictionUiState()
    data class  Error(val message: String)                  : PredictionUiState()
}

sealed class BestTimeUiState {
    data object Idle    : BestTimeUiState()
    data object Loading : BestTimeUiState()
    data class  Success(val bestTime: BestTimeResponse) : BestTimeUiState()
    data class  Error(val message: String)              : BestTimeUiState()
}

sealed class CheckInUiState {
    data object Idle    : CheckInUiState()
    data object Loading : CheckInUiState()
    data class  CheckedIn(val checkin: CheckInResponse)  : CheckInUiState()
    data class  CheckedOut(val checkin: CheckInResponse) : CheckInUiState()
    data class  Error(val message: String)               : CheckInUiState()
}

sealed class ReviewsUiState {
    data object Idle    : ReviewsUiState()
    data object Loading : ReviewsUiState()
    data class  Success(val data: PlaceReviewsResponse) : ReviewsUiState()
    data class  Error(val message: String)              : ReviewsUiState()
}

sealed class PhotosUiState {
    data object Loading : PhotosUiState()
    data class  Success(val photos: List<PhotoResponse>) : PhotosUiState()
    data class  Error(val message: String)               : PhotosUiState()
}

sealed class ReportsUiState {
    data object Idle    : ReportsUiState()
    data object Loading : ReportsUiState()
    data class  Success(val data: PlaceReportsResponse) : ReportsUiState()
    data class  Error(val message: String)              : ReportsUiState()
}
