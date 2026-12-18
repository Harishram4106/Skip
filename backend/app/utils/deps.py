from fastapi import Depends, Header, HTTPException

from app.database import db
from app.services.auth_service import must_confirm_email
from app.utils.security import decode_access_token


def decode_bearer(authorization: str | None) -> dict | None:
    """Returns the token payload, or None if the header is absent/unusable."""
    if not authorization or not authorization.startswith("Bearer "):
        return None
    try:
        payload = decode_access_token(authorization[len("Bearer "):])
    except ValueError:
        return None
    if not db.is_token_live(payload["jti"], payload["sub"], payload.get("ver", 0)):
        return None
    return {
        "user_id": payload["sub"],
        "email": payload["email"],
        "jti": payload["jti"],
        "exp": payload["exp"],
    }


def get_current_user(authorization: str = Header(None)) -> dict:
    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(status_code=401, detail="Missing bearer token")

    user = decode_bearer(authorization)
    if user is None:
        raise HTTPException(status_code=401, detail="Invalid, expired, or revoked token")
    return user


def get_optional_user(authorization: str = Header(None)) -> dict | None:
    """Anonymous if no token is sent; otherwise the token must be valid.

    Used by browse endpoints so a signed-in user gets per-user fields such as
    `isFavorite` without locking anonymous callers out of the place list. A dead
    token is a 401, not anonymous: that is the client's cue to refresh.
    """
    return get_current_user(authorization) if authorization else None


def get_verified_user(user: dict = Depends(get_current_user)) -> dict:
    """For anything other people see. Otherwise one person could sign up with made-up
    addresses and outvote everyone's reports.
    """
    account = db.get_user_by_id(user["user_id"])
    if account["suspended"]:
        raise HTTPException(status_code=403, detail="Your account can no longer post in Skip")
    if must_confirm_email(account):
        raise HTTPException(
            status_code=403,
            detail="Confirm your email first. Use the link we sent you, or get a new one in Profile",
        )
    return user
