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

class ProfileStateHolder internal constructor(
    private val scope: CoroutineScope,
    private val repository: SkipRepository,
    private val auth: AuthStateHolder,
    private val messages: SendChannel<String>,
    private val onUsernameChanged: () -> Unit
) {
    val currentUser = auth.currentUser

    /** Picks up changes made elsewhere, such as the email being confirmed in a browser. */
    fun refreshUser() {
        scope.launch {
            val result = repository.me()
            if (result is ApiResult.Success) auth.updateUser(result.data)
        }
    }

    fun resendVerification() {
        scope.launch {
            when (val result = repository.resendVerification()) {
                is ApiResult.Success -> messages.send(result.data.message)
                is ApiResult.Error -> messages.send(result.message)
                else -> {}
            }
        }
    }

    // ── Personal info ─────────────────────────────────────────────────────────

    private val _accountState = MutableStateFlow<AccountUiState>(AccountUiState.Idle)
    val accountState: StateFlow<AccountUiState> = _accountState.asStateFlow()

    fun resetAccountState() {
        _accountState.value = AccountUiState.Idle
    }

    fun changeName(name: String) {
        if (name.isBlank()) { _accountState.value = AccountUiState.Error("Name is required"); return }
        changeAccount({ repository.changeProfile(ChangeProfileRequest(name = name.trim())) }) { user ->
            auth.updateUser(user)
            "Name saved."
        }
    }

    fun changeUsername(username: String) {
        if (username.isBlank()) { _accountState.value = AccountUiState.Error("Choose a username"); return }
        changeAccount({ repository.changeProfile(ChangeProfileRequest(username = username.trim())) }) { user ->
            auth.updateUser(user)
            onUsernameChanged()
            "You're now ${user.username}, on your older posts too."
        }
    }

    fun changePassword(current: String, new: String) {
        if (new.length < 6) {
            _accountState.value = AccountUiState.Error("Password must be at least 6 characters")
            return
        }
        changeAccount({ repository.changePassword(current, new) }) { session ->
            // Every old token just stopped working, including this phone's saved ones.
            SkipApiClient.replaceTokens(session.token, session.refreshToken)
            auth.updateUser(session.user)
            "Password changed. Your other devices have been signed out."
        }
    }

    fun changeEmail(newEmail: String, password: String) =
        changeAccount({ repository.changeEmail(ChangeEmailRequest(newEmail.trim(), password)) }) { it.message }

    /** For people without a password. See [AuthStateHolder.signInWithGoogle] for [requestToken]. */
    fun changeEmailWithGoogle(newEmail: String, requestToken: suspend () -> ApiResult<String>?) =
        changeAccount({
            when (val token = requestToken()) {
                is ApiResult.Success ->
                    repository.changeEmail(ChangeEmailRequest(newEmail.trim(), idToken = token.data))
                is ApiResult.Error -> token
                else -> null
            }
        }) { it.message }

    private fun <T> changeAccount(request: suspend () -> ApiResult<T>?, onSuccess: (T) -> String) {
        _accountState.value = AccountUiState.Loading
        scope.launch {
            _accountState.value = when (val result = request()) {
                is ApiResult.Success -> AccountUiState.Done(onSuccess(result.data))
                is ApiResult.Error -> AccountUiState.Error(result.message)
                else -> AccountUiState.Idle
            }
        }
    }

    /** Lets someone who has only used Google set a password, through their inbox. */
    fun emailPasswordLink() {
        val email = currentUser.value?.email ?: return
        scope.launch {
            when (val result = repository.forgotPassword(email)) {
                is ApiResult.Success -> messages.send("Check your inbox for a link to set a password.")
                is ApiResult.Error -> messages.send(result.message)
                else -> {}
            }
        }
    }

    // ── Account deletion ──────────────────────────────────────────────────────

    private val _deletionState = MutableStateFlow<DeletionUiState>(DeletionUiState.Idle)
    val deletionState: StateFlow<DeletionUiState> = _deletionState.asStateFlow()

    /** Asks for proof again, so a borrowed phone can't erase an account. */
    fun deleteAccount(password: String) {
        val email = currentUser.value?.email ?: return
        if (password.isBlank()) {
            _deletionState.value = DeletionUiState.Error("Enter your password")
            return
        }
        delete("That password isn't right") { ApiResult.Success(DeleteAccountRequest(email, password)) }
    }

    /** For people without a password. See [AuthStateHolder.signInWithGoogle] for [requestToken]. */
    fun deleteAccountWithGoogle(requestToken: suspend () -> ApiResult<String>?) =
        delete("Choose the Google account you use for Skip") {
            when (val token = requestToken()) {
                is ApiResult.Success -> ApiResult.Success(DeleteAccountRequest(idToken = token.data))
                is ApiResult.Error -> token
                else -> null
            }
        }

    private fun delete(refused: String, getProof: suspend () -> ApiResult<DeleteAccountRequest>?) {
        _deletionState.value = DeletionUiState.Loading
        scope.launch {
            val result = when (val proof = getProof()) {
                is ApiResult.Success -> repository.deleteAccount(proof.data)
                is ApiResult.Error -> proof
                else -> null
            }
            _deletionState.value = when {
                result !is ApiResult.Error -> DeletionUiState.Idle
                result.code == 401 -> DeletionUiState.Error(refused)
                else -> DeletionUiState.Error(result.message)
            }
            if (result is ApiResult.Success) auth.clearSession()
        }
    }

    fun resetDeletionState() {
        _deletionState.value = DeletionUiState.Idle
    }

    // ── Check-in history ──────────────────────────────────────────────────────

    private val _historyState = MutableStateFlow<HistoryUiState>(HistoryUiState.Idle)
    val historyState: StateFlow<HistoryUiState> = _historyState.asStateFlow()

    fun loadHistory() {
        _historyState.value = HistoryUiState.Loading
        scope.launch {
            when (val result = repository.myCheckIns()) {
                is ApiResult.Success -> _historyState.value = HistoryUiState.Success(result.data)
                is ApiResult.Error   -> _historyState.value = HistoryUiState.Error(result.message)
                else -> {}
            }
        }
    }

    private val _stats = MutableStateFlow<ProfileStatsUiState>(ProfileStatsUiState.Loading)
    val stats: StateFlow<ProfileStatsUiState> = _stats.asStateFlow()

    /** Keep the last figures visible during a refresh. */
    fun loadStats() {
        if (_stats.value == ProfileStatsUiState.Error) _stats.value = ProfileStatsUiState.Loading
        scope.launch {
            when (val result = repository.stats()) {
                is ApiResult.Success -> _stats.value = ProfileStatsUiState.Success(result.data)
                is ApiResult.Error -> if (_stats.value !is ProfileStatsUiState.Success) {
                    _stats.value = ProfileStatsUiState.Error
                }
                ApiResult.Loading -> Unit
            }
        }
    }
}

sealed interface ProfileStatsUiState {
    data object Loading : ProfileStatsUiState
    data class Success(val stats: StatsResponse) : ProfileStatsUiState
    data object Error : ProfileStatsUiState
}

sealed class HistoryUiState {
    data object Idle    : HistoryUiState()
    data object Loading : HistoryUiState()
    data class  Success(val checkins: List<CheckInResponse>) : HistoryUiState()
    data class  Error(val message: String)                   : HistoryUiState()
}

sealed class AccountUiState {
    data object Idle    : AccountUiState()
    data object Loading : AccountUiState()
    data class  Done(val message: String)  : AccountUiState()
    data class  Error(val message: String) : AccountUiState()
}

sealed class DeletionUiState {
    data object Idle    : DeletionUiState()
    data object Loading : DeletionUiState()
    data class  Error(val message: String) : DeletionUiState()
}
