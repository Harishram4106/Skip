package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.LinkTarget
import com.example.data.ApiResult
import com.example.data.SkipRepository
import com.example.network.PlaceResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.job

/** Activity lifecycle and incoming links survive screen and sign-in changes. */
class MainViewModel(private val repository: SkipRepository = SkipRepository()) : ViewModel() {
    val auth = AuthStateHolder(viewModelScope, repository, ::endSession)
    var session = SessionFeatures(viewModelScope, repository, auth)
        private set

    private fun endSession() {
        session.close()
        session = SessionFeatures(viewModelScope, repository, auth)
    }

    // ── Links from notifications and shared places ────────────────────────────

    private val _link = MutableStateFlow<LinkTarget?>(null)
    /** Waits here until someone is signed in and the app has opened it. */
    val link: StateFlow<LinkTarget?> = _link.asStateFlow()

    fun openLink(target: LinkTarget) {
        _link.value = target
    }

    /** The place a link points to, or null after saying why it can't be opened. */
    suspend fun loadLinked(target: LinkTarget.Place): PlaceResponse? =
        when (val result = repository.getPlace(target.id)) {
            is ApiResult.Success -> result.data
            is ApiResult.Error -> { session.showMessage(result.message); null }
            else -> null
        }

    fun linkFollowed() {
        _link.value = null
    }
}

/** The screens share one account's work. Sign-out discards all cached data and pending requests. */
class SessionFeatures internal constructor(
    parent: CoroutineScope,
    repository: SkipRepository,
    val auth: AuthStateHolder
) {
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext.job))
    private val notices = Channel<String>(Channel.BUFFERED)
    val messages = notices.receiveAsFlow()

    val home = HomeStateHolder(scope, repository, ::centerChanged)
    val search = SearchStateHolder(scope, repository, home)
    val detail = PlaceDetailStateHolder(scope, repository, auth.currentUser, ::reloadLists)
    val profile = ProfileStateHolder(scope, repository, auth, notices, detail::refreshCommunity)
    val contributions = ContributionsStateHolder(scope, repository, notices, detail, ::reloadLists)
    val favorites = FavoritesStateHolder(scope, repository, notices) { id ->
        reloadLists()
        detail.refreshSelectedPlace(id)
    }

    private fun centerChanged() {
        search.refresh()
    }

    private fun reloadLists() {
        home.loadPlaces()
        search.refresh()
        favorites.refreshIfLoaded()
    }

    internal suspend fun showMessage(message: String) = notices.send(message)

    internal fun close() {
        scope.cancel()
        notices.cancel()
    }
}
