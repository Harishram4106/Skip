package com.example.network

import okhttp3.RequestBody
import retrofit2.Response
import retrofit2.http.*

/**
 * Retrofit interface for every Skip backend endpoint.
 *
 * Base URL is set in [SkipApiClient].
 */
interface SkipApiService {

    // ── Root / Health ────────────────────────────────────────────────────────

    @GET("/")
    suspend fun getRoot(): Response<Map<String, String>>

    @GET("/health")
    suspend fun getHealth(): Response<HealthResponse>

    // ── Authentication ────────────────────────────────────────────────────────

    @POST("/signup")
    suspend fun signup(@Body request: SignupRequest): Response<AuthResponse>

    @POST("/login")
    suspend fun login(@Body request: LoginRequest): Response<AuthResponse>

    @POST("/auth/google")
    suspend fun googleSignIn(@Body request: GoogleAuthRequest): Response<AuthResponse>

    @GET("/me")
    suspend fun me(): Response<UserResponse>

    @PATCH("/me")
    suspend fun changeProfile(@Body request: ChangeProfileRequest): Response<UserResponse>

    @POST("/me/email")
    suspend fun changeEmail(@Body request: ChangeEmailRequest): Response<MessageResponse>

    @POST("/me/password")
    suspend fun changePassword(@Body request: ChangePasswordRequest): Response<AuthResponse>

    @GET("/me/stats")
    suspend fun stats(): Response<StatsResponse>

    @GET("/me/contributions")
    suspend fun contributions(): Response<ContributionsResponse>

    @DELETE("/reviews/{placeId}")
    suspend fun deleteReview(@Path("placeId") placeId: String): Response<MessageResponse>

    @DELETE("/reports/{id}")
    suspend fun deleteReport(@Path("id") id: Long): Response<MessageResponse>

    @POST("/resend-verification")
    suspend fun resendVerification(): Response<MessageResponse>

    @POST("/logout")
    suspend fun logout(
        @Header("Authorization") authorization: String?,
        @Body request: LogoutRequest
    ): Response<LogoutResponse>

    @POST("/forgot-password")
    suspend fun forgotPassword(@Body request: ForgotPasswordRequest): Response<MessageResponse>

    @POST("/forgot-username")
    suspend fun forgotUsername(@Body request: ForgotPasswordRequest): Response<MessageResponse>

    @POST("/delete-account")
    suspend fun deleteAccount(@Body request: DeleteAccountRequest): Response<MessageResponse>

    // ── Places ────────────────────────────────────────────────────────────────

    @GET("/places")
    suspend fun getPlaces(
        @Query("lat") lat: Double? = null,
        @Query("lng") lng: Double? = null,
        @Query("type") type: String? = null
    ): Response<List<PlaceResponse>>

    @GET("/places/{placeId}")
    suspend fun getPlace(@Path("placeId") placeId: String): Response<PlaceResponse>

    @GET("/places/search")
    suspend fun searchPlaces(
        @Query("q") q: String? = null,
        @Query("type") type: String? = null,
        @Query("open_now") openNow: Boolean = false,
        @Query("favorites_only") favoritesOnly: Boolean = false,
        @Query("sort") sort: String = "queue",
        @Query("offset") offset: Int = 0,
        @Query("limit") limit: Int = 20,
        @Query("lat") lat: Double? = null,
        @Query("lng") lng: Double? = null
    ): Response<PlaceSearchResponse>

    // ── Favorites ────────────────────────────────────────────────────────────

    @GET("/favorites")
    suspend fun getFavorites(): Response<List<PlaceResponse>>

    @POST("/favorites/{placeId}")
    suspend fun addFavorite(@Path("placeId") placeId: String): Response<FavoriteResponse>

    @DELETE("/favorites/{placeId}")
    suspend fun removeFavorite(@Path("placeId") placeId: String): Response<Map<String, String>>

    // ── Reviews & reports ────────────────────────────────────────────────────

    @GET("/reviews/{placeId}?limit=2")
    suspend fun getReviews(@Path("placeId") placeId: String): Response<PlaceReviewsResponse>

    @POST("/reviews/{placeId}")
    suspend fun postReview(
        @Path("placeId") placeId: String,
        @Body request: ReviewRequest
    ): Response<ReviewResponse>

    @GET("/reports/{placeId}")
    suspend fun getReports(@Path("placeId") placeId: String): Response<PlaceReportsResponse>

    @POST("/reports")
    suspend fun postReport(@Body request: ReportRequest): Response<ReportResponse>

    // ── Photos, reporting and blocking ───────────────────────────────────────

    @GET("/places/{placeId}/photos")
    suspend fun getPhotos(@Path("placeId") placeId: String): Response<List<PhotoResponse>>

    @POST("/places/{placeId}/photos")
    suspend fun addPhoto(@Path("placeId") placeId: String, @Body jpeg: RequestBody): Response<PhotoResponse>

    @DELETE("/photos/{photoId}")
    suspend fun deletePhoto(@Path("photoId") photoId: String): Response<MessageResponse>

    @POST("/content-reports")
    suspend fun reportContent(@Body request: ContentReportRequest): Response<MessageResponse>

    @GET("/blocks")
    suspend fun getBlocked(): Response<List<BlockedUser>>

    @PUT("/blocks/{userId}")
    suspend fun block(@Path("userId") userId: String): Response<MessageResponse>

    @DELETE("/blocks/{userId}")
    suspend fun unblock(@Path("userId") userId: String): Response<MessageResponse>

    // ── Queue ─────────────────────────────────────────────────────────────────

    @GET("/places/{placeId}/details")
    suspend fun getDetails(@Path("placeId") placeId: String): Response<PlaceDetailsResponse>

    @GET("/queue/{placeId}")
    suspend fun getQueue(@Path("placeId") placeId: String): Response<QueueResponse>

    // ── AI Predictions ────────────────────────────────────────────────────────

    @GET("/prediction/{placeId}")
    suspend fun getPrediction(@Path("placeId") placeId: String): Response<PredictionResponse>

    @GET("/best-time/{placeId}")
    suspend fun getBestTime(@Path("placeId") placeId: String): Response<BestTimeResponse>

    @GET("/analytics")
    suspend fun getAnalytics(): Response<Map<String, Any>>

    // ── Check-in / Check-out ──────────────────────────────────────────────────

    @POST("/checkin")
    suspend fun checkIn(@Body request: CheckInRequest): Response<CheckInResponse>

    @POST("/checkout")
    suspend fun checkOut(@Body request: CheckOutRequest): Response<CheckInResponse>

    @GET("/checkins/active")
    suspend fun activeCheckIn(): Response<ActiveCheckInResponse>

    @GET("/checkins/me")
    suspend fun myCheckIns(): Response<List<CheckInResponse>>
}
