package com.example.viewmodel

import com.example.data.ApiResult
import com.example.data.SkipRepository
import com.example.network.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class ContributionsStateHolder internal constructor(
    private val scope: CoroutineScope,
    private val repository: SkipRepository,
    private val messages: SendChannel<String>,
    private val detail: PlaceDetailStateHolder,
    private val reloadLists: () -> Unit
) {
    // ── My contributions ──────────────────────────────────────────────────────

    private val _contributionsState = MutableStateFlow<ContributionsUiState>(ContributionsUiState.Loading)
    val contributionsState: StateFlow<ContributionsUiState> = _contributionsState.asStateFlow()

    /** Keeps showing the old list while a newer one loads. */
    fun loadContributions() {
        scope.launch {
            when (val result = repository.contributions()) {
                is ApiResult.Success -> _contributionsState.value = ContributionsUiState.Success(result.data)
                is ApiResult.Error -> _contributionsState.value = ContributionsUiState.Error(result.message)
                else -> {}
            }
        }
    }

    fun submitReview(placeId: String, rating: Int, comment: String) {
        scope.launch {
            when (val result = repository.postReview(placeId, rating, comment)) {
                is ApiResult.Success -> {
                    reviewsChanged(placeId)
                }
                is ApiResult.Error -> messages.send(result.message)
                else -> {}
            }
        }
    }

    fun deleteReview(placeId: String) {
        scope.launch {
            when (val result = repository.deleteReview(placeId)) {
                is ApiResult.Success -> reviewsChanged(placeId)
                is ApiResult.Error -> messages.send(result.message)
                else -> {}
            }
        }
    }

    /** Reviews also feed the place's rating, and can be changed from My contributions. */
    private fun reviewsChanged(placeId: String) {
        if (_contributionsState.value is ContributionsUiState.Success) loadContributions()
        detail.reviewsChanged(placeId)
    }

    fun deleteReport(report: ReportResponse) {
        scope.launch {
            when (val result = repository.deleteReport(report.id)) {
                is ApiResult.Success -> {
                    loadContributions()
                    detail.reportsChanged(report.placeId)
                }
                is ApiResult.Error -> messages.send(result.message)
                else -> {}
            }
        }
    }

    fun submitReport(placeId: String, waitMinutes: Int, peopleInLine: Int?) {
        scope.launch {
            when (val result = repository.postReport(placeId, waitMinutes, peopleInLine)) {
                is ApiResult.Success -> {
                    detail.reportsChanged(placeId)
                }
                is ApiResult.Error -> messages.send(result.message)
                else -> {}
            }
        }
    }

    private val _uploadingPhoto = MutableStateFlow(false)
    val uploadingPhoto: StateFlow<Boolean> = _uploadingPhoto.asStateFlow()

    /** [read] prepares the picked photo, and gives null if it can't be opened. */
    fun addPhoto(placeId: String, read: suspend () -> ByteArray?) {
        if (_uploadingPhoto.value) return
        _uploadingPhoto.value = true
        scope.launch {
            val jpeg = read()
            val result = jpeg?.let { repository.addPhoto(placeId, it) }
            _uploadingPhoto.value = false
            when (result) {
                null -> messages.send("That photo couldn't be opened")
                is ApiResult.Success -> photosChanged(placeId)
                is ApiResult.Error -> messages.send(result.message)
                else -> {}
            }
        }
    }

    fun deletePhoto(photo: PhotoResponse) {
        scope.launch {
            when (val result = repository.deletePhoto(photo.photoId)) {
                is ApiResult.Success -> photosChanged(photo.placeId)
                is ApiResult.Error -> messages.send(result.message)
                else -> {}
            }
        }
    }

    private fun photosChanged(placeId: String) {
        if (_contributionsState.value is ContributionsUiState.Success) loadContributions()
        detail.photosChanged(placeId)
    }

    // ── Reporting and blocking ────────────────────────────────────────────────

    private val _blocked = MutableStateFlow<List<BlockedUser>?>(null)
    /** Null until loaded. */
    val blocked: StateFlow<List<BlockedUser>?> = _blocked.asStateFlow()

    fun reportPost(kind: String, id: String, reason: String) {
        scope.launch {
            when (val result = repository.reportContent(kind, id, reason)) {
                is ApiResult.Success -> messages.send(result.data.message)
                is ApiResult.Error -> messages.send(result.message)
                else -> {}
            }
        }
    }

    fun loadBlocked() {
        scope.launch {
            when (val result = repository.getBlocked()) {
                is ApiResult.Success -> _blocked.value = result.data
                is ApiResult.Error -> messages.send(result.message)
                else -> {}
            }
        }
    }

    fun block(userId: String) = changeBlock { repository.block(userId) }

    fun unblock(userId: String) = changeBlock { repository.unblock(userId) }

    private fun changeBlock(request: suspend () -> ApiResult<MessageResponse>) {
        scope.launch {
            when (val result = request()) {
                is ApiResult.Success -> {
                    messages.send(result.data.message)
                    loadBlocked()
                    reloadLists()
                    detail.refreshCommunity()
                }
                is ApiResult.Error -> messages.send(result.message)
                else -> {}
            }
        }
    }
}

sealed class ContributionsUiState {
    data object Loading : ContributionsUiState()
    data class  Success(val data: ContributionsResponse) : ContributionsUiState()
    data class  Error(val message: String)               : ContributionsUiState()
}
