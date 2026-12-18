import re
import uuid

from fastapi import HTTPException

from app.database import db
from app.schemas.user import (
    AuthResponse,
    ChangeEmailRequest,
    ChangePasswordRequest,
    ChangeProfileRequest,
    DeleteAccountRequest,
    LoginRequest,
    RefreshRequest,
    RefreshResponse,
    SignupRequest,
    UserResponse,
)
from app.utils.email import is_configured
from app.utils.security import (
    create_access_token,
    create_refresh_token,
    decode_refresh_token,
    hash_password,
    is_valid_email,
    verify_password,
)

# Same message for "no such user" and "wrong password" so a caller can't
# enumerate which registered emails exist.
INVALID_CREDENTIALS = "Wrong email, username or password"

USERNAME_TAKEN = "That username is taken"
_USERNAME = re.compile("[a-z0-9_]{3,20}")
# So nobody can pose as Skip itself.
_OFFICIAL = re.compile("_*(skip|admin|support|moderator|staff|official)")


def _check_username(username: str) -> str:
    username = username.strip().lower()
    if not _USERNAME.fullmatch(username):
        raise HTTPException(
            status_code=400, detail="Use 3 to 20 letters, numbers or underscores for your username"
        )
    if _OFFICIAL.match(username):
        raise HTTPException(status_code=400, detail="That username looks official. Choose another")
    return username


def signup(req: SignupRequest) -> AuthResponse:
    name = req.name.strip()
    email = req.email.strip().lower()

    if not name:
        raise HTTPException(status_code=400, detail="Name is required")
    if not is_valid_email(email):
        raise HTTPException(status_code=400, detail="Enter a valid email")
    if len(req.password) < 6:
        raise HTTPException(status_code=400, detail="Password must be at least 6 characters")

    username = _check_username(req.username) if req.username is not None else None

    created = db.create_user(
        email, str(uuid.uuid4()), name, hash_password(req.password), username=username
    )
    if created is None:
        taken = username and db.find_user(username)
        raise HTTPException(status_code=409, detail=USERNAME_TAKEN if taken else "Email already registered")

    return signed_in(created, "User created successfully")


def must_confirm_email(user: dict) -> bool:
    """Only where confirmation emails really go out, or nobody could comply."""
    return is_configured() and not user["emailVerified"]


def to_response(user: dict) -> UserResponse:
    return UserResponse(
        **user,
        hasPassword=bool(user["passwordHash"]),
        mustConfirmEmail=must_confirm_email(user),
    )


def signed_in(user: dict, message: str) -> AuthResponse:
    claims = (user["userId"], user["email"], user["sessionVersion"])
    return AuthResponse(
        message=message,
        user=to_response(user),
        token=create_access_token(*claims),
        refreshToken=create_refresh_token(*claims),
    )


def login(req: LoginRequest) -> AuthResponse:
    if not req.email.strip() or not req.password:
        raise HTTPException(status_code=400, detail="Email or username, and password, are required")

    return signed_in(_check_password(req.email, req.password), "Login successful")


def _check_password(login: str, password: str) -> dict:
    """The user these credentials belong to, or a 401."""
    user = db.find_user(login)
    # Google-only accounts have an empty hash, which verify_password can't parse.
    if not user or not user["passwordHash"] or not verify_password(password, user["passwordHash"]):
        raise HTTPException(status_code=401, detail=INVALID_CREDENTIALS)
    return user


def _require_proof(user: dict, password: str, id_token: str | None) -> None:
    """Asks again before anything that could take an account over. A 403, since a 401
    would tell the app that its session had ended.
    """
    if id_token:
        # Imported here because that module builds on this one.
        from app.services.oauth_service import verify_id_token

        if not user["googleId"] or verify_id_token(id_token)["sub"] != user["googleId"]:
            raise HTTPException(status_code=403, detail="Choose the Google account you use for Skip")
    elif not user["passwordHash"] or not verify_password(password, user["passwordHash"]):
        raise HTTPException(status_code=403, detail="That password isn't right")


def change_profile(user_id: str, req: ChangeProfileRequest) -> UserResponse:
    name = req.name.strip() if req.name is not None else None
    if name == "":
        raise HTTPException(status_code=400, detail="Name is required")
    username = _check_username(req.username) if req.username is not None else None
    changed = db.update_profile(user_id, name, username)
    if changed is None:
        raise HTTPException(status_code=409, detail=USERNAME_TAKEN)
    return to_response(changed)


def check_email_change(user_id: str, req: ChangeEmailRequest) -> tuple[dict, str]:
    """The user and the new address, once it is clear they may ask for it."""
    user, new_email = db.get_user_by_id(user_id), req.newEmail.strip().lower()
    _require_proof(user, req.password, req.idToken)
    if not is_valid_email(new_email):
        raise HTTPException(status_code=400, detail="Enter a valid email")
    if new_email == user["email"]:
        raise HTTPException(status_code=400, detail="That's already your email")
    if db.get_user(new_email):
        raise HTTPException(status_code=409, detail="Email already registered")
    return user, new_email


def change_password(user_id: str, req: ChangePasswordRequest) -> AuthResponse:
    """Ends every session, then starts a new one for whoever changed it."""
    user = db.get_user_by_id(user_id)
    _require_proof(user, req.currentPassword, None)
    if len(req.newPassword) < 6:
        raise HTTPException(status_code=400, detail="Password must be at least 6 characters")
    changed = db.update_user_password(user["email"], hash_password(req.newPassword), confirms_email=False)
    return signed_in(changed, "Password changed")


def delete_account(req: DeleteAccountRequest) -> None:
    """Asks for proof again, so a borrowed phone can't erase an account."""
    if req.idToken:
        # Imported here because that module builds on this one.
        from app.services.oauth_service import verify_id_token

        user = db.get_user_by_google_id(verify_id_token(req.idToken)["sub"])
        if user is None:
            raise HTTPException(status_code=401, detail="That Google account isn't linked to Skip")
    else:
        user = _check_password(req.email, req.password)
    db.delete_user(user["userId"], user["email"])


def refresh(req: RefreshRequest) -> RefreshResponse:
    """Exchange a valid refresh token for a fresh access + refresh token pair.

    The old refresh token is revoked on use (rotation), so a stolen refresh
    token stops working as soon as the legitimate client next refreshes.
    """
    try:
        payload = decode_refresh_token(req.refreshToken)
    except ValueError:
        raise HTTPException(status_code=401, detail="Invalid or expired refresh token")

    user_id, email, version = payload["sub"], payload["email"], payload.get("ver", 0)
    if not db.is_token_live(payload["jti"], user_id, version):
        raise HTTPException(status_code=401, detail="Session has ended, please sign in again")
    # Spending it is atomic: of two simultaneous refreshes, only one succeeds.
    if not db.revoke_token(payload["jti"], payload["exp"]):
        raise HTTPException(status_code=401, detail="Refresh token has been revoked")

    return RefreshResponse(
        token=create_access_token(user_id, email, version),
        refreshToken=create_refresh_token(user_id, email, version),
    )


def logout(current_user: dict | None, refresh_token: str | None = None) -> None:
    """Revoke whichever of the two tokens are still valid.

    The access token is often expired by the time someone signs out, and that
    must not leave the long-lived refresh token usable.
    """
    refresh_payload = None
    if refresh_token:
        try:
            refresh_payload = decode_refresh_token(refresh_token)
        except ValueError:
            pass  # Already invalid; nothing to revoke.

    if current_user is None and refresh_payload is None:
        raise HTTPException(status_code=401, detail="Invalid, expired, or revoked token")
    for session in (current_user, refresh_payload):
        if session:
            db.revoke_token(session["jti"], session["exp"])
