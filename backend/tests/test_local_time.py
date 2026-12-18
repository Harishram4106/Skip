"""Opening hours, predictions and training data all run on the place's own clock."""

import uuid
from datetime import datetime, timezone
from zoneinfo import ZoneInfo

import pytest

from app.database import db
from app.services import places_service

NEW_YORK = ZoneInfo("America/New_York")


@pytest.fixture
def clock(monkeypatch):
    """Freezes "now" for every place at a given instant."""

    def set_to(instant: datetime):
        monkeypatch.setattr(
            places_service, "local_now", lambda tz: instant.astimezone(ZoneInfo(tz))
        )

    return set_to


def hours(client, place_id="bank_001"):
    return [s["hour"] for s in client.get(f"/best-time/{place_id}").json()["all_predictions"]]


def is_open(client, place_id="bank_001"):
    return client.get(f"/places/{place_id}").json()["isOpen"]


def test_local_now_is_the_same_instant_on_the_places_clock():
    now = places_service.local_now("America/New_York")
    assert now.tzinfo == NEW_YORK
    assert abs((datetime.now(timezone.utc) - now).total_seconds()) < 5


@pytest.mark.parametrize(
    "utc_hour,expected",
    [
        (13, False),  # 8 AM in New York
        (14, True),   # 9 AM
        (21, True),   # 4 PM - the old UTC check said closed
        (22, False),  # 5 PM
    ],
)
def test_opening_hours_use_the_places_timezone(client, clock, utc_hour, expected):
    clock(datetime(2026, 12, 15, utc_hour, tzinfo=timezone.utc))
    assert is_open(client) is expected


def test_best_time_stops_at_closing(client, clock):
    clock(datetime(2026, 12, 15, 14, 30, tzinfo=NEW_YORK))
    assert hours(client) == ["2:30 PM", "3 PM", "4 PM"]


def test_best_time_when_closed_covers_the_next_opening(client, clock):
    clock(datetime(2026, 12, 15, 20, tzinfo=NEW_YORK))
    expected = ["9 AM", "10 AM", "11 AM", "12 PM", "1 PM", "2 PM", "3 PM", "4 PM"]
    assert hours(client) == expected
    assert client.get("/best-time/bank_001").json()["best_time"] in expected


def test_best_time_names_the_day_when_it_is_not_today(client, clock):
    place_id = f"weekday-{uuid.uuid4()}"
    db.save_places(
        [
            {
                "place_id": place_id, "name": "Weekday Bank", "type": "bank", "latitude": 40.7,
                "longitude": -74.0, "address": "", "phone": None, "timezone": "America/New_York",
                "opening_hours": "Mo-Fr 09:00-17:00",
            }
        ]
    )
    def best_day():
        return client.get(f"/best-time/{place_id}").json()["best_day"]

    try:
        clock(datetime(2026, 12, 18, 20, tzinfo=NEW_YORK))  # Friday evening: shut all weekend
        assert best_day() == "Monday"
        clock(datetime(2026, 12, 14, 20, tzinfo=NEW_YORK))
        assert best_day() == "Tomorrow"
        clock(datetime(2026, 12, 14, 16, tzinfo=NEW_YORK))
        assert best_day() is None

        db.run("update places set opening_hours = 'off' where place_id = %s", place_id)
        assert client.get(f"/best-time/{place_id}").status_code == 404
    finally:
        db.run("delete from places where place_id = %s", place_id)


def test_best_time_skips_the_hour_lost_to_daylight_saving(client, clock):
    clock(datetime(2026, 3, 8, 0, 30, tzinfo=NEW_YORK))
    assert hours(client, "hosp_001")[:4] == ["12:30 AM", "1 AM", "3 AM", "4 AM"]


def test_best_time_preserves_short_sessions_and_breaks(client, clock, monkeypatch):
    clock(datetime(2026, 12, 15, 8, 10, tzinfo=NEW_YORK))
    bank = places_service.require_place("bank_001")
    monkeypatch.setattr(places_service, "require_place", lambda _: bank)
    bank["openingHours"] = "09:30-10:00,10:15-17:00"
    body = client.get("/best-time/bank_001").json()
    assert body["best_at"] == "2026-12-15T09:30:00-05:00"
    assert hours(client) == ["9:30 AM"]


def test_best_time_matches_an_overnight_slot_beyond_the_seventh(client, clock, monkeypatch):
    from app.ai import prediction

    clock(datetime(2026, 12, 15, 18, 0, tzinfo=NEW_YORK))
    monkeypatch.setattr(prediction, "predict", lambda rows: [1 if at.hour == 2 else 20 for _, _, at in rows])
    body = client.get("/best-time/hosp_001").json()
    slots = body["all_predictions"]
    assert slots[0]["day"] is None
    assert slots[8]["day"] == body["best_day"] == "Tomorrow"
    assert slots[8]["at"] == body["best_at"] == "2026-12-16T02:00:00-05:00"
    assert slots[8]["wait"] == body["expected_wait"] == 1


def test_repeated_dst_hour_has_distinct_instants(client, clock):
    clock(datetime(2026, 11, 1, 0, 15, tzinfo=NEW_YORK))
    slots = client.get("/best-time/hosp_001").json()["all_predictions"]
    assert [slot["at"] for slot in slots[1:3]] == [
        "2026-11-01T01:00:00-04:00", "2026-11-01T01:00:00-05:00",
    ]


def test_prediction_is_made_for_the_local_hour(client, clock):
    clock(datetime(2026, 12, 15, 18, tzinfo=timezone.utc))
    assert "around 1 PM" in client.get("/prediction/bank_001").json()["reason"]


def test_training_rows_use_local_hour_and_weekday(client):
    """2 AM Wednesday in UTC is still 9 PM Tuesday in New York."""
    db.run(
        """insert into reports (place_id, user_id, wait_minutes, timestamp)
           values ('bank_001', 'tz-test', 5, '2026-12-16 02:00+00')"""
    )
    try:
        [row] = [r for r in db.training_rows() if (r["hour"], r["weekday"]) == (21, 1) and r["waitMinutes"] == 5]
        assert row["type"] == "bank"
    finally:
        db.run("delete from reports where user_id = 'tz-test'")
