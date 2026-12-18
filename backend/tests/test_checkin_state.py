"""The check-in state machine: one open check-in per user, queue integrity."""

from concurrent.futures import ThreadPoolExecutor

from app.database import db
from app.services import places_service
from tests.conftest import headers_for, signup


def queue_of(client, place_id="cafe_001"):
    return client.get(f"/queue/{place_id}").json()["currentQueue"]


def test_double_checkin_rejected_and_queue_only_moves_once(client, auth):
    """The core integrity guarantee: spamming check-in cannot inflate the queue."""
    token, user_id = auth
    h = headers_for(token)
    before = queue_of(client)

    first = client.post("/checkin", headers=h, json={"userId": user_id, "placeId": "cafe_001"})
    assert first.status_code == 200

    for _ in range(5):
        repeat = client.post("/checkin", headers=h, json={"userId": user_id, "placeId": "cafe_001"})
        assert repeat.status_code == 409

    assert queue_of(client) == before + 1


def test_cannot_checkin_elsewhere_while_open(client, auth):
    token, user_id = auth
    h = headers_for(token)
    assert client.post("/checkin", headers=h, json={"userId": user_id, "placeId": "cafe_001"}).status_code == 200

    bank_before = queue_of(client, "bank_001")
    resp = client.post("/checkin", headers=h, json={"userId": user_id, "placeId": "bank_001"})
    assert resp.status_code == 409
    assert "Corner Coffee" in resp.json()["detail"]
    assert queue_of(client, "bank_001") == bank_before


def test_checkout_without_open_checkin_rejected(client, auth):
    token, user_id = auth
    resp = client.post(
        "/checkout", headers=headers_for(token), json={"userId": user_id, "placeId": "cafe_001"}
    )
    assert resp.status_code == 409


def test_checkout_at_wrong_place_rejected(client, auth):
    token, user_id = auth
    h = headers_for(token)
    client.post("/checkin", headers=h, json={"userId": user_id, "placeId": "cafe_001"})

    bank_before = queue_of(client, "bank_001")
    resp = client.post("/checkout", headers=h, json={"userId": user_id, "placeId": "bank_001"})
    assert resp.status_code == 409
    # The wrong place's queue must not be decremented by a rejected checkout.
    assert queue_of(client, "bank_001") == bank_before


def test_double_checkout_rejected(client, auth):
    token, user_id = auth
    h = headers_for(token)
    before = queue_of(client)
    client.post("/checkin", headers=h, json={"userId": user_id, "placeId": "cafe_001"})
    assert client.post("/checkout", headers=h, json={"userId": user_id, "placeId": "cafe_001"}).status_code == 200
    assert client.post("/checkout", headers=h, json={"userId": user_id, "placeId": "cafe_001"}).status_code == 409
    # Queue back to the starting value, not below it.
    assert queue_of(client) == before


def test_checkin_checkout_cycle_is_queue_neutral(client, auth):
    token, user_id = auth
    h = headers_for(token)
    before = queue_of(client)
    for _ in range(3):
        client.post("/checkin", headers=h, json={"userId": user_id, "placeId": "cafe_001"})
        client.post("/checkout", headers=h, json={"userId": user_id, "placeId": "cafe_001"})
    assert queue_of(client) == before


def test_active_endpoint_reflects_state(client, auth):
    token, user_id = auth
    h = headers_for(token)

    assert client.get("/checkins/active", headers=h).json()["active"] is False

    client.post("/checkin", headers=h, json={"userId": user_id, "placeId": "cafe_001"})
    active = client.get("/checkins/active", headers=h).json()
    assert active["active"] is True
    assert active["placeId"] == "cafe_001"

    client.post("/checkout", headers=h, json={"userId": user_id, "placeId": "cafe_001"})
    assert client.get("/checkins/active", headers=h).json()["active"] is False


def test_history_records_both_sides_newest_first(client, auth):
    token, user_id = auth
    h = headers_for(token)
    client.post("/checkin", headers=h, json={"userId": user_id, "placeId": "cafe_001"})
    client.post("/checkout", headers=h, json={"userId": user_id, "placeId": "cafe_001"})

    history = client.get("/checkins/me", headers=h).json()
    assert [h_["status"] for h_ in history[:2]] == ["checked_out", "checked_in"]
    assert all(h_["userId"] == user_id for h_ in history)
    assert history[0]["placeName"] == "Corner Coffee"


def test_history_requires_auth(client):
    assert client.get("/checkins/me").status_code == 401


def test_sweeper_expires_abandoned_checkin_and_frees_queue(client, auth):
    """An abandoned check-in must be reclaimed, or queue counts drift up forever."""
    token, user_id = auth
    h = headers_for(token)
    before = queue_of(client)
    client.post("/checkin", headers=h, json={"userId": user_id, "placeId": "cafe_001"})
    assert queue_of(client) == before + 1

    # Force the open check-in to look expired, then run the sweeper directly.
    db.run("update active_checkins set expires_at = now() where user_id = %s", user_id)

    from app.services.background import sweep_expired_checkins

    assert sweep_expired_checkins() >= 1

    assert queue_of(client) == before
    assert db.get_active_checkin(user_id) is None
    # And the user can check in again afterwards.
    assert client.post("/checkin", headers=h, json={"userId": user_id, "placeId": "cafe_001"}).status_code == 200
    client.post("/checkout", headers=h, json={"userId": user_id, "placeId": "cafe_001"})


def test_closing_one_checkin_twice_only_frees_one_spot(client, auth, client2_email):
    """Two sweepers, or a sweeper racing a checkout, hold the same stale record."""
    token, user_id = auth
    other = signup(client, client2_email).json()
    before = queue_of(client)
    for t, uid in ((token, user_id), (other["token"], other["user"]["userId"])):
        client.post("/checkin", headers=headers_for(t), json={"userId": uid, "placeId": "cafe_001"})

    stale = db.get_active_checkin(user_id)
    places_service.expire_checkin(stale)
    places_service.expire_checkin(stale)
    assert queue_of(client) == before + 1  # the other person is still in line

    # A stale record must not close a newer check-in by the same user either.
    client.post("/checkin", headers=headers_for(token), json={"userId": user_id, "placeId": "cafe_001"})
    places_service.expire_checkin(stale)
    assert db.get_active_checkin(user_id) is not None
    assert queue_of(client) == before + 2

    places_service.expire_checkin(db.get_active_checkin(other["user"]["userId"]))


def test_simultaneous_checkouts_free_one_spot(client, auth, monkeypatch):
    token, user_id = auth
    body = {"userId": user_id, "placeId": "cafe_001"}
    before = queue_of(client)
    client.post("/checkin", headers=headers_for(token), json=body)

    # Both requests read the open check-in before either one closes it.
    stale = db.get_active_checkin(user_id)
    monkeypatch.setattr(db, "get_active_checkin", lambda _: stale)
    codes = [client.post("/checkout", headers=headers_for(token), json=body).status_code for _ in range(2)]
    assert codes == [200, 409]
    assert queue_of(client) == before


def test_expired_checkins_leave_the_queue_without_waiting_for_the_sweeper(client, auth):
    """The sweeper can't run while a free host is asleep."""
    token, user_id = auth
    before = queue_of(client)
    client.post("/checkin", headers=headers_for(token), json={"userId": user_id, "placeId": "cafe_001"})
    db.run("update active_checkins set expires_at = now() where user_id = %s", user_id)
    assert queue_of(client) == before


def test_parallel_checkins_open_only_one(client, auth):
    """Real threads against the real database, not a simulated race."""
    token, user_id = auth
    before = queue_of(client)

    def check_in(place_id):
        return client.post(
            "/checkin", headers=headers_for(token), json={"userId": user_id, "placeId": place_id}
        ).status_code

    with ThreadPoolExecutor(8) as pool:
        codes = list(pool.map(check_in, ["cafe_001"] * 8))
    assert sorted(codes) == [200] + [409] * 7
    assert queue_of(client) == before + 1
    assert len(client.get("/checkins/me", headers=headers_for(token)).json()) == 1


def test_sweeper_writes_auto_checkout_history(client, auth):
    token, user_id = auth
    h = headers_for(token)
    client.post("/checkin", headers=h, json={"userId": user_id, "placeId": "cafe_001"})

    db.run("update active_checkins set expires_at = now() where user_id = %s", user_id)
    from app.services.background import sweep_expired_checkins

    sweep_expired_checkins()

    statuses = [h_["status"] for h_ in client.get("/checkins/me", headers=h).json()]
    assert "auto_checked_out" in statuses
