import uuid

from app.database import db
from tests.conftest import PASSWORD, signup


def test_signup_success(client, email):
    resp = signup(client, email)
    assert resp.status_code == 200
    body = resp.json()
    assert body["user"]["email"] == email
    assert body["user"]["name"] == "Test User"
    assert body["token"]
    uuid.UUID(body["user"]["userId"])  # raises if not a valid UUID


def test_signup_duplicate_email_rejected(client, email):
    assert signup(client, email).status_code == 200
    resp = signup(client, email)
    assert resp.status_code == 409


def test_signup_weak_password_rejected(client, email):
    resp = signup(client, email, password="abc")
    assert resp.status_code == 400


def test_signup_persists_hashed_password_not_plaintext(client, email):
    signup(client, email)
    item = db.get_user(email)
    assert item["passwordHash"] != PASSWORD
    assert item["passwordHash"].startswith("$2b$")


def test_login_success(client, email):
    signup(client, email)
    resp = client.post("/login", json={"email": email, "password": PASSWORD})
    assert resp.status_code == 200
    assert resp.json()["user"]["email"] == email


def test_login_wrong_password_rejected(client, email):
    signup(client, email)
    resp = client.post("/login", json={"email": email, "password": "wrongpassword"})
    assert resp.status_code == 401


def test_login_rate_limited_after_repeated_attempts(client, email):
    signup(client, email)
    for _ in range(5):
        client.post("/login", json={"email": email, "password": "wrongpassword"})
    resp = client.post("/login", json={"email": email, "password": "wrongpassword"})
    assert resp.status_code == 429


def test_login_nonexistent_email_same_message_as_wrong_password(client, email):
    signup(client, email)
    wrong_pw = client.post("/login", json={"email": email, "password": "wrongpassword"})
    no_such_user = client.post(
        "/login", json={"email": f"nobody-{uuid.uuid4()}@example.com", "password": "whatever"}
    )
    assert wrong_pw.status_code == no_such_user.status_code == 401
    assert wrong_pw.json()["detail"] == no_such_user.json()["detail"]


def test_logout_revokes_token(client, auth):
    token, _ = auth
    headers = {"Authorization": f"Bearer {token}"}
    assert client.post("/logout", headers=headers).status_code == 200
    # A revoked token can no longer authenticate a protected route.
    resp = client.post("/checkin", headers=headers, json={"userId": "irrelevant", "placeId": "cafe_001"})
    assert resp.status_code == 401
