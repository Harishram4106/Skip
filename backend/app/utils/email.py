"""Outbound email, through Brevo's web API or any SMTP server.

Brevo is the default because free hosts, Render included, block SMTP ports.
"""

import logging
import os
import smtplib
from email.message import EmailMessage

import httpx

log = logging.getLogger(__name__)


def is_configured() -> bool:
    return bool(os.getenv("BREVO_API_KEY") or os.getenv("SMTP_HOST"))


def can_send() -> bool:
    """Also true in development, where LOG_EMAILS prints them instead.

    That is opt-in because these emails contain password reset links, which must
    never end up in a real server's log.
    """
    return is_configured() or os.getenv("LOG_EMAILS") == "true"


def send_email(to: str, subject: str, body: str) -> None:
    """Never raises: this runs after the response, with nobody left to tell."""
    try:
        if os.getenv("BREVO_API_KEY"):
            _send_with_brevo(to, subject, body)
        elif os.getenv("SMTP_HOST"):
            _send_with_smtp(to, subject, body)
        elif os.getenv("LOG_EMAILS") == "true":
            log.warning("EMAIL to %s\nSubject: %s\n%s", to, subject, body)
        else:
            log.error("Email not sent: no email service is configured")
    except Exception:
        log.exception("Failed to send an email")


def _send_with_brevo(to: str, subject: str, body: str) -> None:
    response = httpx.post(
        "https://api.brevo.com/v3/smtp/email",
        headers={"api-key": os.environ["BREVO_API_KEY"]},
        json={
            "sender": {"name": "Skip", "email": os.environ["EMAIL_FROM"]},
            "to": [{"email": to}],
            "subject": subject,
            "textContent": body,
        },
        timeout=10,
    )
    if response.is_error:
        # Their explanation, e.g. an unverified sender. It doesn't repeat the email.
        raise RuntimeError(f"Brevo refused the email ({response.status_code}): {response.text[:300]}")


def _send_with_smtp(to: str, subject: str, body: str) -> None:
    message = EmailMessage()
    message["From"] = os.environ["EMAIL_FROM"]
    message["To"] = to
    message["Subject"] = subject
    message.set_content(body)

    with smtplib.SMTP(os.environ["SMTP_HOST"], int(os.getenv("SMTP_PORT", "587")), timeout=10) as server:
        if os.getenv("SMTP_STARTTLS", "true").lower() == "true":
            server.starttls()
        user, password = os.getenv("SMTP_USER"), os.getenv("SMTP_PASSWORD")
        if user and password:
            server.login(user, password)
        server.send_message(message)
