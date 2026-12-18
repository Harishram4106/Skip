"""Personal info, and managing your own reviews and reports."""

import uuid

import pytest

from app.database import db
from tests.conftest import PASSWORD, headers_for, signup
from tests.test_email import about, outbox, token_in  # noqa: F401  (outbox is a fixture)


@pytest.fixture
def new_email():
    address = f"new-{uuid.uuid4()}@example.com"
    yield address
    db.run("delete from users where email = %s", address)


def me(client, token):
    return client.get("/me", headers=headers_for(token)).json()


def login(client, email, password=PASSWORD):
    return client.post("/login", json={"email": email, "password": password})


# ─── Contributions ────────────────────────────────────────────────────────────

def test_contributions_list_edit_and_delete(client, auth):
    h = headers_for(auth[0])

    def mine():
        return client.get("/me/contributions", headers=h).json()

    client.post("/reviews/cafe_001", headers=h, json={"rating": 2, "comment": "Slow"})
    client.post("/reports", headers=h, json={"placeId": "bank_001", "waitMinutes": 33})
    [review], [report] = mine()["reviews"], mine()["reports"]
    assert (review["placeName"], review["rating"]) == ("Corner Coffee", 2)
    assert (report["placeName"], report["waitMinutes"]) == ("Corner Bank", 33)

    client.post("/reviews/cafe_001", headers=h, json={"rating": 5, "comment": "Better now"})
    assert [(r["rating"], r["comment"]) for r in mine()["reviews"]] == [(5, "Better now")]

    assert client.delete("/reviews/cafe_001", headers=h).status_code == 200
    assert client.delete(f"/reports/{report['id']}", headers=h).status_code == 200
    assert mine() == {"reviews": [], "photos": [], "reports": []}
    assert client.delete("/reviews/cafe_001", headers=h).status_code == 404
    assert client.delete(f"/reports/{report['id']}", headers=h).status_code == 404


def test_deleting_takes_effect_on_ratings_and_waits(client, auth):
    h = headers_for(auth[0])
    before = client.get("/places/bank_001").json()
    client.post("/reviews/bank_001", headers=h, json={"rating": 1})
    report = client.post("/reports", headers=h, json={"placeId": "bank_001", "waitMinutes": 300}).json()
    during = client.get("/places/bank_001").json()
    assert during["reviewCount"] == before["reviewCount"] + 1
    assert during["estimatedWait"] > before["estimatedWait"]

    client.delete("/reviews/bank_001", headers=h)
    client.delete(f"/reports/{report['id']}", headers=h)
    after = client.get("/places/bank_001").json()
    assert (after["reviewCount"], after["estimatedWait"]) == (before["reviewCount"], before["estimatedWait"])


def test_cannot_delete_someone_elses(client, auth, client2_email):
    h = headers_for(auth[0])
    client.post("/reviews/cafe_001", headers=h, json={"rating": 3})
    report = client.post("/reports", headers=h, json={"placeId": "cafe_001", "waitMinutes": 9}).json()
    stranger = headers_for(signup(client, client2_email).json()["token"])

    assert client.delete("/reviews/cafe_001", headers=stranger).status_code == 404
    assert client.delete(f"/reports/{report['id']}", headers=stranger).status_code == 404
    assert client.delete(f"/reports/{report['id']}").status_code == 401
    mine = client.get("/me/contributions", headers=h).json()
    assert (len(mine["reviews"]), len(mine["reports"])) == (1, 1)
    client.delete("/reviews/cafe_001", headers=h)


# ─── Name ─────────────────────────────────────────────────────────────────────

def test_change_name(client, auth):
    h = headers_for(auth[0])
    before = client.get("/me", headers=h).json()
    after = client.patch("/me", headers=h, json={"name": "  New Name "}).json()
    assert after == before | {"name": "New Name"}
    assert client.patch("/me", headers=h, json={"name": "   "}).status_code == 400


# ─── Password ─────────────────────────────────────────────────────────────────

def test_changing_the_password_signs_out_other_devices_only(client, email):
    phone, tablet = signup(client, email).json(), login(client, email).json()
    change = {"currentPassword": PASSWORD, "newPassword": "changed1"}
    changed = client.post("/me/password", headers=headers_for(phone["token"]), json=change)
    assert changed.status_code == 200
    assert me(client, changed.json()["token"])["email"] == email
    for old in (phone, tablet):
        assert client.get("/me", headers=headers_for(old["token"])).status_code == 401
    assert login(client, email).status_code == 401
    assert login(client, email, "changed1").status_code == 200


def test_changing_the_password_needs_the_current_one(client, auth):
    h = headers_for(auth[0])
    wrong = client.post("/me/password", headers=h, json={"currentPassword": "nope", "newPassword": "changed1"})
    short = client.post("/me/password", headers=h, json={"currentPassword": PASSWORD, "newPassword": "abc"})
    assert (wrong.status_code, short.status_code) == (403, 400)
    assert client.get("/me", headers=h).status_code == 200


def test_changing_the_password_does_not_count_as_confirming_the_email(client, email, outbox):
    session = signup(client, email).json()
    change = {"currentPassword": PASSWORD, "newPassword": "changed1"}
    body = client.post("/me/password", headers=headers_for(session["token"]), json=change).json()
    assert body["user"]["mustConfirmEmail"] is True


# ─── Email ────────────────────────────────────────────────────────────────────

def ask(client, token, new_email, password=PASSWORD):
    return client.post(
        "/me/email", headers=headers_for(token), json={"newEmail": new_email, "password": password}
    )


def test_email_changes_only_once_the_new_one_is_confirmed(client, email, new_email, outbox):
    token = signup(client, email).json()["token"]
    assert ask(client, token, new_email).status_code == 200
    assert me(client, token)["email"] == email

    [message] = about(outbox, "Confirm your new email")
    assert message["to"] == [{"email": new_email}]
    assert client.post("/verify-email", json={"token": token_in(message)}).status_code == 200
    assert (me(client, token)["email"], me(client, token)["mustConfirmEmail"]) == (new_email, False)
    assert login(client, email).status_code == 401
    assert login(client, new_email).status_code == 200
    [warning] = about(outbox, "was changed")
    assert warning["to"] == [{"email": email}]


def test_links_sent_to_the_old_address_stop_working(client, email, new_email, outbox):
    token = signup(client, email).json()["token"]
    client.post("/forgot-password", json={"email": email})
    reset = token_in(about(outbox, "Reset")[0])
    ask(client, token, new_email)
    client.post("/verify-email", json={"token": token_in(about(outbox, "Confirm your new email")[0])})
    assert client.post("/reset-password", json={"token": reset, "newPassword": "stolen1"}).status_code == 400


def test_email_change_is_refused_without_a_good_reason(client, email, client2_email, new_email, outbox):
    token = signup(client, email).json()["token"]
    signup(client, client2_email)
    assert ask(client, token, new_email, "wrong").status_code == 403
    assert ask(client, token, "not-an-email").status_code == 400
    assert ask(client, token, email.upper()).status_code == 400
    assert ask(client, token, client2_email).status_code == 409
    assert about(outbox, "Confirm your new email") == []


def test_address_taken_while_waiting_for_confirmation(client, email, new_email, outbox):
    token = signup(client, email).json()["token"]
    ask(client, token, new_email)
    signup(client, new_email)
    link = token_in(about(outbox, "Confirm your new email")[0])
    assert client.post("/verify-email", json={"token": link}).status_code == 409
    assert me(client, token)["email"] == email


def test_email_change_needs_email_to_work(client, auth, new_email, monkeypatch):
    monkeypatch.delenv("LOG_EMAILS")
    assert ask(client, auth[0], new_email).status_code == 503
