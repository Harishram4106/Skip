import logging

import pytest

from app.database import db
from app.utils import email
from tests.conftest import headers_for, signup


@pytest.fixture
def outbox(monkeypatch):
    """Captures what would be sent to Brevo."""
    sent = []

    class Accepted:
        is_error = False

    monkeypatch.setenv("BREVO_API_KEY", "key")
    monkeypatch.setenv("EMAIL_FROM", "hello@example.com")
    monkeypatch.setattr(email.httpx, "post", lambda url, **kw: sent.append((url, kw)) or Accepted())
    return sent


def about(outbox, subject):
    return [request["json"] for _, request in outbox if subject in request["json"]["subject"]]


def token_in(message):
    return message["textContent"].split("#")[1].split()[0]


def forgot(client, address):
    return client.post("/forgot-password", json={"email": address})


def test_reset_link_is_emailed_and_works_on_the_web(client, email, outbox, monkeypatch):
    monkeypatch.setenv("RENDER_EXTERNAL_URL", "https://skip-api.onrender.com")
    signup(client, email)
    assert forgot(client, email).status_code == 200

    assert {(url, request["headers"]["api-key"]) for url, request in outbox} == {
        ("https://api.brevo.com/v3/smtp/email", "key")
    }
    [message] = about(outbox, "Reset")
    assert message["to"] == [{"email": email}]
    link = next(w for w in message["textContent"].split() if w.startswith("https://"))
    page, token = link.split("#")
    assert page == "https://skip-api.onrender.com/reset-password"
    assert client.post("/reset-password", json={"token": token, "newPassword": "brandnew1"}).status_code == 200
    assert client.post("/login", json={"email": email, "password": "brandnew1"}).status_code == 200


def test_no_email_for_unknown_addresses_or_repeat_requests(client, email, outbox):
    forgot(client, "nobody-here@example.com")
    assert outbox == []
    signup(client, email)
    for _ in range(3):
        assert forgot(client, email).status_code == 200
    assert len(about(outbox, "Reset")) == 1


def test_using_one_link_cancels_the_others(client, email, outbox):
    signup(client, email)
    tokens = []
    for _ in range(2):
        db.run("update email_tokens set created_at = now() - interval '1 hour' where email = %s", email)
        forgot(client, email)
        tokens.append(token_in(about(outbox, "Reset")[-1]))
    codes = [
        client.post("/reset-password", json={"token": t, "newPassword": "brandnew1"}).status_code
        for t in reversed(tokens)
    ]
    assert codes == [200, 400]


def test_says_so_when_email_is_not_set_up(client, email, monkeypatch, caplog):
    monkeypatch.delenv("LOG_EMAILS")
    signup(client, email)
    with caplog.at_level(logging.DEBUG):
        assert forgot(client, email).status_code == 503
    assert "reset-password#" not in caplog.text


def test_a_refused_email_is_logged_without_its_contents(client, email, monkeypatch, caplog):
    from app.utils import email as email_utils

    class Refused:
        is_error, status_code, text = True, 400, "sender not valid"

    monkeypatch.setenv("BREVO_API_KEY", "key")
    monkeypatch.setenv("EMAIL_FROM", "hello@example.com")
    monkeypatch.setattr(email_utils.httpx, "post", lambda *a, **k: Refused())
    signup(client, email)
    assert forgot(client, email).status_code == 200
    assert "sender not valid" in caplog.text
    assert "reset-password#" not in caplog.text


# ─── Confirming an address ────────────────────────────────────────────────────

def me(client, token):
    return client.get("/me", headers=headers_for(token)).json()


def test_confirming_an_email_unlocks_reviews_and_reports(client, email, outbox):
    token = signup(client, email).json()["token"]
    h = headers_for(token)
    review, report = {"rating": 4}, {"placeId": "cafe_001", "waitMinutes": 10}
    assert me(client, token)["mustConfirmEmail"] is True
    for path, body in (("/reviews/cafe_001", review), ("/reports", report)):
        refused = client.post(path, headers=h, json=body)
        assert refused.status_code == 403
        assert "Confirm your email" in refused.json()["detail"]
    assert client.post("/favorites/cafe_001", headers=h).status_code == 200  # private, so allowed

    [message] = about(outbox, "Confirm")
    assert "/verify-email#" in message["textContent"]
    assert client.post("/verify-email", json={"token": token_in(message)}).status_code == 200
    assert me(client, token)["mustConfirmEmail"] is False
    assert client.post("/reviews/cafe_001", headers=h, json=review).status_code == 200
    assert client.post("/reports", headers=h, json=report).status_code == 200
    assert client.post("/verify-email", json={"token": token_in(message)}).status_code == 400


def test_a_new_link_can_be_requested_but_not_spammed(client, email, outbox):
    h = headers_for(signup(client, email).json()["token"])
    client.post("/resend-verification", headers=h)
    assert len(about(outbox, "Confirm")) == 1  # the sign-up one just went out
    db.run("update email_tokens set created_at = now() - interval '1 hour' where email = %s", email)
    client.post("/resend-verification", headers=h)
    assert len(about(outbox, "Confirm")) == 2

    client.post("/verify-email", json={"token": token_in(about(outbox, "Confirm")[-1])})
    db.run("update email_tokens set created_at = now() - interval '1 hour' where email = %s", email)
    client.post("/resend-verification", headers=h)
    assert len(about(outbox, "Confirm")) == 2  # nothing left to confirm


def test_one_kind_of_link_cannot_be_used_as_the_other(client, email, outbox):
    signup(client, email)
    confirm = token_in(about(outbox, "Confirm")[0])
    assert client.post("/reset-password", json={"token": confirm, "newPassword": "stolen1"}).status_code == 400
    assert client.post("/verify-email", json={"token": confirm}).status_code == 200


def test_resetting_a_password_confirms_the_address(client, email, outbox):
    signup(client, email)
    forgot(client, email)
    client.post("/reset-password", json={"token": token_in(about(outbox, "Reset")[0]), "newPassword": "brandnew1"})
    token = client.post("/login", json={"email": email, "password": "brandnew1"}).json()["token"]
    assert me(client, token)["mustConfirmEmail"] is False


def test_posting_works_without_confirmation_when_no_email_can_be_sent(client, email):
    token = signup(client, email).json()["token"]
    assert me(client, token)["mustConfirmEmail"] is False
    assert client.post("/reviews/cafe_001", headers=headers_for(token), json={"rating": 4}).status_code == 200
