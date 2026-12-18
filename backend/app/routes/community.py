from fastapi import APIRouter, Depends, Query

from app.schemas.place import (
    ContributionsResponse,
    PlaceReportsResponse,
    PlaceReviewsResponse,
    ReportRequest,
    ReportResponse,
    ReviewRequest,
    ReviewResponse,
    StatsResponse,
)
from app.services import community_service, stats_service
from app.utils.deps import get_current_user, get_optional_user, get_verified_user

router = APIRouter(tags=["community"])


# ─── Reviews ──────────────────────────────────────────────────────────────────

@router.get("/reviews/{place_id}", response_model=PlaceReviewsResponse)
def get_reviews(
    place_id: str, user: dict | None = Depends(get_optional_user),
    limit: int | None = Query(None, ge=1, le=100), offset: int = Query(0, ge=0),
):
    return community_service.list_reviews(place_id, user["user_id"] if user else None, limit, offset)


@router.post("/reviews/{place_id}", response_model=ReviewResponse)
def post_review(
    place_id: str, req: ReviewRequest, current_user: dict = Depends(get_verified_user)
):
    return community_service.submit_review(current_user["user_id"], place_id, req)


@router.delete("/reviews/{place_id}")
def delete_review(place_id: str, current_user: dict = Depends(get_current_user)):
    community_service.delete_review(current_user["user_id"], place_id)
    return {"message": "Review deleted"}


# ─── Crowd reports ────────────────────────────────────────────────────────────

@router.get("/reports/{place_id}", response_model=PlaceReportsResponse)
def get_reports(place_id: str, limit: int = Query(20, ge=1, le=100)):
    return community_service.list_reports(place_id, limit)


@router.post("/reports", response_model=ReportResponse)
def post_report(req: ReportRequest, current_user: dict = Depends(get_verified_user)):
    return community_service.submit_report(current_user["user_id"], req)


@router.delete("/reports/{report_id}")
def delete_report(report_id: int, current_user: dict = Depends(get_current_user)):
    community_service.delete_report(current_user["user_id"], report_id)
    return {"message": "Report deleted"}


# ─── What one person has added ────────────────────────────────────────────────

@router.get("/me/stats", response_model=StatsResponse)
def my_stats(current_user: dict = Depends(get_current_user)):
    return stats_service.for_user(current_user["user_id"])


@router.get("/me/contributions", response_model=ContributionsResponse)
def my_contributions(current_user: dict = Depends(get_current_user)):
    return community_service.contributions(current_user["user_id"])
