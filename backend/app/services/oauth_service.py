"""Google Sign-In: check an ID token and find, create or link a Skip account.

Off until GOOGLE_CLIENT_ID is set.
"""

import logging
import os
import time
import uuid

import httpx
from fastapi import HTTPException
from jose import jwt

from app.database import db
from app.schemas.user import AuthResponse
from app.services.auth_service import signed_in

log = logging.getLogger(__name__)

GOOGLE_JWKS_URL = "https://www.googleapis.com/oauth2/v3/certs"
GOOGLE_ISSUERS = ("accounts.google.com", "https://accounts.google.com")

_keys: dict[str, dict] = {}
_keys_fetched_at = float("-inf")


def is_enabled() -> bool:
    return bool(os.getenv("GOOGLE_CLIENT_ID"))


def _signing_key(key_id: str) -> dict:
    """Google's public key with this id.

    Google replaces its keys every few weeks, so an unknown id means ours are out of
    date. Refetched at most once a minute, or made-up ids would hammer Google.
    """
    global _keys, _keys_fetched_at
    if key_id not in _keys and time.monotonic() - _keys_fetched_at > 60:
        response = httpx.get(GOOGLE_JWKS_URL, timeout=5)
        response.raise_for_status()
        _keys = {key["kid"]: key for key in response.json()["keys"]}
        _keys_fetched_at = time.monotonic()
    return _keys[key_id]


def verify_id_token(id_token: str) -> dict:
    """The token's claims, or a 401 unless Google issued it to this app."""
    if not is_enabled():
        raise HTTPException(status_code=501, detail="Google sign-in isn't available right now")
    try:
        claims = jwt.decode(
            id_token,
            _signing_key(jwt.get_unverified_header(id_token)["kid"]),
            algorithms=["RS256"],
            audience=os.environ["GOOGLE_CLIENT_ID"],
            issuer=GOOGLE_ISSUERS,
            options={"verify_at_hash": False, "require_exp": True, "require_sub": True},
        )
    except httpx.HTTPError:
        log.exception("Couldn't fetch Google's signing keys")
        raise HTTPException(status_code=503, detail="Couldn't reach Google. Please try again")
    except Exception as e:
        log.warning("Google ID token rejected: %s", type(e).__name__)
        raise HTTPException(status_code=401, detail="Google sign-in failed. Please try again")

    if not claims.get("email") or claims.get("email_verified") is not True:
        raise HTTPException(status_code=401, detail="Your Google account has no confirmed email")
    return claims


def _google_runs_mailbox(claims: dict) -> bool:
    """Whether Google can vouch for who owns this address today.

    True for Gmail and Workspace (`hd`). For any other address Google only checked
    once, when the Google account was made, and it may have changed hands since.
    """
    return claims["email"].lower().endswith("@gmail.com") or bool(claims.get("hd"))


def sign_in_with_google(id_token: str) -> AuthResponse:
    claims = verify_id_token(id_token)
    google_id, email = claims["sub"], claims["email"].strip().lower()
    name = (claims.get("name") or email.split("@")[0])[:100]
    vouched = _google_runs_mailbox(claims)

    # By Google's permanent id first: people can change the email on a Google account.
    user = (
        db.get_user_by_google_id(google_id)
        or db.create_user(email, str(uuid.uuid4()), name, "", google_id, email_verified=vouched)
        or (db.link_google(email, google_id, name) if vouched else None)
    )
    if user is None:
        raise HTTPException(
            status_code=409,
            detail="There's already a Skip account with this email. Sign in with its password instead",
        )
    return signed_in(user, "Signed in with Google")
