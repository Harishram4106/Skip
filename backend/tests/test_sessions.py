"""Session lifetime and ownership rules: what ends a session, and what must not."""

import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone

import pytest
from tests.conftest import PASSWORD, headers_for, signup

from app.database import db
from app.services.email_links import _hash_token


def reset_password(client, email, new_password="newpass123"):
    token = uuid.uuid4().hex
    db.put_email_token(_hash_token(token), "reset", email, datetime.now(timezone.utc) + timedelta(minutes=10))
    resp = client.post("/reset-password", json={"token": token, "newPassword": new_password})
    assert resp.status_code == 200


def test_password_reset_ends_existing_sessions(client, email, auth_pair):
    access, refresh, _ = auth_pair
    reset_password(client, email)

    assert client.get("/favorites", headers=headers_for(access)).status_code == 401
    assert client.post("/refresh", json={"refreshToken": refresh}).status_code == 401


def test_sessions_started_after_a_reset_work_and_refresh(client, email, auth_pair):
    reset_password(client, email)
    body = client.post("/login", json={"email": email, "password": "newpass123"}).json()

    assert client.get("/favorites", headers=headers_for(body["token"])).status_code == 200
    renewed = client.post("/refresh", json={"refreshToken": body["refreshToken"]})
    assert renewed.status_code == 200
    assert client.get("/favorites", headers=headers_for(renewed.json()["token"])).status_code == 200


def test_logout_with_dead_access_token_still_revokes_refresh(client, auth_pair):
    _, refresh, _ = auth_pair
    resp = client.post("/logout", headers=headers_for("expired"), json={"refreshToken": refresh})
    assert resp.status_code == 200
    assert client.post("/refresh", json={"refreshToken": refresh}).status_code == 401


def test_logout_without_any_valid_token_rejected(client):
    assert client.post("/logout").status_code == 401
    assert client.post("/logout", json={"refreshToken": "garbage"}).status_code == 401


def test_refresh_is_not_rate_limited(client, auth_pair):
    _, refresh, _ = auth_pair
    for _ in range(10):
        resp = client.post("/refresh", json={"refreshToken": refresh})
        assert resp.status_code == 200
        refresh = resp.json()["refreshToken"]


def test_a_refresh_token_can_only_be_spent_once(client, auth_pair):
    _, refresh, _ = auth_pair
    with ThreadPoolExecutor(6) as pool:
        codes = list(
            pool.map(lambda _: client.post("/refresh", json={"refreshToken": refresh}).status_code, range(6))
        )
    assert sorted(codes) == [200] + [401] * 5


def test_expired_tokens_are_purged_but_live_ones_kept(client):
    from app.services.background import sweep

    now = datetime.now(timezone.utc)
    dead, live = str(uuid.uuid4()), str(uuid.uuid4())
    for jti, at in ((dead, now - timedelta(hours=1)), (live, now + timedelta(hours=1))):
        db.revoke_token(jti, int(at.timestamp()))
        db.put_email_token(jti, "reset", "a@example.com", at)
    sweep()
    for table, column in (("revoked_tokens", "jti"), ("email_tokens", "token_hash")):
        left = db.rows(f"select {column} as id from {table} where {column} = any(%s)", [dead, live])
        assert [r["id"] for r in left] == [live]


def test_rate_limit_separates_callers_behind_a_proxy(client, monkeypatch):
    from app.utils import rate_limit

    monkeypatch.setattr(rate_limit, "_IP_HEADER", "CF-Connecting-IP")

    def login(ip, forged=""):
        headers = {"CF-Connecting-IP": ip, "X-Forwarded-For": forged}
        return client.post("/login", headers=headers, json={"email": "a@b.co", "password": "x"}).status_code

    assert [login("1.1.1.1", forged=str(n)) for n in range(6)] == [401] * 5 + [429]
    assert login("2.2.2.2") == 401


@pytest.mark.parametrize("path", ["/places", "/places/search", "/places/cafe_001"])
def test_browsing_allows_anonymous_but_rejects_a_dead_token(client, path):
    assert client.get(path).status_code == 200
    assert client.get(path, headers=headers_for("expired")).status_code == 401


def test_password_login_to_google_only_account_is_a_plain_401(client, email):
    db.create_user(email, str(uuid.uuid4()), "G", "", google_id=str(uuid.uuid4()))
    resp = client.post("/login", json={"email": email, "password": PASSWORD})
    assert resp.status_code == 401
    assert resp.json()["detail"] == "Wrong email, username or password"


def test_oversized_input_is_a_422_not_a_500(client, auth):
    token, _ = auth
    long_email = "a" * 3000 + "@example.com"
    assert client.post("/login", json={"email": long_email, "password": "x"}).status_code == 422
    assert client.post(
        "/login", json={"email": "a@example.com", "password": "x" * 5000}
    ).status_code == 422
    assert client.post(
        "/reviews/cafe_001", headers=headers_for(token), json={"rating": 5, "comment": "x" * 450_000}
    ).status_code == 422
