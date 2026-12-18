def test_get_places_returns_seeded_list(client):
    resp = client.get("/places")
    assert resp.status_code == 200
    ids = {p["placeId"] for p in resp.json()}
    assert {"hosp_001", "bank_001", "cafe_001"} <= ids


def test_get_place_404_for_unknown(client):
    assert client.get("/places/nope").status_code == 404


def test_queue_matches_the_place(client):
    place = client.get("/places/bank_001").json()
    queue = client.get("/queue/bank_001").json()
    for key in ("currentQueue", "estimatedWait", "crowdLevel", "recentReportCount", "latestReportAt"):
        assert queue[key] == place[key]


def test_checkin_requires_auth(client):
    resp = client.post("/checkin", json={"userId": "someone", "placeId": "cafe_001"})
    assert resp.status_code == 401


def test_checkin_rejects_mismatched_user_id(client, auth):
    token, _ = auth
    resp = client.post(
        "/checkin",
        headers={"Authorization": f"Bearer {token}"},
        json={"userId": "not-me", "placeId": "cafe_001"},
    )
    assert resp.status_code == 403


def test_checkin_then_checkout_returns_queue_to_original(client, auth):
    token, user_id = auth
    headers = {"Authorization": f"Bearer {token}"}
    before = client.get("/queue/cafe_001").json()["currentQueue"]

    checkin = client.post("/checkin", headers=headers, json={"userId": user_id, "placeId": "cafe_001"})
    assert checkin.status_code == 200
    assert checkin.json()["status"] == "checked_in"
    assert client.get("/queue/cafe_001").json()["currentQueue"] == before + 1

    checkout = client.post("/checkout", headers=headers, json={"userId": user_id, "placeId": "cafe_001"})
    assert checkout.status_code == 200
    assert checkout.json()["status"] == "checked_out"
    assert client.get("/queue/cafe_001").json()["currentQueue"] == before


def test_checkin_404_for_unknown_place(client, auth):
    token, user_id = auth
    resp = client.post(
        "/checkin", headers={"Authorization": f"Bearer {token}"}, json={"userId": user_id, "placeId": "nope"}
    )
    assert resp.status_code == 404


def test_prediction_shape(client):
    resp = client.get("/prediction/hosp_001")
    assert resp.status_code == 200
    body = resp.json()
    assert body["predicted_wait"] > 0
    assert body["crowd_level"] in ("Low", "Moderate", "High")
    assert body["confidence"].endswith(".")
    assert "hospital" in body["reason"]


def test_best_time_returns_12_hour_window_and_correct_minimum(client):
    resp = client.get("/best-time/hosp_001")  # open 24h, so the window is never cut short
    assert resp.status_code == 200
    body = resp.json()
    assert len(body["all_predictions"]) == 12
    waits = [slot["wait"] for slot in body["all_predictions"]]
    assert body["expected_wait"] == min(waits)


def test_analytics_has_expected_keys(client):
    resp = client.get("/analytics")
    assert resp.status_code == 200
    body = resp.json()
    assert body["total_records"] > 0
    assert "hospital" in body["avg_wait_by_place_type"]


def test_health_reports_model_and_analytics_ready(client):
    body = client.get("/health").json()
    assert body["model_loaded"] is True
    assert body["analytics_cached"] is True
    assert body["database"] == "connected"
