"""The Android place page shares an estimate without sharing viewer data."""

from datetime import datetime
from zoneinfo import ZoneInfo

from app.ai import prediction
from app.database import db
from app.services import places_service
from tests.conftest import headers_for, signup


def test_details_use_one_batch_and_one_report_read(client, auth, monkeypatch):
    token, user_id = auth
    headers = headers_for(token)
    now = datetime(2026, 12, 15, 11, 15, tzinfo=ZoneInfo("America/New_York"))
    monkeypatch.setattr(places_service, "local_now", lambda tz: now)
    checkin = client.post("/checkin", headers=headers, json={"userId": user_id, "placeId": "cafe_001"}).json()
    calls = []
    reports, predict = db.latest_reports, prediction.predict

    def read(ids, since):
        calls.append(ids)
        return reports(ids, since)

    def batch(rows):
        calls.append("predict")
        return predict(rows)

    monkeypatch.setattr(db, "latest_reports", read)
    monkeypatch.setattr(prediction, "predict", batch)
    data = client.get("/places/cafe_001/details", headers=headers).json()
    assert calls == [["cafe_001"], "predict"]
    assert data["queue"] == client.get("/queue/cafe_001").json()
    assert data["prediction"] == client.get("/prediction/cafe_001").json()
    assert data["bestTime"] == client.get("/best-time/cafe_001").json()
    assert data["queue"]["estimatedWait"] == data["bestTime"]["all_predictions"][0]["wait"]
    assert data["activeCheckIn"] == client.get("/checkins/active", headers=headers).json()
    assert data["activeCheckIn"]["checkInId"] == checkin["checkInId"]
    assert client.get("/places/cafe_001/details").json()["activeCheckIn"]["checkInId"] is None
    assert client.get("/places/cafe_001/details", headers=headers_for("bad")).status_code == 401


def test_closed_place_keeps_queue_and_next_session_when_known(client, monkeypatch):
    now = datetime(2026, 12, 15, 20, tzinfo=ZoneInfo("America/New_York"))
    monkeypatch.setattr(places_service, "local_now", lambda tz: now)
    assert client.get("/places/bank_001/details").json()["bestTime"]["best_day"] == "Tomorrow"
    item = db.wait_context("bank_001", None)
    item["openingHours"] = "off"
    assert client.get("/places/missing/details").status_code == 404
    monkeypatch.setattr(db, "wait_context", lambda *_: item)
    data = client.get("/places/bank_001/details").json()
    assert data["bestTime"] is None
    assert data["queue"]["estimatedWait"] == data["prediction"]["predicted_wait"]


def test_review_pages_keep_totals_and_block_filters(client, auth, client2_email):
    user_id = auth[1]
    other = signup(client, client2_email).json()["user"]["userId"]
    db.put_review("bank_001", user_id, 3, "first")
    db.put_review("bank_001", other, 5, "second")
    first = client.get("/reviews/bank_001?limit=1").json()
    second = client.get("/reviews/bank_001?limit=1&offset=1").json()
    assert first["reviewCount"] == second["reviewCount"] == 2
    assert first["averageRating"] == 4
    assert first["reviews"] + second["reviews"] == client.get("/reviews/bank_001").json()["reviews"]
    db.block(user_id, other)
    result = client.get("/reviews/bank_001?limit=1", headers=headers_for(auth[0])).json()
    assert result["reviews"][0]["userId"] == user_id
    assert client.get("/reviews/bank_001?offset=-1").status_code == 422


def test_slow_read_warning_omits_search_and_coordinates(client, caplog, monkeypatch):
    monkeypatch.setattr(db, "_SLOW_READ_MS", 0)
    db.find_places((13.042, 80.123), 5, text="private search")
    assert "Slow database read find_places" in caplog.text
    assert "private search" not in caplog.text
    assert "13.042" not in caplog.text and "80.123" not in caplog.text
