"""Refresh-token lifecycle: rotation, type separation, revocation."""

from tests.conftest import headers_for


def test_signup_and_login_both_return_a_refresh_token(client, email):
    from tests.conftest import PASSWORD, signup

    assert signup(client, email).json()["refreshToken"]
    assert client.post("/login", json={"email": email, "password": PASSWORD}).json()["refreshToken"]


def test_refresh_returns_working_access_token(client, auth_pair):
    _, refresh_token, _ = auth_pair
    resp = client.post("/refresh", json={"refreshToken": refresh_token})
    assert resp.status_code == 200

    new_access = resp.json()["token"]
    assert client.get("/checkins/active", headers=headers_for(new_access)).status_code == 200


def test_refresh_rotates_old_token_out(client, auth_pair):
    """A refresh token is single-use, so a stolen one dies on next legitimate use."""
    _, refresh_token, _ = auth_pair
    first = client.post("/refresh", json={"refreshToken": refresh_token})
    assert first.status_code == 200

    replay = client.post("/refresh", json={"refreshToken": refresh_token})
    assert replay.status_code == 401


def test_refresh_token_rejected_as_access_token(client, auth_pair):
    """Type confusion guard: a 30-day refresh token must not open protected routes."""
    _, refresh_token, _ = auth_pair
    assert client.get("/checkins/active", headers=headers_for(refresh_token)).status_code == 401


def test_access_token_rejected_as_refresh_token(client, auth_pair):
    access_token, _, _ = auth_pair
    assert client.post("/refresh", json={"refreshToken": access_token}).status_code == 401


def test_garbage_refresh_token_rejected(client):
    assert client.post("/refresh", json={"refreshToken": "not-a-jwt"}).status_code == 401


def test_logout_revokes_refresh_token_too(client, auth_pair):
    """Signing out must not leave a usable 30-day refresh token behind."""
    access_token, refresh_token, _ = auth_pair
    assert client.post(
        "/logout", headers=headers_for(access_token), json={"refreshToken": refresh_token}
    ).status_code == 200

    assert client.post("/refresh", json={"refreshToken": refresh_token}).status_code == 401


def test_logout_without_refresh_token_still_revokes_access(client, auth_pair):
    access_token, _, _ = auth_pair
    assert client.post("/logout", headers=headers_for(access_token)).status_code == 200
    assert client.get("/checkins/active", headers=headers_for(access_token)).status_code == 401
