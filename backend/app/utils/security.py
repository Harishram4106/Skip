import os
import re
import uuid
from datetime import datetime, timedelta, timezone

from jose import JWTError, jwt
from passlib.context import CryptContext

EMAIL_RE = re.compile(r"^[^@\s]+@[^@\s]+\.[^@\s]+$")

JWT_ALGORITHM = "HS256"
JWT_EXPIRE_MINUTES = int(os.getenv("JWT_EXPIRE_MINUTES", "1440"))
REFRESH_EXPIRE_MINUTES = int(os.getenv("REFRESH_EXPIRE_MINUTES", str(60 * 24 * 30)))

ACCESS_TOKEN_TYPE = "access"
REFRESH_TOKEN_TYPE = "refresh"

_pwd_context = CryptContext(schemes=["bcrypt"], deprecated="auto")


def is_valid_email(email: str) -> bool:
    return bool(EMAIL_RE.match(email))


def hash_password(password: str) -> str:
    return _pwd_context.hash(password)


def verify_password(password: str, password_hash: str) -> bool:
    return _pwd_context.verify(password, password_hash)


def jwt_secret() -> str:
    secret = os.getenv("JWT_SECRET_KEY")
    if not secret:
        raise RuntimeError("JWT_SECRET_KEY is not set (check backend/.env)")
    return secret


def _create_token(
    user_id: str, email: str, session_version: int, token_type: str, expire_minutes: int
) -> str:
    expire = datetime.now(timezone.utc) + timedelta(minutes=expire_minutes)
    payload = {
        "sub": user_id,
        "email": email,
        "exp": expire,
        "jti": str(uuid.uuid4()),
        "type": token_type,
        "ver": session_version,
    }
    return jwt.encode(payload, jwt_secret(), algorithm=JWT_ALGORITHM)


def create_access_token(user_id: str, email: str, session_version: int) -> str:
    return _create_token(user_id, email, session_version, ACCESS_TOKEN_TYPE, JWT_EXPIRE_MINUTES)


def create_refresh_token(user_id: str, email: str, session_version: int) -> str:
    return _create_token(user_id, email, session_version, REFRESH_TOKEN_TYPE, REFRESH_EXPIRE_MINUTES)


def decode_token(token: str, expected_type: str) -> dict:
    """Decode and verify a token, rejecting the wrong token type.

    The type check is what stops a long-lived refresh token from being replayed
    as an access token against protected routes.
    """
    try:
        payload = jwt.decode(token, jwt_secret(), algorithms=[JWT_ALGORITHM])
    except JWTError as e:
        raise ValueError("Invalid or expired token") from e

    # Tokens minted before the type claim existed are treated as access tokens.
    if payload.get("type", ACCESS_TOKEN_TYPE) != expected_type:
        raise ValueError(f"Expected a {expected_type} token")
    return payload


def decode_access_token(token: str) -> dict:
    return decode_token(token, ACCESS_TOKEN_TYPE)


def decode_refresh_token(token: str) -> dict:
    return decode_token(token, REFRESH_TOKEN_TYPE)
