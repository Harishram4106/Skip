"""Time saved, ranking and confidence come from real activity, or say there's too little."""

import uuid
from datetime import datetime
from zoneinfo import ZoneInfo

import pytest

from app.database import db
from app.services import places_service, stats_service
from tests.conftest import headers_for
from tests.test_wait_estimate import place, report, wait_for  # noqa: F401 (place is a fixture)


@pytest.fixture
def at_hour(monkeypatch):
    def go(hour, day=16):
        now = datetime(2026, 12, day, hour, 30, tzinfo=ZoneInfo("America/New_York"))
        monkeypatch.setattr(places_service, "local_now", lambda timezone: now)

    return go


def visit(client, auth, place_id, saved=None):
    """Checks in and out, optionally fixing how much shorter than usual the wait was."""
    token, user_id = auth
    body = {"userId": user_id, "placeId": place_id}
    checked_in = client.post("/checkin", headers=headers_for(token), json=body).json()
    client.post("/checkout", headers=headers_for(token), json=body)
    if saved is not None:
        db.run(
            "update checkins set wait_minutes = 10, usual_minutes = 10 + %s where check_in_id = %s",
            saved, checked_in["checkInId"],
        )
    return db.one("select * from checkins where check_in_id = %s", checked_in["checkInId"])


def stats(client, auth):
    return client.get("/me/stats", headers=headers_for(auth[0])).json()


def test_stats_need_a_login(client):
    assert client.get("/me/stats").status_code == 401


def test_nothing_is_claimed_before_any_activity(client, auth):
    mine = stats(client, auth)
    assert (mine["minutesSaved"], mine["visits"], mine["rank"]) == (0, 0, None)


def test_check_in_remembers_the_wait_shown_and_the_usual_one(client, auth, place, at_hour):
    at_hour(12)
    shown = wait_for(client, place)
    record = visit(client, auth, place)
    by_hour = []
    for hour in range(8, 21):
        at_hour(hour)
        by_hour.append(wait_for(client, place))
    assert record["waitMinutes"] == shown
    assert record["usualMinutes"] == pytest.approx(sum(by_hour) / len(by_hour), abs=1)


def test_check_in_while_closed_is_not_a_visit(client, auth, at_hour):
    at_hour(3)
    assert visit(client, auth, "bank_001")["usualMinutes"] is None
    assert stats(client, auth)["visits"] == 0


def test_saved_places_share_the_checkin_baseline_and_batch_predictions(client, auth, at_hour, monkeypatch):
    from app.ai import prediction

    headers = headers_for(auth[0])
    for place_id in ("bank_001", "cafe_001"):
        client.post(f"/favorites/{place_id}", headers=headers)
    at_hour(12)
    calls = []

    def predict(rows):
        calls.append(len(rows))
        return [at.hour * 2 for _, _, at in rows]

    monkeypatch.setattr(prediction, "predict", predict)
    saved = client.get("/favorites", headers=headers).json()
    # Bank 9..16, cafe 8..18. No one-model-call-per-place loop.
    assert calls == [2, 19]
    assert {p["placeId"]: p["usualWait"] for p in saved} == {"bank_001": 25, "cafe_001": 26}
    assert visit(client, auth, "bank_001")["usualMinutes"] == 25
    at_hour(3)
    assert all(p["usualWait"] is None for p in client.get("/favorites", headers=headers).json())


def test_time_saved_counts_losses_and_one_visit_per_place_a_day(client, auth, place):
    visit(client, auth, place, saved=12)
    visit(client, auth, place, saved=12)  # in and out again earns nothing
    assert stats(client, auth)["minutesSaved"] == 12
    visit(client, auth, "hosp_001", saved=-5)
    mine = stats(client, auth)
    assert (mine["minutesSaved"], mine["visits"]) == (7, 2)


@pytest.mark.parametrize(
    "mine, people, at_least_mine, expected",
    [
        (0, 500, 500, None),
        (9, 19, 1, None),  # too few people
        (9, 20, 1, "Top 5%"),
        (1, 20, 20, None),  # everyone tied
        (3, 100, 50, "Top 50%"),
        (3, 100, 51, None),
        (3, 1000, 1, "Top 1%"),
    ],
)
def test_rank(mine, people, at_least_mine, expected):
    assert stats_service._rank(mine, people, at_least_mine)[0] == expected


def test_ranking_counts_posts_but_not_repeats_or_deleted_accounts(client, auth, place):
    before = db.contribution_rank(auth[1])
    h = headers_for(auth[0])
    client.post(f"/reviews/{place}", headers=h, json={"rating": 4})
    for _ in range(3):
        client.post("/reports", headers=h, json={"placeId": place, "waitMinutes": 10})
    report(place, 10)  # by someone with no account
    after = db.contribution_rank(auth[1])
    assert after["mine"] == 2
    assert after["people"] == before["people"] + 1


def test_confidence_needs_enough_reports_then_gives_the_usual_miss(client, place):
    def confidence():
        return client.get(f"/prediction/{place}").json()["confidence"]

    assert confidence().startswith("Too few reports")
    for miss in (1, 2, 3, 4, -40):
        db.put_report(place, str(uuid.uuid4()), 50 + miss, estimated_wait=50)
    assert confidence() == "Usually within 4 min, going by 5 reports here."


def test_report_keeps_the_estimate_it_can_be_judged_against(client, auth, place, at_hour):
    at_hour(12)

    def post(place_id):
        body = {"placeId": place_id, "waitMinutes": 90}
        made = client.post("/reports", headers=headers_for(auth[0]), json=body).json()
        return db.one("select estimated_wait from reports where id = %s", made["id"])["estimatedWait"]

    shown = wait_for(client, place)
    assert post(place) == shown
    assert post(place) is None  # their first report already moved the estimate
    at_hour(3)
    assert post("bank_001") is None  # closed, so no wait was shown
    db.run("delete from reports where user_id = %s", auth[1])
