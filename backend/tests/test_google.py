"""Google sign-in, with tokens really signed and really checked.

Only Google's key endpoint is replaced, by one serving keys made here.
"""

import time
import uuid

import pytest
from cryptography.hazmat.primitives.asymmetric import rsa
from jose import jwk, jwt

from app.database import db
from app.services import oauth_service
from tests.conftest import PASSWORD, headers_for, signup

CLIENT_ID = "skip-test.apps.googleusercontent.com"


class FakeGoogle:
    def __init__(self):
        self.fetches = 0
        self.rotate()

    def rotate(self):
        self.key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        self.kid = str(uuid.uuid4())

    def token(self, address, sub=None, key=None, **overrides):
        claims = {
            "iss": "https://accounts.google.com", "aud": CLIENT_ID, "sub": sub or str(uuid.uuid4()),
            "email": address, "email_verified": True, "name": "Google Name", "exp": int(time.time()) + 600,
        } | overrides
        claims = {k: v for k, v in claims.items() if v is not None}
        return jwt.encode(claims, jwk.construct(key or self.key, "RS256").to_pem().decode(), "RS256", {"kid": self.kid})

    def get(self, url, **_):
        assert url == oauth_service.GOOGLE_JWKS_URL
        self.fetches += 1
        public = jwk.construct(self.key.public_key(), "RS256").to_dict()
        body = {"keys": [{**public, "kid": self.kid, "use": "sig"}]}

        class Response:
            raise_for_status = staticmethod(lambda: None)
            json = staticmethod(lambda: body)

        return Response()


@pytest.fixture
def google(monkeypatch):
    fake = FakeGoogle()
    monkeypatch.setenv("GOOGLE_CLIENT_ID", CLIENT_ID)
    monkeypatch.setattr(oauth_service, "_keys", {})
    monkeypatch.setattr(oauth_service, "_keys_fetched_at", float("-inf"))
    monkeypatch.setattr(oauth_service.httpx, "get", fake.get)
    return fake


@pytest.fixture
def gmail():
    address = f"t{uuid.uuid4().hex}@gmail.com"
    yield address
    db.run("delete from users where email = %s", address)


def sign_in(client, token):
    return client.post("/auth/google", json={"idToken": token})


def works(client, session):
    return client.get("/favorites", headers=headers_for(session["token"])).status_code == 200


def test_off_until_configured(client):
    assert sign_in(client, "anything").status_code == 501


def test_new_person_gets_a_confirmed_account_without_a_password(client, google, gmail):
    body = sign_in(client, google.token(gmail)).json()
    assert body["user"]["name"] == "Google Name"
    assert (db.get_user(gmail)["emailVerified"], body["user"]["hasPassword"]) == (True, False)
    assert works(client, body)


def test_returning_person_is_recognised_even_after_changing_email(client, google, gmail):
    first = sign_in(client, google.token(gmail, sub=gmail)).json()
    again = sign_in(client, google.token("renamed-" + gmail, sub=gmail)).json()
    assert again["user"]["userId"] == first["user"]["userId"]


@pytest.mark.parametrize(
    "bad",
    [
        {"aud": "some-other-app"},
        {"iss": "https://evil.example.com"},
        {"exp": 1},
        {"exp": None},
        {"email_verified": False},
        {"email_verified": None},
        {"email": None},
    ],
)
def test_bad_claims_are_refused(client, google, gmail, bad):
    assert sign_in(client, google.token(gmail, **bad)).status_code == 401
    assert db.get_user(gmail) is None


def test_forged_tokens_are_refused(client, google, gmail):
    forger = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    unsigned = jwt.encode({"email": gmail}, "secret", "HS256", {"kid": google.kid})
    for token in (google.token(gmail, key=forger), unsigned, "not.a.token", ""):
        assert sign_in(client, token).status_code == 401


def test_survives_google_changing_its_keys(client, google, gmail, monkeypatch):
    sign_in(client, google.token(gmail, sub=gmail))
    google.rotate()
    monkeypatch.setattr(oauth_service, "_keys_fetched_at", oauth_service.time.monotonic() - 61)
    assert sign_in(client, google.token(gmail, sub=gmail)).status_code == 200
    assert google.fetches == 2


def test_made_up_key_ids_do_not_hammer_google(client, google, gmail):
    for _ in range(4):
        google.kid = str(uuid.uuid4())
        sign_in(client, google.token(gmail))
    assert google.fetches == 1


# ─── Linking to an account that already exists ────────────────────────────────

def test_links_a_confirmed_account_and_keeps_its_password(client, google, gmail):
    mine = signup(client, gmail, name="My Name").json()
    db.mark_email_verified(gmail)
    linked = sign_in(client, google.token(gmail)).json()
    assert linked["user"]["userId"] == mine["user"]["userId"]
    assert linked["user"]["name"] == "My Name"
    assert works(client, mine)
    assert client.post("/login", json={"email": gmail, "password": PASSWORD}).status_code == 200


def test_whoever_squatted_on_an_address_is_locked_out(client, google, gmail):
    """Someone signs up with your address first, then you arrive with Google."""
    squatter = signup(client, gmail, name="Squatter").json()
    owner = sign_in(client, google.token(gmail)).json()
    assert owner["user"]["name"] == "Google Name"
    assert works(client, owner)
    assert not works(client, squatter)
    assert client.post("/refresh", json={"refreshToken": squatter["refreshToken"]}).status_code == 401
    assert client.post("/login", json={"email": gmail, "password": PASSWORD}).status_code == 401


def test_addresses_google_does_not_run_are_not_linked(client, google, email):
    """Google checked example.com once, long ago. It can't say who owns it now."""
    mine = signup(client, email).json()
    refused = sign_in(client, google.token(email))
    assert refused.status_code == 409
    assert works(client, mine)
    assert sign_in(client, google.token(email, hd="example.com")).status_code == 200


def test_a_reassigned_work_address_does_not_inherit_the_old_account(client, google, email):
    sign_in(client, google.token(email, sub="old-" + email, hd="example.com"))
    assert sign_in(client, google.token(email, sub="new-" + email, hd="example.com")).status_code == 409


def test_google_only_account_can_be_deleted(client, google, gmail):
    session = sign_in(client, google.token(gmail, sub=gmail)).json()
    assert client.post("/delete-account", json={"email": gmail, "password": ""}).status_code == 401
    assert client.post("/delete-account", json={"idToken": google.token(gmail)}).status_code == 401  # someone else
    assert client.post("/delete-account", json={"idToken": google.token(gmail, sub=gmail)}).status_code == 200
    assert not works(client, session)


def test_google_only_account_changes_email_by_confirming_with_google(client, google, gmail):
    h = headers_for(sign_in(client, google.token(gmail, sub=gmail)).json()["token"])

    def ask(**proof):
        return client.post("/me/email", headers=h, json={"newEmail": f"x{gmail}", **proof}).status_code

    assert ask() == 403
    assert ask(password="") == 403
    assert ask(idToken=google.token(gmail)) == 403  # someone else's
    assert ask(idToken=google.token(gmail, sub=gmail)) == 200
