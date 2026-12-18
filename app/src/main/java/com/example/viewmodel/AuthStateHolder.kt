package com.example.viewmodel

import com.example.data.ApiResult
import com.example.data.SkipRepository
import com.example.network.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AuthStateHolder internal constructor(
    private val scope: CoroutineScope,
    private val repository: SkipRepository,
    private val onSignedOut: () -> Unit
) {
    private val _authState = MutableStateFlow<AuthUiState>(AuthUiState.Idle)
    val authState: StateFlow<AuthUiState> = _authState.asStateFlow()

    /** Currently signed-in user (populated after login/signup). */
    private val _currentUser = MutableStateFlow<UserResponse?>(null)
    val currentUser: StateFlow<UserResponse?> = _currentUser.asStateFlow()

    /** Set when the session expired and could not be refreshed - the UI must re-auth. */
    private val _sessionExpired = MutableStateFlow(false)
    val sessionExpired: StateFlow<Boolean> = _sessionExpired.asStateFlow()

    // ── Auth actions ──────────────────────────────────────────────────────────

    fun signup(name: String, username: String, email: String, password: String) {
        if (name.isBlank()) { _authState.value = AuthUiState.Error("Name is required"); return }
        if (username.isBlank()) { _authState.value = AuthUiState.Error("Choose a username"); return }
        if (email.isBlank() || !email.contains("@")) { _authState.value = AuthUiState.Error("Enter a valid email"); return }
        if (password.length < 6) { _authState.value = AuthUiState.Error("Password must be at least 6 characters"); return }

        authenticate { repository.signup(name.trim(), username.trim(), email.trim().lowercase(), password) }
    }

    /** [login] is an email or a username. */
    fun login(login: String, password: String) {
        if (login.isBlank()) { _authState.value = AuthUiState.Error("Email or username is required"); return }
        if (password.isBlank()) { _authState.value = AuthUiState.Error("Password is required"); return }

        authenticate { repository.login(login.trim(), password) }
    }

    /** [requestToken] shows Google's picker; it returns null if the person backs out. */
    fun signInWithGoogle(requestToken: suspend () -> ApiResult<String>?) = authenticate {
        when (val token = requestToken()) {
            is ApiResult.Success -> repository.googleSignIn(token.data)
            is ApiResult.Error -> token
            else -> null
        }
    }

    private fun authenticate(request: suspend () -> ApiResult<AuthResponse>?) {
        if (_authState.value is AuthUiState.Loading) return
        _authState.value = AuthUiState.Loading
        scope.launch {
            when (val result = request()) {
                is ApiResult.Success -> {
                    applyTokens(result.data.token, result.data.refreshToken)
                    _currentUser.value = result.data.user
                    _authState.value = AuthUiState.Success(result.data)
                }
                is ApiResult.Error -> _authState.value = AuthUiState.Error(result.message)
                else -> _authState.value = AuthUiState.Idle
            }
        }
    }

    fun resetAuthState() {
        _authState.value = AuthUiState.Idle
    }

    // ── Forgotten password or username ────────────────────────────────────────────────────────

    private val _passwordResetState = MutableStateFlow<PasswordResetUiState>(PasswordResetUiState.Idle)
    val passwordResetState: StateFlow<PasswordResetUiState> = _passwordResetState.asStateFlow()

    /** [login] is an email or a username. */
    fun requestPasswordReset(login: String) {
        if (login.isBlank()) {
            _passwordResetState.value = PasswordResetUiState.Error("Enter your email or username")
            return
        }
        sendReminder { repository.forgotPassword(login.trim()) }
    }

    fun requestUsername(email: String) {
        if (!email.contains("@")) {
            _passwordResetState.value = PasswordResetUiState.Error("Enter a valid email")
            return
        }
        sendReminder { repository.forgotUsername(email.trim()) }
    }

    private fun sendReminder(request: suspend () -> ApiResult<MessageResponse>) {
        _passwordResetState.value = PasswordResetUiState.Loading
        scope.launch {
            _passwordResetState.value = when (val r = request()) {
                is ApiResult.Success -> PasswordResetUiState.LinkSent(r.data.message)
                is ApiResult.Error   -> PasswordResetUiState.Error(r.message)
                else -> PasswordResetUiState.Idle
            }
        }
    }

    fun resetPasswordFlowState() {
        _passwordResetState.value = PasswordResetUiState.Idle
    }

    private fun applyTokens(accessToken: String, refresh: String) {
        SkipApiClient.authToken = accessToken
        SkipApiClient.refreshToken = refresh
        _sessionExpired.value = false
    }

    /** Restores a session persisted by [com.example.data.SessionStore] on app launch. */
    fun restoreSession(token: String, refresh: String, user: UserResponse) {
        applyTokens(token, refresh)
        _currentUser.value = user
    }

    /**
     * Called when the refresh token itself is dead. Clears local state so the UI
     * drops to Login instead of showing a signed-in shell whose every call 401s.
     *
     * Ignored when nobody is signed in: a wrong password on the login screen is a
     * 401 too, as is a request still in flight at logout.
     */
    fun onSessionExpired() {
        if (_currentUser.value == null) return
        clearSession()
        _sessionExpired.value = true
    }

    fun acknowledgeSessionExpired() {
        _sessionExpired.value = false
    }

    fun logout() {
        // Best-effort server-side revocation of both tokens before dropping them.
        val access = SkipApiClient.authToken
        val refresh = SkipApiClient.refreshToken
        scope.launch { repository.logout(access, refresh) }
        clearSession()
    }

    internal fun clearSession() {
        _currentUser.value = null
        SkipApiClient.clearTokens()
        _authState.value = AuthUiState.Idle

        _passwordResetState.value = PasswordResetUiState.Idle
        onSignedOut()
    }

    internal fun updateUser(user: UserResponse) {
        if (user.userId == _currentUser.value?.userId) _currentUser.value = user
    }
}

sealed class AuthUiState {
    data object Idle    : AuthUiState()
    data object Loading : AuthUiState()
    data class  Success(val data: AuthResponse) : AuthUiState()
    data class  Error(val message: String)      : AuthUiState()
}

sealed class PasswordResetUiState {
    data object Idle    : PasswordResetUiState()
    data object Loading : PasswordResetUiState()
    data class  LinkSent(val message: String) : PasswordResetUiState()
    data class  Error(val message: String)    : PasswordResetUiState()
}
