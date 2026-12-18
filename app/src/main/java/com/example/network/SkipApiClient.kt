package com.example.network

import com.example.BuildConfig
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit

/**
 * Singleton Retrofit client for the Skip backend.
 *
 * The server address is set at build time: `-PskipApiUrl=https://...`. Release builds
 * require it; debug builds default to the emulator's alias for this machine.
 */
object SkipApiClient {

    /** Short-lived access token. Set after login/signup, cleared on logout. */
    @Volatile
    var authToken: String? = null

    /** Long-lived refresh token, used to silently mint a new access token. */
    @Volatile
    var refreshToken: String? = null

    /** Invoked whenever the session gets a new pair, so it can be persisted. */
    @Volatile
    var onTokensRefreshed: ((accessToken: String, refreshToken: String) -> Unit)? = null

    /** Invoked when refreshing fails and the user genuinely has to sign in again. */
    @Volatile
    var onAuthFailure: (() -> Unit)? = null

    /** Free hosting sleeps when idle; the first request then waits about a minute. */
    private const val WAKE_UP_SECONDS = 90L

    private val NO_RENEWAL = setOf("/logout", "/login", "/delete-account")

    private val refreshLock = Any()

    // Never BODY or HEADERS: those write passwords and tokens to logcat.
    private val loggingInterceptor = HttpLoggingInterceptor().apply {
        level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC else HttpLoggingInterceptor.Level.NONE
    }

    private val authInterceptor = Interceptor { chain ->
        val token = authToken
        // A call that sets its own header (logout) keeps it.
        val request = if (token != null && chain.request().header("Authorization") == null) {
            chain.request().newBuilder().addHeader("Authorization", "Bearer $token").build()
        } else {
            chain.request()
        }
        chain.proceed(request)
    }

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    /**
     * Bare client for the refresh call only.
     *
     * Deliberately has no authenticator or auth interceptor: refreshing must not
     * be able to recurse back into [tokenAuthenticator] and loop.
     */
    private val refreshService: TokenRefreshService by lazy {
        Retrofit.Builder()
            .baseUrl(BuildConfig.API_BASE_URL)
            .client(OkHttpClient.Builder().readTimeout(WAKE_UP_SECONDS, TimeUnit.SECONDS).build())
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(TokenRefreshService::class.java)
    }

    /**
     * On a 401, exchanges the refresh token for a new access token and retries once.
     * Only a 401 from the refresh call means the session is genuinely dead; then
     * [onAuthFailure] fires and the UI can send the user back to the login screen.
     * Anything else (rate limit, server error, no network) leaves the session alone.
     */
    private val tokenAuthenticator = Authenticator { _: Route?, response: Response ->
        if (responseCount(response) > 1) return@Authenticator null // already retried once
        // Logout carries a token that is being discarded, and for the other two a 401
        // means a wrong password. None of them should renew the session or end it.
        if (response.request.url.encodedPath in NO_RENEWAL) return@Authenticator null

        val failedToken = response.request.header("Authorization")?.removePrefix("Bearer ")

        synchronized(refreshLock) {
            // Another thread may have already refreshed while this one waited.
            val current = authToken
            if (current != null && current != failedToken) {
                return@Authenticator retryWith(response.request, current)
            }

            val currentRefresh = refreshToken
            if (currentRefresh == null) {
                onAuthFailure?.invoke()
                return@Authenticator null
            }

            val refreshed = try {
                refreshService.refresh(RefreshRequest(currentRefresh)).execute()
            } catch (e: Exception) {
                // Network failure - don't destroy the session over a flaky connection.
                return@Authenticator null
            }

            // Signed out (or in as someone else) while the refresh was in flight.
            if (refreshToken != currentRefresh) return@Authenticator null

            if (refreshed.code() == 401) {
                authToken = null
                refreshToken = null
                onAuthFailure?.invoke()
                return@Authenticator null
            }

            val body = refreshed.body() ?: return@Authenticator null

            replaceTokens(body.token, body.refreshToken)
            return@Authenticator retryWith(response.request, body.token)
        }
    }

    /** Swaps in a new pair for the same session, and has it saved. */
    fun replaceTokens(access: String, refresh: String) {
        authToken = access
        refreshToken = refresh
        onTokensRefreshed?.invoke(access, refresh)
    }

    private fun retryWith(request: Request, token: String): Request =
        request.newBuilder().header("Authorization", "Bearer $token").build()

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }

    private val okHttpClient = OkHttpClient.Builder()
        .addInterceptor(authInterceptor)
        .addInterceptor(loggingInterceptor)
        .authenticator(tokenAuthenticator)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(WAKE_UP_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val retrofit: Retrofit = Retrofit.Builder()
        .baseUrl(BuildConfig.API_BASE_URL)
        .client(okHttpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()

    /** Singleton API service instance. */
    val api: SkipApiService by lazy {
        retrofit.create(SkipApiService::class.java)
    }

    fun clearTokens() {
        authToken = null
        refreshToken = null
    }
}
