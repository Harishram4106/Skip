"""User-contributed data: reviews/ratings and live crowd reports."""

from datetime import datetime, timezone

from fastapi import HTTPException

from app.database import db
from app.schemas.place import (
    ContributionsResponse,
    PlaceReportsResponse,
    PlaceReviewsResponse,
    ReportRequest,
    ReportResponse,
    ReviewRequest,
    ReviewResponse,
)
from app.services import photo_service, places_service
from app.services.wait_service import REPORT_WINDOW


# ─── Reviews ──────────────────────────────────────────────────────────────────

def submit_review(user_id: str, place_id: str, req: ReviewRequest) -> ReviewResponse:
    places_service.ensure_exists(place_id)
    return _review(db.put_review(place_id, user_id, req.rating, req.comment.strip()))


def _review(row: dict) -> ReviewResponse:
    return ReviewResponse(**row, hidden=row["status"] == "hidden")


def delete_review(user_id: str, place_id: str) -> None:
    if not db.delete_review(place_id, user_id):
        raise HTTPException(status_code=404, detail="You haven't reviewed this place")


def list_reviews(
    place_id: str, viewer_id: str | None = None, limit: int | None = None, offset: int = 0
) -> PlaceReviewsResponse:
    place = places_service.require_place(place_id)
    return PlaceReviewsResponse(
        reviews=[_review(r) for r in db.reviews_for_place(place_id, viewer_id, limit, offset)],
        averageRating=place["rating"],
        reviewCount=place["reviewCount"],
    )


# ─── Crowd reports ────────────────────────────────────────────────────────────

def submit_report(user_id: str, req: ReportRequest) -> ReportResponse:
    place = places_service.get_place(req.placeId)
    # An estimate their own last report has moved would look better than it is.
    since = datetime.now(timezone.utc) - REPORT_WINDOW
    repeat = any(r["userId"] == user_id for r in db.latest_reports([req.placeId], since))
    return ReportResponse(
        **db.put_report(
            req.placeId,
            user_id,
            req.waitMinutes,
            req.peopleInLine,
            # The count predictions are made with, so the model trains on what it
            # will actually see. The reported line is a different measure.
            queue_count=place.currentQueue,
            estimated_wait=place.estimatedWait if place.isOpen and not repeat else None,
        )
    )


def delete_report(user_id: str, report_id: int) -> None:
    # Someone else's report gets the same answer, so ids can't be probed.
    if not db.delete_report(report_id, user_id):
        raise HTTPException(status_code=404, detail="That report no longer exists")


def list_reports(place_id: str, limit: int = 20) -> PlaceReportsResponse:
    """Waits only, without who reported them."""
    places_service.ensure_exists(place_id)
    reports = [ReportResponse(**r) for r in db.reports_for_place(place_id, limit)]
    average = sum(r.waitMinutes for r in reports) / len(reports) if reports else None
    return PlaceReportsResponse(
        reports=reports,
        reportCount=len(reports),
        averageReportedWait=round(average, 1) if average is not None else None,
    )


# ─── What one person has added ────────────────────────────────────────────────

def contributions(user_id: str, limit: int = 200) -> ContributionsResponse:
    """# ponytail: the newest 200 of each. Add paging if anyone gets near that."""
    return ContributionsResponse(
        reviews=[_review(r) for r in db.reviews_by_user(user_id, limit)],
        photos=[photo_service.to_response(r) for r in db.photos_by_user(user_id, limit)],
        reports=[ReportResponse(**r) for r in db.reports_by_user(user_id, limit)],
    )
