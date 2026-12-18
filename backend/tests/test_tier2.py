"""Tier 2: place metadata, favorites, search, reviews, crowd reports, LLM explanations."""

from datetime import datetime, timezone

import pytest

from app.database import db
from tests.conftest import headers_for, signup


# ─── Place metadata ───────────────────────────────────────────────────────────

def test_places_expose_contact_and_hours(client):
    place = client.get("/places/cafe_001").json()
    assert place["phone"]
    assert place["openingHours"] == "07:00-19:00"
    assert place["hoursListed"] is True


# ─── Favorites ────────────────────────────────────────────────────────────────

def test_favorite_roundtrip(client, auth):
    token, _ = auth
    h = headers_for(token)
    assert client.post("/favorites/cafe_001", headers=h).status_code == 200
    assert [p["placeId"] for p in client.get("/favorites", headers=h).json()] == ["cafe_001"]

    client.delete("/favorites/cafe_001", headers=h)
    assert client.get("/favorites", headers=h).json() == []


def test_favoriting_is_idempotent(client, auth):
    token, _ = auth
    h = headers_for(token)
    client.post("/favorites/cafe_001", headers=h)
    client.post("/favorites/cafe_001", headers=h)
    assert len(client.get("/favorites", headers=h).json()) == 1
    client.delete("/favorites/cafe_001", headers=h)


def test_favorite_unknown_place_404s(client, auth):
    token, _ = auth
    assert client.post("/favorites/nope", headers=headers_for(token)).status_code == 404


def test_is_favorite_is_per_user_and_false_when_anonymous(client, auth, client2_email):
    token, _ = auth
    h = headers_for(token)
    client.post("/favorites/cafe_001", headers=h)

    mine = {p["placeId"]: p["isFavorite"] for p in client.get("/places", headers=h).json()}
    assert mine["cafe_001"] is True

    anon = {p["placeId"]: p["isFavorite"] for p in client.get("/places").json()}
    assert anon["cafe_001"] is False

    other = signup(client, client2_email).json()["token"]
    theirs = {p["placeId"]: p["isFavorite"] for p in client.get("/places", headers=headers_for(other)).json()}
    assert theirs["cafe_001"] is False

    client.delete("/favorites/cafe_001", headers=h)


def test_favorites_require_auth(client):
    assert client.get("/favorites").status_code == 401


# ─── Search ───────────────────────────────────────────────────────────────────

def test_search_route_is_not_shadowed_by_place_id(client):
    """/places/search must not be parsed as a place called 'search'."""
    resp = client.get("/places/search")
    assert resp.status_code == 200
    assert "items" in resp.json()


def test_search_matches_name_type_and_address(client):
    assert client.get("/places/search?q=coffee").json()["total"] == 1
    assert client.get("/places/search?q=hospital").json()["total"] >= 1
    assert client.get("/places/search?q=Broadway").json()["total"] == 1


def test_search_is_case_insensitive(client):
    assert client.get("/places/search?q=COFFEE").json()["total"] == 1


def test_search_filters_by_type(client):
    body = client.get("/places/search?type=bank").json()
    assert body["total"] == 1
    assert body["items"][0]["type"] == "bank"


def test_search_sorts_shortest_wait_first_with_closed_places_last(client):
    order = [(not p["isOpen"], p["estimatedWait"]) for p in client.get("/places/search").json()["items"]]
    assert order == sorted(order)


def test_search_pagination_partitions_results_without_overlap(client):
    total = client.get("/places/search").json()["total"]
    page1 = client.get("/places/search?limit=2&offset=0").json()
    page2 = client.get("/places/search?limit=2&offset=2").json()

    assert page1["total"] == page2["total"] == total
    ids1 = {p["placeId"] for p in page1["items"]}
    ids2 = {p["placeId"] for p in page2["items"]}
    assert not (ids1 & ids2)
    assert len(ids1 | ids2) == total


def test_search_rejects_bad_sort_and_limit(client):
    assert client.get("/places/search?sort=bogus").status_code == 422
    assert client.get("/places/search?limit=0").status_code == 422
    assert client.get("/places/search?offset=-1").status_code == 422


def test_search_no_match_returns_empty_not_error(client):
    body = client.get("/places/search?q=zzzznotathing").json()
    assert body["total"] == 0 and body["items"] == []


# ─── Reviews ──────────────────────────────────────────────────────────────────

def test_review_updates_place_aggregate(client, auth):
    token, _ = auth
    client.post("/reviews/bank_001", headers=headers_for(token), json={"rating": 4, "comment": "ok"})

    reviews = client.get("/reviews/bank_001").json()
    assert reviews["reviewCount"] >= 1
    place = client.get("/places/bank_001").json()
    assert place["reviewCount"] == reviews["reviewCount"]
    assert place["rating"] == reviews["averageRating"]


def test_second_review_by_same_user_overwrites_rather_than_duplicating(client, auth):
    """Reviews are keyed (placeId, userId) - re-reviewing must not double-count."""
    token, _ = auth
    h = headers_for(token)
    client.post("/reviews/hosp_001", headers=h, json={"rating": 5})
    first = client.get("/reviews/hosp_001").json()

    client.post("/reviews/hosp_001", headers=h, json={"rating": 1})
    second = client.get("/reviews/hosp_001").json()

    assert second["reviewCount"] == first["reviewCount"]
    assert second["averageRating"] != first["averageRating"]


def test_review_rating_must_be_1_to_5(client, auth):
    token, _ = auth
    h = headers_for(token)
    assert client.post("/reviews/cafe_001", headers=h, json={"rating": 0}).status_code == 422
    assert client.post("/reviews/cafe_001", headers=h, json={"rating": 6}).status_code == 422


def test_review_requires_auth_and_valid_place(client, auth):
    token, _ = auth
    assert client.post("/reviews/cafe_001", json={"rating": 5}).status_code == 401
    assert client.post("/reviews/nope", headers=headers_for(token), json={"rating": 5}).status_code == 404


# ─── Crowd reports ────────────────────────────────────────────────────────────

def test_report_is_recorded_and_averaged(client, auth):
    token, _ = auth
    h = headers_for(token)
    client.post("/reports", headers=h, json={"placeId": "bank_001", "waitMinutes": 20})

    body = client.get("/reports/bank_001").json()
    assert body["reportCount"] >= 1
    assert body["averageReportedWait"] is not None


def test_report_becomes_training_data(client, auth):
    """A user-reported wait is ground truth - the model must be able to learn from it."""
    before = len(db.training_rows())
    client.post("/reports", headers=headers_for(auth[0]), json={"placeId": "cafe_001", "waitMinutes": 17})
    assert len(db.training_rows()) == before + 1


def test_report_validation_and_auth(client, auth):
    token, _ = auth
    h = headers_for(token)
    assert client.post("/reports", headers=h, json={"placeId": "cafe_001", "waitMinutes": -1}).status_code == 422
    assert client.post("/reports", headers=h, json={"placeId": "nope", "waitMinutes": 5}).status_code == 404
    assert client.post("/reports", json={"placeId": "cafe_001", "waitMinutes": 5}).status_code == 401


def test_reports_listed_newest_first(client, auth):
    token, _ = auth
    h = headers_for(token)
    client.post("/reports", headers=h, json={"placeId": "hosp_001", "waitMinutes": 5})
    client.post("/reports", headers=h, json={"placeId": "hosp_001", "waitMinutes": 45})

    timestamps = [r["timestamp"] for r in client.get("/reports/hosp_001").json()["reports"]]
    assert timestamps == sorted(timestamps, reverse=True)


# ─── LLM explanations ─────────────────────────────────────────────────────────

def test_predictions_work_with_llm_disabled(client):
    """The templated reason must still be returned when no API key is set."""
    from app.ai import explanation

    assert explanation.is_enabled() is False
    body = client.get("/prediction/cafe_001").json()
    assert body["reason"]
    assert "cafe" in body["reason"]


def test_llm_failure_falls_back_silently(client, monkeypatch):
    """A broken/slow Gemini call must never break a prediction."""
    from app.ai import explanation

    monkeypatch.setenv("GEMINI_API_KEY", "test-key")
    explanation._cache.clear()

    def boom(*args, **kwargs):
        raise RuntimeError("network down")

    monkeypatch.setattr(explanation.httpx, "post", boom)
    assert explanation.explain("X", "cafe", 3, 10, "Low", datetime.now(timezone.utc)) is None

    body = client.get("/prediction/cafe_001").json()
    assert body["reason"]  # templated fallback still present


def test_llm_text_is_never_reused_for_another_place_or_wait(client, monkeypatch):
    from app.ai import explanation

    monkeypatch.setenv("GEMINI_API_KEY", "test-key")
    explanation._cache.clear()

    class Echo:
        def __init__(self, prompt):
            self.prompt = prompt

        def raise_for_status(self):
            pass

        def json(self):
            return {"candidates": [{"content": {"parts": [{"text": self.prompt}]}}]}

    monkeypatch.setattr(
        explanation.httpx, "post", lambda *a, **k: Echo(k["json"]["contents"][0]["parts"][0]["text"])
    )
    now = datetime.now(timezone.utc)
    assert "Alpha" in explanation.explain("Alpha", "cafe", 3, 10, "Low", now)
    assert "Beta" in explanation.explain("Beta", "cafe", 3, 10, "Low", now)
    assert "12 minutes" in explanation.explain("Beta", "cafe", 3, 12, "Low", now)
    explanation._cache.clear()


def test_llm_result_is_cached_per_bucket(client, monkeypatch):
    """Repeated views of the same place/hour must not each cost an API call."""
    from app.ai import explanation

    monkeypatch.setenv("GEMINI_API_KEY", "test-key")
    explanation._cache.clear()
    calls = []

    class FakeResponse:
        def raise_for_status(self):
            pass

        def json(self):
            return {"candidates": [{"content": {"parts": [{"text": "Busy morning rush."}]}}]}

    def fake_post(*args, **kwargs):
        calls.append(1)
        return FakeResponse()

    monkeypatch.setattr(explanation.httpx, "post", fake_post)
    now = datetime.now(timezone.utc)
    first = explanation.explain("Cafe", "cafe", 3, 10, "Low", now)
    second = explanation.explain("Cafe", "cafe", 3, 10, "Low", now)

    assert first == second == "Busy morning rush."
    assert len(calls) == 1

    explanation._cache.clear()


def test_health_reports_llm_flag(client):
    assert client.get("/health").json()["llm_explanations"] is False
