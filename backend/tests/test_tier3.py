"""Tier 3: distance/location, password reset, Google OAuth."""

import pytest

from app.services import places_service
from tests.conftest import headers_for, signup

# Times Square -> the seeded Financial District places.
NYC_LAT, NYC_LNG = 40.7580, -73.9855


# ─── Distance & nearest-first ─────────────────────────────────────────────────

def test_haversine_matches_known_distance():
    """NYC -> LA is ~3936 km; allow 1% for earth-radius rounding."""
    km = places_service.haversine_km(40.7128, -74.0060, 34.0522, -118.2437)
    assert 3900 < km < 3980


def test_haversine_is_zero_for_same_point():
    assert places_service.haversine_km(40.0, -74.0, 40.0, -74.0) == pytest.approx(0, abs=1e-6)


def test_haversine_is_symmetric():
    a = places_service.haversine_km(40.7, -74.0, 41.9, -87.6)
    b = places_service.haversine_km(41.9, -87.6, 40.7, -74.0)
    assert a == pytest.approx(b)


def test_places_include_distance_when_coords_given(client):
    places = client.get(f"/places?lat={NYC_LAT}&lng={NYC_LNG}").json()
    assert all(p["distanceKm"] is not None and p["distanceKm"] > 0 for p in places)


def test_places_omit_distance_without_coords(client):
    assert all(p["distanceKm"] is None for p in client.get("/places").json())


@pytest.mark.parametrize("lat,lng", [(999, 0), (0, 999), (91, 0), (0, -181)])
def test_out_of_range_coords_are_ignored_not_fatal(client, lat, lng):
    places = client.get(f"/places?lat={lat}&lng={lng}").json()
    assert all(p["distanceKm"] is None for p in places)


def test_sort_near_orders_by_distance(client):
    body = client.get(f"/places/search?sort=near&lat={NYC_LAT}&lng={NYC_LNG}").json()
    distances = [p["distanceKm"] for p in body["items"]]
    assert distances == sorted(distances)


def test_sort_near_without_coords_falls_back_instead_of_erroring(client):
    """'Nearest' is meaningless with no origin - fall back rather than 500."""
    resp = client.get("/places/search?sort=near")
    assert resp.status_code == 200
    # Each request has its own estimate timestamp. Compare the actual ordering.
    expected = client.get("/places/search?sort=queue").json()["items"]
    assert [p["placeId"] for p in resp.json()["items"]] == [p["placeId"] for p in expected]


# ─── Password reset ───────────────────────────────────────────────────────────

def _latest_token(caplog) -> str:
    for record in reversed(caplog.records):
        if "/reset-password#" in record.getMessage():
            return record.getMessage().split("/reset-password#")[1].split()[0]
    raise AssertionError("No reset link was logged")


def test_forgot_password_response_is_identical_for_unknown_email(client, email):
    signup(client, email)
    known = client.post("/forgot-password", json={"email": email})
    unknown = client.post("/forgot-password", json={"email": "definitely-not-here@example.com"})
    assert known.status_code == unknown.status_code == 200
    assert known.json() == unknown.json()


def test_reset_password_changes_the_password(client, email, caplog):
    import logging

    signup(client, email, password="originalpass")
    with caplog.at_level(logging.WARNING):
        client.post("/forgot-password", json={"email": email})
    token = _latest_token(caplog)

    assert client.post(
        "/reset-password", json={"token": token, "newPassword": "replacementpass"}
    ).status_code == 200

    assert client.post("/login", json={"email": email, "password": "originalpass"}).status_code == 401
    assert client.post("/login", json={"email": email, "password": "replacementpass"}).status_code == 200


def test_reset_token_is_single_use(client, email, caplog):
    import logging

    signup(client, email)
    with caplog.at_level(logging.WARNING):
        client.post("/forgot-password", json={"email": email})
    token = _latest_token(caplog)

    assert client.post("/reset-password", json={"token": token, "newPassword": "firstreset"}).status_code == 200
    second = client.post("/reset-password", json={"token": token, "newPassword": "secondreset"})
    assert second.status_code == 400


def test_expired_reset_token_rejected_before_it_is_purged(client, email, caplog):
    import logging

    from app.database import db
    from app.services.email_links import _hash_token

    signup(client, email)
    with caplog.at_level(logging.WARNING):
        client.post("/forgot-password", json={"email": email})
    token = _latest_token(caplog)

    db.run("update email_tokens set expires_at = now() where token_hash = %s", _hash_token(token))
    resp = client.post("/reset-password", json={"token": token, "newPassword": "afterexpiry"})
    assert resp.status_code == 400


def test_reset_token_is_stored_hashed_not_plaintext(client, email, caplog):
    """A leak of this table must not yield usable reset links."""
    import logging

    from app.database import db
    from app.services.email_links import _hash_token

    signup(client, email)
    with caplog.at_level(logging.WARNING):
        client.post("/forgot-password", json={"email": email})
    token = _latest_token(caplog)

    stored = [r["tokenHash"] for r in db.rows("select * from email_tokens where email = %s and purpose = 'reset'", email)]
    assert stored == [_hash_token(token)]


def test_reset_rejects_weak_password(client):
    assert client.post("/reset-password", json={"token": "x", "newPassword": "abc"}).status_code == 400


def test_reset_rejects_unknown_token(client):
    resp = client.post("/reset-password", json={"token": "not-a-real-token", "newPassword": "goodpassword"})
    assert resp.status_code == 400


def test_health_reports_unconfigured_integrations(client):
    body = client.get("/health").json()
    assert body["email_delivery"] is False
    assert body["google_sign_in"] is False
