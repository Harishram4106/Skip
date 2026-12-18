from pydantic import BaseModel, Field

from app.schemas.photo import PhotoResponse


class WaitSource(BaseModel):
    estimatedAt: str  # ISO 8601 on the venue's clock, with its UTC offset
    recentReportCount: int
    latestReportAt: str | None


class PlaceResponse(WaitSource):
    placeId: str
    name: str
    alternateNames: list[str] = Field(default_factory=list)
    type: str
    latitude: float
    longitude: float
    address: str
    currentQueue: int  # people checked in through the app, not everyone in line
    estimatedWait: int
    usualWait: int | None = None  # saved places only, for relative quiet alerts
    crowdLevel: str
    phone: str | None = None
    openingHours: str | None = None  # OpenStreetMap syntax
    hoursListed: bool  # False: isOpen assumes the usual hours for this type
    timezone: str
    rating: float = 0.0
    reviewCount: int = 0
    photoUrl: str | None = None  # a small version of the newest photo
    isOpen: bool
    isFavorite: bool = False
    distanceKm: float | None = None


class PlaceSearchResponse(BaseModel):
    items: list[PlaceResponse]
    total: int
    offset: int
    limit: int


class QueueResponse(WaitSource):
    currentQueue: int
    estimatedWait: int
    crowdLevel: str


class CheckInRequest(BaseModel):
    userId: str
    placeId: str


class CheckInResponse(BaseModel):
    checkInId: str
    userId: str
    placeId: str
    placeName: str | None = None
    timestamp: str
    status: str


class ActiveCheckInResponse(BaseModel):
    active: bool
    placeId: str | None = None
    checkInId: str | None = None
    timestamp: str | None = None


# ─── Favorites ────────────────────────────────────────────────────────────────

class FavoriteResponse(BaseModel):
    placeId: str
    createdAt: str


# ─── Reviews ──────────────────────────────────────────────────────────────────

class ReviewRequest(BaseModel):
    rating: int = Field(ge=1, le=5)
    comment: str = Field(default="", max_length=2000)


class ReviewResponse(BaseModel):
    reviewId: str
    hidden: bool  # after reports, until someone has looked at it; only its author sees this
    placeId: str
    placeName: str
    userId: str
    userName: str
    rating: int
    comment: str
    timestamp: str


class PlaceReviewsResponse(BaseModel):
    reviews: list[ReviewResponse]
    averageRating: float
    reviewCount: int


# ─── Crowd reports ────────────────────────────────────────────────────────────

class ReportRequest(BaseModel):
    placeId: str
    waitMinutes: int = Field(ge=0, le=600)
    peopleInLine: int | None = Field(default=None, ge=0, le=1000)


class ReportResponse(BaseModel):
    id: int
    placeId: str
    placeName: str
    waitMinutes: int
    peopleInLine: int | None = None
    timestamp: str


class PlaceReportsResponse(BaseModel):
    reports: list[ReportResponse]
    reportCount: int
    averageReportedWait: float | None = None


# ─── What one person has added ────────────────────────────────────────────────

class StatsResponse(BaseModel):
    minutesSaved: int  # can be negative
    visits: int
    rank: str | None  # e.g. "Top 5%"
    rankNote: str


class ContributionsResponse(BaseModel):
    reviews: list[ReviewResponse]
    photos: list[PhotoResponse]
    reports: list[ReportResponse]
