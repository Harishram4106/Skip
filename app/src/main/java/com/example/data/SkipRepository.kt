package com.example.data

import com.example.BuildConfig
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import com.example.network.*
import com.example.network.SkipApiClient
import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import retrofit2.Response


/**
 * Repository that wraps every [SkipApiService] call and converts
 * Retrofit [Response] objects into sealed [Result] types.
 *
 * All methods are suspend functions and should be called from a coroutine
 * (e.g. inside a ViewModel using [viewModelScope]).
 */
class SkipRepository(
    private val api: SkipApiService = SkipApiClient.api
) {

    // ── Auth ──────────────────────────────────────────────────────────────────

    suspend fun signup(name: String, username: String, email: String, password: String): ApiResult<AuthResponse> =
        safeCall { api.signup(SignupRequest(name, username, email, password)) }

    suspend fun login(email: String, password: String): ApiResult<AuthResponse> =
        safeCall { api.login(LoginRequest(email, password)) }

    /** Takes the tokens explicitly because the caller drops them before this is sent. */
    suspend fun logout(accessToken: String?, refreshToken: String?): ApiResult<LogoutResponse> =
        safeCall { api.logout(accessToken?.let { "Bearer $it" }, LogoutRequest(refreshToken)) }

    suspend fun forgotPassword(email: String): ApiResult<MessageResponse> =
        safeCall { api.forgotPassword(ForgotPasswordRequest(email)) }

    suspend fun forgotUsername(email: String): ApiResult<MessageResponse> =
        safeCall { api.forgotUsername(ForgotPasswordRequest(email)) }

    suspend fun deleteAccount(proof: DeleteAccountRequest): ApiResult<MessageResponse> =
        safeCall { api.deleteAccount(proof) }

    suspend fun googleSignIn(idToken: String): ApiResult<AuthResponse> =
        safeCall { api.googleSignIn(GoogleAuthRequest(idToken)) }

    suspend fun me(): ApiResult<UserResponse> =
        safeCall { api.me() }

    suspend fun changeProfile(request: ChangeProfileRequest): ApiResult<UserResponse> =
        safeCall { api.changeProfile(request) }

    suspend fun changeEmail(request: ChangeEmailRequest): ApiResult<MessageResponse> =
        safeCall { api.changeEmail(request) }

    suspend fun changePassword(current: String, new: String): ApiResult<AuthResponse> =
        safeCall { api.changePassword(ChangePasswordRequest(current, new)) }

    suspend fun stats(): ApiResult<StatsResponse> =
        safeCall { api.stats() }

    suspend fun contributions(): ApiResult<ContributionsResponse> =
        safeCall { api.contributions() }

    suspend fun deleteReview(placeId: String): ApiResult<MessageResponse> =
        safeCall { api.deleteReview(placeId) }

    suspend fun deleteReport(id: Long): ApiResult<MessageResponse> =
        safeCall { api.deleteReport(id) }

    suspend fun resendVerification(): ApiResult<MessageResponse> =
        safeCall { api.resendVerification() }

    // ── Places ────────────────────────────────────────────────────────────────

    suspend fun getPlaces(
        lat: Double? = null, lng: Double? = null, type: String? = null
    ): ApiResult<List<PlaceResponse>> =
        safeCall { api.getPlaces(lat, lng, type) }

    suspend fun getPlace(placeId: String): ApiResult<PlaceResponse> =
        safeCall { api.getPlace(placeId) }

    suspend fun searchPlaces(
        q: String? = null,
        type: String? = null,
        openNow: Boolean = false,
        favoritesOnly: Boolean = false,
        sort: String = "queue",
        offset: Int = 0,
        limit: Int = 20,
        lat: Double? = null,
        lng: Double? = null
    ): ApiResult<PlaceSearchResponse> =
        safeCall { api.searchPlaces(q, type, openNow, favoritesOnly, sort, offset, limit, lat, lng) }

    // ── Favorites ─────────────────────────────────────────────────────────────

    suspend fun getFavorites(): ApiResult<List<PlaceResponse>> =
        safeCall { api.getFavorites() }

    suspend fun addFavorite(placeId: String): ApiResult<FavoriteResponse> =
        safeCall { api.addFavorite(placeId) }

    suspend fun removeFavorite(placeId: String): ApiResult<Map<String, String>> =
        safeCall { api.removeFavorite(placeId) }

    // ── Reviews & reports ─────────────────────────────────────────────────────

    suspend fun getReviews(placeId: String): ApiResult<PlaceReviewsResponse> =
        safeCall { api.getReviews(placeId) }

    suspend fun postReview(placeId: String, rating: Int, comment: String): ApiResult<ReviewResponse> =
        safeCall { api.postReview(placeId, ReviewRequest(rating, comment)) }

    suspend fun getReports(placeId: String): ApiResult<PlaceReportsResponse> =
        safeCall { api.getReports(placeId) }

    suspend fun postReport(placeId: String, waitMinutes: Int, peopleInLine: Int?): ApiResult<ReportResponse> =
        safeCall { api.postReport(ReportRequest(placeId, waitMinutes, peopleInLine)) }

    // ── Photos, reporting and blocking ───────────────────────────────────────

    suspend fun getPhotos(placeId: String): ApiResult<List<PhotoResponse>> =
        safeCall { api.getPhotos(placeId) }

    suspend fun addPhoto(placeId: String, jpeg: ByteArray): ApiResult<PhotoResponse> =
        safeCall { api.addPhoto(placeId, jpeg.toRequestBody("image/jpeg".toMediaType())) }

    suspend fun deletePhoto(photoId: String): ApiResult<MessageResponse> =
        safeCall { api.deletePhoto(photoId) }

    suspend fun reportContent(kind: String, id: String, reason: String): ApiResult<MessageResponse> =
        safeCall { api.reportContent(ContentReportRequest(kind, id, reason)) }

    suspend fun getBlocked(): ApiResult<List<BlockedUser>> =
        safeCall { api.getBlocked() }

    suspend fun block(userId: String): ApiResult<MessageResponse> =
        safeCall { api.block(userId) }

    suspend fun unblock(userId: String): ApiResult<MessageResponse> =
        safeCall { api.unblock(userId) }

    // ── Queue ─────────────────────────────────────────────────────────────────

    suspend fun getDetails(placeId: String): ApiResult<PlaceDetailsResponse> =
        safeCall { api.getDetails(placeId) }

    suspend fun getQueue(placeId: String): ApiResult<QueueResponse> =
        safeCall { api.getQueue(placeId) }

    // ── Predictions ───────────────────────────────────────────────────────────

    suspend fun getPrediction(placeId: String): ApiResult<PredictionResponse> =
        safeCall { api.getPrediction(placeId) }

    suspend fun getBestTime(placeId: String): ApiResult<BestTimeResponse> =
        safeCall { api.getBestTime(placeId) }

    suspend fun getAnalytics(): ApiResult<Map<String, Any>> =
        safeCall { api.getAnalytics() }

    // ── Check-in / Check-out ──────────────────────────────────────────────────

    suspend fun checkIn(userId: String, placeId: String): ApiResult<CheckInResponse> =
        safeCall { api.checkIn(CheckInRequest(userId, placeId)) }

    suspend fun checkOut(userId: String, placeId: String): ApiResult<CheckInResponse> =
        safeCall { api.checkOut(CheckOutRequest(userId, placeId)) }

    suspend fun activeCheckIn(): ApiResult<ActiveCheckInResponse> =
        safeCall { api.activeCheckIn() }

    suspend fun myCheckIns(): ApiResult<List<CheckInResponse>> =
        safeCall { api.myCheckIns() }

    // ── Health ────────────────────────────────────────────────────────────────

    suspend fun getHealth(): ApiResult<HealthResponse> =
        safeCall { api.getHealth() }

    // ── Internal helper ───────────────────────────────────────────────────────

    /**
     * Executes [block] inside a try/catch and wraps the result.
     * Converts HTTP 4xx/5xx bodies into [ApiResult.Error] messages.
     */
    private suspend fun <T> safeCall(block: suspend () -> Response<T>): ApiResult<T> {
        return try {
            val response = block()
            if (response.isSuccessful) {
                val body = response.body()
                if (body != null) {
                    ApiResult.Success(body)
                } else {
                    ApiResult.Error("Something went wrong. Please try again.")
                }
            } else {
                val errorBody = response.errorBody()?.string() ?: "Unknown error"
                // Try to extract the "detail" field from FastAPI's error format
                val detail = extractDetail(errorBody)
                ApiResult.Error(detail, response.code())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            ApiResult.Error(
                if (BuildConfig.USES_LOCAL_BACKEND) {
                    "Can't reach the test server. Check that it's running and reachable on your network."
                } else "Can't reach Skip. Check your connection, then try again."
            )
        } catch (e: Exception) {
            ApiResult.Error("Something went wrong. Please try again.")
        }
    }

    private fun extractDetail(errorBody: String): String {
        // FastAPI returns {"detail": "..."}, or {"detail": [{"msg": "..."}]} for
        // validation errors.
        return try {
            when (val detail = JSONObject(errorBody).get("detail")) {
                is JSONArray -> detail.getJSONObject(0).getString("msg")
                else -> detail.toString()
            }
        } catch (e: JSONException) {
            errorBody
        }
    }
}

/** Sealed result type used throughout the UI layer. */
sealed class ApiResult<out T> {
    data class Success<T>(val data: T) : ApiResult<T>()
    data class Error(val message: String, val code: Int? = null) : ApiResult<Nothing>()
    data object Loading : ApiResult<Nothing>()
}
