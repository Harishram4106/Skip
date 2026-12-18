import os
import uuid
from datetime import datetime, timedelta, timezone
from math import asin, cos, radians, sin, sqrt
from unicodedata import normalize
from zoneinfo import ZoneInfo

from fastapi import HTTPException

from app.ai import prediction as ai_prediction
from app.database import db
from app.schemas.place import (
    CheckInResponse,
    FavoriteResponse,
    PlaceResponse,
    PlaceSearchResponse,
    QueueResponse,
)
from app.services import opening_hours, wait_service
from app.utils import storage

# How long an unattended check-in stays "open" before the sweeper closes it.
CHECKIN_TTL_MINUTES = int(os.getenv("CHECKIN_TTL_MINUTES", "120"))

# How far "near me" reaches. A text search looks across the whole city.
NEARBY_KM = 5
CITY_KM = 40


def local_now(timezone_name: str) -> datetime:
    """Opening hours and busy periods only mean anything on the place's own clock."""
    return datetime.now(ZoneInfo(timezone_name))


def haversine_km(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    """Great-circle distance in km.

    Straight-line, not driving distance - honest for "how far away is this",
    not a substitute for a routing API.
    """
    radius_km = 6371.0
    d_lat = radians(lat2 - lat1)
    d_lon = radians(lon2 - lon1)
    a = (
        sin(d_lat / 2) ** 2
        + cos(radians(lat1)) * cos(radians(lat2)) * sin(d_lon / 2) ** 2
    )
    return 2 * radius_km * asin(sqrt(a))


def _places_from_items(
    items: list[dict],
    user_id: str | None = None,
    origin: tuple[float, float] | None = None,
    *,
    include_usual: bool = False,
) -> list[PlaceResponse]:
    if not items:
        return []
    favorites = db.favorite_ids(user_id) if user_id else set()
    blocked = db.blocked_ids(user_id) if user_id else set()
    nows = [local_now(i["timezone"]) for i in items]
    estimates = wait_service.estimate(
        [
            wait_service.Query(i["placeId"], i["type"], i["currentQueue"], now)
            for i, now in zip(items, nows)
        ]
    )
    places = [
        _place_from_item(i, now, e, favorites, blocked, origin)
        for i, now, e in zip(items, nows, estimates)
    ]
    if include_usual:
        baselines = _usual_waits([(i, now) for i, now, p in zip(items, nows, places) if p.isOpen])
        for place in places:
            place.usualWait = baselines.get(place.placeId)
    return places


def _place_from_item(
    item: dict,
    now: datetime,
    estimate: wait_service.Estimate,
    favorites: set[str],
    blocked: set[str],
    origin: tuple[float, float] | None,
) -> PlaceResponse:
    distance = (
        round(haversine_km(*origin, item["latitude"], item["longitude"]), 2) if origin else None
    )
    # ponytail: a blocked person's photo isn't replaced by the next newest, just left out.
    show_photo = item["photoId"] and item["photoBy"] not in blocked
    return PlaceResponse(
        **item,
        estimatedWait=estimate.wait,
        estimatedAt=now.isoformat(),
        recentReportCount=estimate.report_count,
        latestReportAt=estimate.latest_report_at,
        crowdLevel=estimate.crowd_level,
        isOpen=opening_hours.is_open(item, now),
        hoursListed=item["openingHours"] is not None,
        photoUrl=storage.url(f"{item['photoId']}_s.jpg") if show_photo else None,
        isFavorite=item["placeId"] in favorites,
        distanceKm=distance,
    )


def _origin(lat: float | None, lng: float | None) -> tuple[float, float] | None:
    """Only treat coordinates as usable when both are present and in range."""
    if lat is None or lng is None:
        return None
    if not (-90 <= lat <= 90) or not (-180 <= lng <= 180):
        return None
    return (lat, lng)


def list_places(
    user_id: str | None = None,
    lat: float | None = None,
    lng: float | None = None,
    place_type: str | None = None,
) -> list[PlaceResponse]:
    """What the map shows: the nearest places, nearest first."""
    origin = _origin(lat, lng)
    items = db.find_places(origin, NEARBY_KM, place_type, limit=60)
    return _places_from_items(items, user_id, origin)


def ensure_exists(place_id: str) -> None:
    if not db.place_exists(place_id):
        raise HTTPException(status_code=404, detail="Place not found")


def require_place(place_id: str) -> dict:
    """The stored place, or a 404. Skips the wait estimate that get_place adds."""
    item = db.get_place(place_id)
    if item is None:
        raise HTTPException(status_code=404, detail="Place not found")
    return item


def get_place(
    place_id: str,
    user_id: str | None = None,
    lat: float | None = None,
    lng: float | None = None,
) -> PlaceResponse:
    items = [require_place(place_id)]
    return _places_from_items(items, user_id, _origin(lat, lng))[0]


def search_places(
    q: str | None = None,
    place_type: str | None = None,
    open_now: bool = False,
    favorites_only: bool = False,
    sort: str = "queue",
    offset: int = 0,
    limit: int = 20,
    user_id: str | None = None,
    lat: float | None = None,
    lng: float | None = None,
) -> PlaceSearchResponse:
    """Filter/sort/paginate places server-side.

    # ponytail: ranks the 200 nearest matches, since waits are computed here rather
    # than stored. `total` counts those, not every match in the city.
    """
    origin = _origin(lat, lng)
    text = normalize("NFC", q.strip()).lower() if q else None
    if favorites_only:
        items = db.favorite_places(user_id) if user_id else []
        items = [
            i for i in items
            if (not place_type or i["type"] == place_type)
            and (not text or text == i["type"] or any(
                text in value.lower() for value in (i["name"], i["address"], *i["alternateNames"])
            ))
        ]
    else:
        items = db.find_places(origin, CITY_KM if text else NEARBY_KM, place_type, text)
    places = _places_from_items(items, user_id, origin)
    if open_now:
        places = [p for p in places if p.isOpen]

    def shortest_wait(p: PlaceResponse):
        # A closed place is never the fastest. Ties keep the nearest first, which is
        # the order they were found in.
        return (not p.isOpen, p.estimatedWait)

    if sort == "rating":
        places.sort(key=lambda p: (-p.rating, p.name))
    elif sort == "name":
        places.sort(key=lambda p: p.name.lower())
    elif sort == "near":
        # Without coordinates "nearest" is meaningless, so fall back to wait
        # order rather than returning an arbitrary sort.
        if origin is None:
            places.sort(key=shortest_wait)
        else:
            places.sort(key=lambda p: (p.distanceKm, p.name))
    else:  # shortest wait first - the app's whole point
        places.sort(key=shortest_wait)

    total = len(places)
    return PlaceSearchResponse(
        items=places[offset : offset + limit], total=total, offset=offset, limit=limit
    )


# ─── Favorites ────────────────────────────────────────────────────────────────

def add_place_favorite(user_id: str, place_id: str) -> FavoriteResponse:
    ensure_exists(place_id)
    return FavoriteResponse(**db.add_favorite(user_id, place_id))


def remove_place_favorite(user_id: str, place_id: str) -> None:
    db.remove_favorite(user_id, place_id)


def list_favorites(user_id: str) -> list[PlaceResponse]:
    """The user's favourites as full place objects, so the UI can render cards."""
    return _places_from_items(db.favorite_places(user_id), user_id, include_usual=True)


def require_wait_context(place_id: str, user_id: str | None = None) -> dict:
    item = db.wait_context(place_id, user_id)
    if item is None:
        raise HTTPException(status_code=404, detail="Place not found")
    return item


def get_queue(place_id: str) -> QueueResponse:
    return current_queue(require_wait_context(place_id))


def current_queue(item: dict) -> QueueResponse:
    now = local_now(item["timezone"])
    query = wait_service.Query(item["placeId"], item["type"], item["currentQueue"], now)
    return queue_response(item, now, wait_service.estimate([query])[0])


def queue_response(item: dict, now: datetime, estimate: wait_service.Estimate) -> QueueResponse:
    return QueueResponse(
        currentQueue=item["currentQueue"],
        estimatedWait=estimate.wait,
        estimatedAt=now.isoformat(),
        recentReportCount=estimate.report_count,
        latestReportAt=estimate.latest_report_at,
        crowdLevel=estimate.crowd_level,
    )


def _usual_waits(visits: list[tuple[dict, datetime]]) -> dict[str, int]:
    """Daytime averages for alerts and check-ins, in one model call for all places."""
    rows = []
    spans = {}
    for place, now in visits:
        start = len(rows)
        for hour in range(8, 21):
            at = now.replace(hour=hour, minute=0, second=0, microsecond=0)
            if opening_hours.is_open(place, at):
                rows.append((place["type"], place["currentQueue"], at))
        if len(rows) > start:
            spans[place["placeId"]] = (start, len(rows))
    waits = ai_prediction.predict(rows) if rows else []
    return {key: round(sum(waits[a:b]) / (b - a)) for key, (a, b) in spans.items()}


def checkin(user_id: str, place_id: str) -> CheckInResponse:
    item = require_place(place_id)
    place = _places_from_items([item], include_usual=True)[0]

    expires_at = datetime.now(timezone.utc) + timedelta(minutes=CHECKIN_TTL_MINUTES)
    record = db.open_checkin(
        str(uuid.uuid4()), user_id, place_id, expires_at, place.estimatedWait, place.usualWait
    )
    if record is None:
        active = db.get_active_checkin(user_id)
        where = active["placeName"] if active else "another place"
        raise HTTPException(
            status_code=409,
            detail=f"Already checked in at {where}. Check out before checking in elsewhere.",
        )
    return CheckInResponse(**record)


def checkout(user_id: str, place_id: str) -> CheckInResponse:
    ensure_exists(place_id)

    active = db.get_active_checkin(user_id)
    if active is None:
        raise HTTPException(status_code=409, detail="No open check-in to check out of")
    if active["placeId"] != place_id:
        raise HTTPException(
            status_code=409, detail=f"Your open check-in is at {active['placeName']}, not here"
        )

    record = db.close_checkin(active, str(uuid.uuid4()), "checked_out")
    if record is None:  # something else closed it since it was read
        raise HTTPException(status_code=409, detail="No open check-in to check out of")
    return CheckInResponse(**record)


def expire_checkin(active: dict) -> None:
    """Close an abandoned check-in. Does nothing if it is already closed."""
    db.close_checkin(active, str(uuid.uuid4()), "auto_checked_out")


def active_checkin_for(user_id: str) -> dict | None:
    return db.get_active_checkin(user_id)


def history_for(user_id: str, limit: int = 25) -> list[CheckInResponse]:
    return [CheckInResponse(**r) for r in db.recent_checkins_for_user(user_id, limit)]
