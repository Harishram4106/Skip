package com.example.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

// ─── Request bodies ────────────────────────────────────────────────────────

@JsonClass(generateAdapter = true)
data class SignupRequest(
    val name: String,
    val username: String,
    val email: String,
    val password: String
)

@JsonClass(generateAdapter = true)
data class LoginRequest(
    /** Or a username. */
    val email: String,
    val password: String
)

@JsonClass(generateAdapter = true)
data class CheckInRequest(
    val userId: String,
    val placeId: String
)

@JsonClass(generateAdapter = true)
data class CheckOutRequest(
    val userId: String,
    val placeId: String
)

// ─── Response bodies ───────────────────────────────────────────────────────

@JsonClass(generateAdapter = true)
data class UserResponse(
    val userId: String,
    val name: String,
    val email: String,
    val createdAt: String,
    /** What other people see. Blank until refreshed if the session was saved without one. */
    val username: String = "",
    // Not saved with the session, so until the server is asked, assume nothing is needed.
    /** Reviews and reports are refused until the emailed link has been opened. */
    val mustConfirmEmail: Boolean = false,
    /** False for people who have only used Google. */
    val hasPassword: Boolean = true
)

@JsonClass(generateAdapter = true)
data class GoogleAuthRequest(
    val idToken: String
)

/** Proof it's really them: an email and password, or a fresh Google token. */
@JsonClass(generateAdapter = true)
data class DeleteAccountRequest(
    val email: String = "",
    val password: String = "",
    val idToken: String? = null
)

@JsonClass(generateAdapter = true)
data class AuthResponse(
    val message: String,
    val user: UserResponse,
    val token: String,
    val refreshToken: String
)

@JsonClass(generateAdapter = true)
data class RefreshRequest(
    val refreshToken: String
)

@JsonClass(generateAdapter = true)
data class RefreshResponse(
    val token: String,
    val refreshToken: String
)

@JsonClass(generateAdapter = true)
data class LogoutRequest(
    val refreshToken: String?
)

@JsonClass(generateAdapter = true)
data class ForgotPasswordRequest(
    val email: String
)


@JsonClass(generateAdapter = true)
data class MessageResponse(
    val message: String
)

@JsonClass(generateAdapter = true)
data class LogoutResponse(
    val message: String
)

@JsonClass(generateAdapter = true)
data class ActiveCheckInResponse(
    val active: Boolean,
    val placeId: String? = null,
    val checkInId: String? = null,
    val timestamp: String? = null
)

@JsonClass(generateAdapter = true)
data class PlaceResponse(
    val placeId: String,
    val name: String,
    val type: String,
    val latitude: Double,
    val longitude: Double,
    val address: String,
    /** People checked in through Skip - not everyone in line. */
    val currentQueue: Int,
    val estimatedWait: Int,
    val crowdLevel: String,
    val phone: String? = null,
    /** OpenStreetMap syntax, e.g. "Mo-Fr 09:00-17:00". */
    val openingHours: String? = null,
    /** When false, [isOpen] assumes the usual hours for this kind of place. */
    val hoursListed: Boolean = true,
    val rating: Double = 0.0,
    val reviewCount: Int = 0,
    val isOpen: Boolean = true,
    val isFavorite: Boolean = false,
    val distanceKm: Double? = null,
    val photoUrl: String? = null,
    val timezone: String? = null,
    val alternateNames: List<String> = emptyList(),
    /** Typical daytime average, supplied for saved places when available. */
    val usualWait: Int? = null,
    val estimatedAt: String? = null,
    val recentReportCount: Int? = null,
    val latestReportAt: String? = null
)

@JsonClass(generateAdapter = true)
data class PlaceSearchResponse(
    val items: List<PlaceResponse>,
    val total: Int,
    val offset: Int,
    val limit: Int
)

@JsonClass(generateAdapter = true)
data class FavoriteResponse(
    val placeId: String,
    val createdAt: String
)

// ─── Reviews ───────────────────────────────────────────────────────────────

@JsonClass(generateAdapter = true)
data class ReviewRequest(
    val rating: Int,
    val comment: String = ""
)

@JsonClass(generateAdapter = true)
data class ReviewResponse(
    val reviewId: String,
    val placeId: String,
    val placeName: String,
    val userId: String,
    val userName: String,
    val rating: Int,
    val comment: String,
    val timestamp: String,
    /** Reported by several people and waiting for a decision. Only its author sees this. */
    val hidden: Boolean = false
)

@JsonClass(generateAdapter = true)
data class PlaceReviewsResponse(
    val reviews: List<ReviewResponse>,
    val averageRating: Double,
    val reviewCount: Int
)

// ─── Crowd reports ─────────────────────────────────────────────────────────

@JsonClass(generateAdapter = true)
data class ReportRequest(
    val placeId: String,
    val waitMinutes: Int,
    val peopleInLine: Int? = null
)

@JsonClass(generateAdapter = true)
data class ReportResponse(
    val id: Long,
    val placeId: String,
    val placeName: String,
    val waitMinutes: Int,
    val peopleInLine: Int? = null,
    val timestamp: String
)

@JsonClass(generateAdapter = true)
data class PlaceReportsResponse(
    val reports: List<ReportResponse>,
    val reportCount: Int,
    val averageReportedWait: Double? = null
)

@JsonClass(generateAdapter = true)
data class PlaceDetailsResponse(
    val queue: QueueResponse,
    val prediction: PredictionResponse,
    val bestTime: BestTimeResponse?,
    val activeCheckIn: ActiveCheckInResponse
)

@JsonClass(generateAdapter = true)
data class QueueResponse(
    val currentQueue: Int,
    val estimatedWait: Int,
    val crowdLevel: String,
    val estimatedAt: String? = null,
    val recentReportCount: Int? = null,
    val latestReportAt: String? = null
)

/** Always replace the wait and its supporting reports together. */
fun PlaceResponse.withQueue(queue: QueueResponse?) = if (queue == null) this else copy(
    currentQueue = queue.currentQueue, estimatedWait = queue.estimatedWait, crowdLevel = queue.crowdLevel,
    estimatedAt = queue.estimatedAt, recentReportCount = queue.recentReportCount, latestReportAt = queue.latestReportAt
)

@JsonClass(generateAdapter = true)
data class PredictionResponse(
    @param:Json(name = "predicted_wait") val predictedWait: Int,
    @param:Json(name = "crowd_level")    val crowdLevel: String,
    /** A sentence saying how close estimates have come to what people reported. */
    val confidence: String,
    val reason: String
)

@JsonClass(generateAdapter = true)
data class HourlySlot(
    val hour: String,
    val wait: Int,
    @param:Json(name = "crowd_level") val crowdLevel: String,
    val at: String? = null,
    val day: String? = null
)

@JsonClass(generateAdapter = true)
data class BestTimeResponse(
    @param:Json(name = "best_time")      val bestTime: String,
    /** Null means today. */
    @param:Json(name = "best_day")       val bestDay: String? = null,
    @param:Json(name = "expected_wait")  val expectedWait: Int,
    @param:Json(name = "all_predictions") val allPredictions: List<HourlySlot>,
    @param:Json(name = "best_at") val bestAt: String? = null
)

@JsonClass(generateAdapter = true)
data class CheckInResponse(
    val checkInId: String,
    val userId: String,
    val placeId: String,
    val placeName: String? = null,
    val timestamp: String,
    val status: String
)

@JsonClass(generateAdapter = true)
data class HealthResponse(
    val backend: String,
    val database: String,
    @param:Json(name = "ai_module")        val aiModule: String,
    @param:Json(name = "model_loaded")     val modelLoaded: Boolean,
    @param:Json(name = "analytics_cached") val analyticsCached: Boolean
)

/** Generic error detail returned by FastAPI on 4xx/5xx. */
@JsonClass(generateAdapter = true)
data class ApiError(
    val detail: String
)

// ─── The signed-in person's own account ────────────────────────────────────

@JsonClass(generateAdapter = true)
data class ContributionsResponse(
    val reviews: List<ReviewResponse>,
    val reports: List<ReportResponse>,
    val photos: List<PhotoResponse>
)

/** [minutesSaved] is negative for someone who went at busier times than usual. */
@JsonClass(generateAdapter = true)
data class StatsResponse(val minutesSaved: Int, val visits: Int, val rank: String?, val rankNote: String)

// ─── Photos, reporting and blocking ────────────────────────────────────────

/** Show [url] and [thumbUrl] through photoAddress(). */
@JsonClass(generateAdapter = true)
data class PhotoResponse(
    val photoId: String,
    val placeId: String,
    val placeName: String,
    val userId: String,
    val userName: String,
    val url: String,
    val thumbUrl: String,
    val timestamp: String,
    val hidden: Boolean = false
)

/** [kind] is "review" or "photo". */
@JsonClass(generateAdapter = true)
data class ContentReportRequest(val kind: String, val id: String, val reason: String)

@JsonClass(generateAdapter = true)
data class BlockedUser(val userId: String, val userName: String)

@JsonClass(generateAdapter = true)
data class ChangeProfileRequest(val name: String? = null, val username: String? = null)

/** [idToken] instead of [password] for people who have only used Google. */
@JsonClass(generateAdapter = true)
data class ChangeEmailRequest(val newEmail: String, val password: String = "", val idToken: String? = null)

@JsonClass(generateAdapter = true)
data class ChangePasswordRequest(val currentPassword: String, val newPassword: String)
