"""One wait estimate: the same everywhere, and moved by what people report."""

import uuid
from datetime import datetime

import pytest

from app.database import db
from tests.conftest import headers_for


@pytest.fixture
def place(client):
    """A bank nobody has reported on, always open so the hour can't matter."""
    place_id = f"bank-{uuid.uuid4()}"
    db.run(
        "insert into places (place_id, name, type, latitude, longitude, timezone, opening_hours) "
        "values (%s, 'Test Bank', 'bank', 40.7, -74.0, 'America/New_York', '24/7')",
        place_id,
    )
    yield place_id
    db.run("delete from places where place_id = %s", place_id)


def report(place_id, wait, minutes_ago=0, user=None):
    row = db.put_report(place_id, user or str(uuid.uuid4()), wait)
    db.run(
        "update reports set timestamp = timestamp - make_interval(mins => %s) where id = %s",
        minutes_ago, row["id"],
    )


def wait_for(client, place_id):
    return client.get(f"/queue/{place_id}").json()["estimatedWait"]


def test_sources_match_the_reports_actually_used(client, place):
    report(place, 40, minutes_ago=121)
    typical = client.get(f"/places/{place}").json()
    assert typical["recentReportCount"] == 0 and typical["latestReportAt"] is None
    assert "Typical wait" in client.get(f"/place/{place}").text

    report(place, 25, minutes_ago=30, user="repeat")
    report(place, 15, minutes_ago=5, user="repeat")
    report(place, 20, minutes_ago=10)
    latest = db.reports_for_place(place)[0]["timestamp"]
    listed = next(p for p in client.get("/places").json() if p["placeId"] == place)
    for data in (listed, client.get(f"/queue/{place}").json(), client.get(f"/places/{place}").json()):
        assert data["recentReportCount"] == 2
        assert data["latestReportAt"] == latest
        assert datetime.fromisoformat(data["estimatedAt"]).tzinfo is not None
    prediction = client.get(f"/prediction/{place}").json()
    assert prediction["recent_report_count"] == 2 and prediction["latest_report_at"] == latest
    assert "2 recent reports" in client.get(f"/place/{place}").text


def test_every_screen_gets_the_same_number(client, place):
    for _ in range(2):  # from the model alone, then with a report
        expected = wait_for(client, place)
        listed = {p["placeId"]: p["estimatedWait"] for p in client.get("/places").json()}
        assert listed[place] == expected
        assert client.get(f"/places/{place}").json()["estimatedWait"] == expected
        assert client.get(f"/prediction/{place}").json()["predicted_wait"] == expected
        assert client.get(f"/best-time/{place}").json()["all_predictions"][0]["wait"] == expected
        report(place, 100)


def test_reporting_through_the_api_moves_the_estimate(client, auth, place):
    before = wait_for(client, place)
    client.post("/reports", headers=headers_for(auth[0]), json={"placeId": place, "waitMinutes": 120})
    assert before < wait_for(client, place) < 120
    assert "1 recent report." in client.get(f"/prediction/{place}").json()["reason"]


def test_people_agreeing_outweigh_the_model(client, place):
    before = wait_for(client, place)
    waits = []
    for _ in range(8):
        report(place, 120)
        waits.append(wait_for(client, place))
    assert waits == sorted(waits)
    assert waits[-1] > before + 0.7 * (120 - before)


def test_one_person_repeating_themselves_counts_once(client, place):
    report(place, 120, user="same")
    once = wait_for(client, place)
    for _ in range(5):
        report(place, 120, user="same")
    assert wait_for(client, place) == once


def test_one_wild_report_does_not_take_over(client, place):
    report(place, 600)
    assert wait_for(client, place) < 180


def test_reports_fade_and_then_stop_counting(client, place):
    typical = wait_for(client, place)
    report(place, 200, minutes_ago=180)
    assert wait_for(client, place) == typical

    report(place, 200, minutes_ago=60)
    faded = wait_for(client, place)
    report(place, 200)
    assert typical < faded < wait_for(client, place)


def test_a_report_affects_now_more_than_later_today(client, place):
    typical = [s["wait"] for s in client.get(f"/best-time/{place}").json()["all_predictions"]]
    for _ in range(3):
        report(place, 200)
    after = [s["wait"] for s in client.get(f"/best-time/{place}").json()["all_predictions"]]
    assert after[0] > typical[0] + 30
    assert abs(after[8] - typical[8]) <= 1


def test_report_keeps_the_queue_count_predictions_see(client, auth, place):
    client.post(
        "/reports",
        headers=headers_for(auth[0]),
        json={"placeId": place, "waitMinutes": 30, "peopleInLine": 25},
    )
    [row] = db.reports_for_place(place)
    assert (row["queueCount"], row["peopleInLine"], row["waitMinutes"]) == (0, 25, 30)
