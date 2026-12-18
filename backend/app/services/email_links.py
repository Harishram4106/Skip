"""Links sent by email: choosing a new password, and confirming an address.

Both work the same way. A random token goes out in a link, only its hash is stored,
and the page the link opens spends it. Using one proves the address is theirs.
"""

import hashlib
import os
import secrets
from datetime import datetime, timedelta, timezone

from fastapi import HTTPException

from app.database import db
from app.schemas.user import (
    ForgotPasswordRequest,
    ForgotUsernameRequest,
    ResetPasswordRequest,
    VerifyEmailRequest,
)
from app.utils.email import can_send, send_email
from app.utils.public_url import public_url
from app.utils.security import hash_password

RESET, VERIFY, CHANGE, USERNAME = "reset", "verify", "change", "username"
RESET_LIFETIME = timedelta(minutes=30)
VERIFY_LIFETIME = timedelta(days=1)

# Deliberately identical whether or not the address is registered, so these
# endpoints can't be used to discover which emails have accounts.
RESET_REQUESTED = "If that account exists, a reset link is on its way to its email. Check your spam folder too."
USERNAME_REQUESTED = "If that email is registered, your username is on its way. Check your spam folder too."


def _hash_token(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def _new_token(email: str, purpose: str, lifetime: timedelta, user_id: str | None = None) -> str | None:
    """A fresh token, or None if one went out in the last two minutes.

    The pause stops anyone flooding someone else's inbox.
    """
    now = datetime.now(timezone.utc)
    if db.email_token_sent_since(email, purpose, now - timedelta(minutes=2)):
        return None
    token = secrets.token_urlsafe(32)
    db.put_email_token(_hash_token(token), purpose, email, now + lifetime, user_id)
    return token


def _new_link(
    email: str, purpose: str, page: str, lifetime: timedelta, user_id: str | None = None
) -> str | None:
    token = _new_token(email, purpose, lifetime, user_id)
    # After the #, so the token is never sent in a URL or written to a log.
    return f"{public_url()}/{page}#{token}" if token else None


def _spend(token: str, *purposes: str) -> dict:
    spent = db.spend_email_token(_hash_token(token.strip()), *purposes)
    if spent is None:
        raise HTTPException(status_code=400, detail="This link has expired or was already used")
    return spent


def require_email() -> None:
    """Say so when no email can be sent, rather than promise a link that never comes."""
    if not can_send():
        raise HTTPException(status_code=503, detail="Skip can't send emails right now. Please try later")


# ─── Password reset ───────────────────────────────────────────────────────────

def send_reset_link(req: ForgotPasswordRequest) -> None:
    """Runs after the response is sent, so its timing can't reveal who is registered."""
    user = db.find_user(req.email)
    link = _new_link(user["email"], RESET, "reset-password", RESET_LIFETIME) if user else None
    if link:
        send_email(
            to=user["email"],
            subject="Reset your Skip password",
            body=(
                f"Hi {user['name']},\n\n"
                f"Open this link to choose a new Skip password:\n{link}\n\n"
                f"It works once and expires in 30 minutes.\n"
                f"If you didn't ask for this, ignore this email and nothing will change."
            ),
        )


def reset_password(req: ResetPasswordRequest) -> str:
    if len(req.newPassword) < 6:
        raise HTTPException(status_code=400, detail="Password must be at least 6 characters")
    email = _spend(req.token, RESET)["email"]
    db.update_user_password(email, hash_password(req.newPassword), confirms_email=True)
    return "Password updated. You can now sign in."


# ─── Forgotten username ───────────────────────────────────────────────────────

def send_username(req: ForgotUsernameRequest) -> None:
    """Like the reset link, runs after the response is sent."""
    user = db.get_user(req.email.strip().lower())
    # The token isn't sent. It only records that an email went out, for the pause.
    if user and _new_token(user["email"], USERNAME, RESET_LIFETIME):
        send_email(
            to=user["email"],
            subject="Your Skip username",
            body=(
                f"Hi {user['name']},\n\n"
                f"Your Skip username is {user['username']}\n\n"
                f"You can also log in with this email address.\n"
                f"If you didn't ask for this, you can ignore this email."
            ),
        )


# ─── Confirming an address ────────────────────────────────────────────────────

def send_verification(email: str) -> None:
    if not can_send():
        return
    user = db.get_user(email)
    if user is None or user["emailVerified"]:
        return
    link = _new_link(email, VERIFY, "verify-email", VERIFY_LIFETIME)
    if link:
        send_email(
            to=email,
            subject="Confirm your email for Skip",
            body=(
                f"Hi {user['name']},\n\n"
                f"Open this link to confirm your email address:\n{link}\n\n"
                f"It expires in a day. If you didn't create a Skip account, ignore this email."
            ),
        )


def verify_email(req: VerifyEmailRequest) -> str:
    """For both a new account's address and one someone is changing to."""
    spent = _spend(req.token, VERIFY, CHANGE)
    if spent["purpose"] == VERIFY:
        db.mark_email_verified(spent["email"])
    else:
        _finish_email_change(spent["userId"], spent["email"])
    return "Email confirmed. You can go back to the app."


# ─── Changing address ─────────────────────────────────────────────────────────

def start_email_change(user: dict, new_email: str) -> None:
    """The address only changes once the link sent to the new one is opened, so a typo
    can't lock anyone out.
    """
    link = _new_link(new_email, CHANGE, "verify-email", VERIFY_LIFETIME, user["userId"])
    if link:
        send_email(
            to=new_email,
            subject="Confirm your new email for Skip",
            body=(
                f"Hi {user['name']},\n\n"
                f"Open this link to use this address for your Skip account:\n{link}\n\n"
                f"It expires in a day. If you didn't ask for this, ignore this email."
            ),
        )


def _finish_email_change(user_id: str, new_email: str) -> None:
    old_email = db.change_email(user_id, new_email)
    if old_email is None:
        raise HTTPException(status_code=409, detail="This address can't be used for your account any more")
    contact = os.getenv("CONTACT_EMAIL")
    send_email(
        to=old_email,
        subject="Your Skip email was changed",
        body=(
            f"Your Skip account now uses {new_email}, and this address no longer works for it.\n\n"
            f"If that wasn't you, someone may have your password."
            + (f" Write to {contact} and we'll help." if contact else "")
        ),
    )
