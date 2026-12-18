from datetime import datetime, timedelta, timezone

from fastapi import HTTPException

from app.ai import explanation as ai_explanation
from app.schemas.place import ActiveCheckInResponse, QueueResponse
from app.services import opening_hours, places_service, stats_service, wait_service


def _hour_label(at: datetime) -> str:
    return at.strftime("%-I %p")


def predict_for_place(place_id: str) -> dict:
    item = places_service.require_wait_context(place_id)
    return _prediction(item, places_service.current_queue(item))


def _prediction(item: dict, queue: QueueResponse) -> dict:
    now = datetime.fromisoformat(queue.estimatedAt)
    generated = ai_explanation.explain(
        place_name=item["name"],
        place_type=item["type"],
        queue_count=queue.currentQueue,
        wait=queue.estimatedWait,
        crowd_level=queue.crowdLevel,
        at=now,
    )
    count = queue.recentReportCount
    reason = f"Based on typical waits for a {item['type']} around {_hour_label(now)}"
    if count:
        reason += f" and {count} recent report{'s' if count > 1 else ''}"
    return {
        "predicted_wait": queue.estimatedWait,
        "crowd_level": queue.crowdLevel,
        "recent_report_count": count,
        "latest_report_at": queue.latestReportAt,
        "estimated_at": queue.estimatedAt,
        "confidence": stats_service.confidence(item["placeId"], item["type"]),
        "reason": generated or reason + ".",
    }


def details(place_id: str, user_id: str | None) -> dict:
    """One local clock, one report window and one prediction batch for the page."""
    item = places_service.require_wait_context(place_id, user_id)
    now = places_service.local_now(item["timezone"])
    hours = _session_hours(item, now)
    # An open session already starts at now. Closed places also need a current wait.
    starts_now = bool(hours) and hours[0].timestamp() == now.timestamp()
    times = hours if starts_now else [now, *hours]
    estimates = wait_service.estimate([
        wait_service.Query(place_id, item["type"], item["currentQueue"], at) for at in times
    ])
    queue = places_service.queue_response(item, now, estimates[0])
    hourly = estimates if starts_now else estimates[1:]
    return {
        "queue": queue,
        "prediction": _prediction(item, queue),
        "bestTime": _best_time(now, hours, hourly) if hours else None,
        "activeCheckIn": ActiveCheckInResponse(
            active=item["checkInId"] is not None, placeId=item["activePlaceId"],
            checkInId=item["checkInId"], timestamp=item["timestamp"],
        ),
    }


def _session_hours(place: dict, now: datetime, max_hours: int = 12) -> list[datetime]:
    """Hours left in the current opening session, or in the next one if closed.

    Stays within one session so an hour like "9 AM" can't mean two different days.
    Empty if the place doesn't open in the next week.
    """
    session = opening_hours.next_session(place, now, now + timedelta(days=8))
    if session is None:
        return []
    start, end = session
    # Include now (or the exact opening), then each local hour boundary. Walk
    # in UTC so the two occurrences of an hour when clocks go back stay distinct.
    hours = []
    instant = start.astimezone(timezone.utc)
    while instant < end.astimezone(timezone.utc) and len(hours) < max_hours:
        local = instant.astimezone(now.tzinfo)
        hours.append(local)
        instant += timedelta(minutes=60 - local.minute, seconds=-local.second, microseconds=-local.microsecond)
    return hours


def _day_label(at: datetime, now: datetime) -> str | None:
    """None for today, so the app only names a day when it matters."""
    days = (at.date() - now.date()).days
    return None if days == 0 else "Tomorrow" if days == 1 else at.strftime("%A")


def best_time_for_place(place_id: str) -> dict:
    place = places_service.require_place(place_id)
    now = places_service.local_now(place["timezone"])
    hours = _session_hours(place, now)
    if not hours:
        raise HTTPException(status_code=404, detail="Not open in the next week")
    estimates = wait_service.estimate(
        [wait_service.Query(place_id, place["type"], place["currentQueue"], at) for at in hours]
    )
    return _best_time(now, hours, estimates)


def _best_time(now: datetime, hours: list[datetime], estimates: list[wait_service.Estimate]) -> dict:
    slots = [
        {
            "at": at.isoformat(),
            "day": _day_label(at, now),
            "hour": at.strftime("%-I:%M %p") if at.minute else _hour_label(at),
            "wait": e.wait,
            "crowd_level": e.crowd_level,
        }
        for at, e in zip(hours, estimates)
    ]
    best = min(range(len(slots)), key=lambda i: slots[i]["wait"])
    return {
        "best_time": slots[best]["hour"],
        "best_at": slots[best]["at"],
        "best_day": _day_label(hours[best], now),
        "expected_wait": slots[best]["wait"],
        "all_predictions": slots,
    }
