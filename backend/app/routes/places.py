from fastapi import APIRouter, Depends, HTTPException, Query

from app.schemas.place import (
    ActiveCheckInResponse,
    CheckInRequest,
    CheckInResponse,
    FavoriteResponse,
    PlaceResponse,
    PlaceSearchResponse,
    QueueResponse,
)
from app.services import places_service
from app.utils.deps import get_current_user, get_optional_user

router = APIRouter(tags=["places"])


def _require_self(req: CheckInRequest, current_user: dict) -> None:
    if req.userId != current_user["user_id"]:
        raise HTTPException(status_code=403, detail="Cannot check in on behalf of another user")


@router.get("/places", response_model=list[PlaceResponse])
def get_places(
    lat: float | None = None,
    lng: float | None = None,
    type: str | None = None,
    user: dict | None = Depends(get_optional_user),
):
    return places_service.list_places(user["user_id"] if user else None, lat, lng, type)


# Declared before /places/{place_id} so "search" isn't captured as a place id.
@router.get("/places/search", response_model=PlaceSearchResponse)
def search_places(
    q: str | None = Query(None, max_length=100),
    type: str | None = None,
    open_now: bool = False,
    favorites_only: bool = False,
    sort: str = Query("queue", pattern="^(queue|rating|name|near)$"),
    offset: int = Query(0, ge=0),
    limit: int = Query(20, ge=1, le=100),
    lat: float | None = None,
    lng: float | None = None,
    user: dict | None = Depends(get_optional_user),
):
    return places_service.search_places(
        q=q,
        place_type=type,
        open_now=open_now,
        favorites_only=favorites_only,
        sort=sort,
        offset=offset,
        limit=limit,
        user_id=user["user_id"] if user else None,
        lat=lat,
        lng=lng,
    )


@router.get("/places/{place_id}", response_model=PlaceResponse)
def get_place(
    place_id: str,
    lat: float | None = None,
    lng: float | None = None,
    user: dict | None = Depends(get_optional_user),
):
    return places_service.get_place(place_id, user["user_id"] if user else None, lat, lng)


@router.get("/queue/{place_id}", response_model=QueueResponse)
def get_queue(place_id: str):
    return places_service.get_queue(place_id)


@router.post("/checkin", response_model=CheckInResponse)
def checkin(req: CheckInRequest, current_user: dict = Depends(get_current_user)):
    _require_self(req, current_user)
    return places_service.checkin(req.userId, req.placeId)


@router.post("/checkout", response_model=CheckInResponse)
def checkout(req: CheckInRequest, current_user: dict = Depends(get_current_user)):
    _require_self(req, current_user)
    return places_service.checkout(req.userId, req.placeId)


@router.get("/checkins/active", response_model=ActiveCheckInResponse)
def active_checkin(current_user: dict = Depends(get_current_user)):
    active = places_service.active_checkin_for(current_user["user_id"])
    if active is None:
        return ActiveCheckInResponse(active=False)
    return ActiveCheckInResponse(
        active=True,
        placeId=active["placeId"],
        checkInId=active["checkInId"],
        timestamp=active["timestamp"],
    )


@router.get("/checkins/me", response_model=list[CheckInResponse])
def my_checkins(limit: int = 25, current_user: dict = Depends(get_current_user)):
    return places_service.history_for(current_user["user_id"], min(limit, 100))


# ─── Favorites ────────────────────────────────────────────────────────────────

@router.get("/favorites", response_model=list[PlaceResponse])
def get_favorites(current_user: dict = Depends(get_current_user)):
    return places_service.list_favorites(current_user["user_id"])


@router.post("/favorites/{place_id}", response_model=FavoriteResponse)
def add_favorite(place_id: str, current_user: dict = Depends(get_current_user)):
    return places_service.add_place_favorite(current_user["user_id"], place_id)


@router.delete("/favorites/{place_id}")
def delete_favorite(place_id: str, current_user: dict = Depends(get_current_user)):
    places_service.remove_place_favorite(current_user["user_id"], place_id)
    return {"message": "Removed from favorites"}
