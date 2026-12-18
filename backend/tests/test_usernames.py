"""Usernames: unique, shown instead of names, and good for logging in."""

import re
import uuid

import pytest

from app.database import db
from tests.conftest import PASSWORD, headers_for, signup
from tests.test_email import about, outbox  # noqa: F401 (outbox is a fixture)


@pytest.fixture
def username():
    return f"u_{uuid.uuid4().hex[:12]}"


def login(client, who, password=PASSWORD):
    return client.post("/login", json={"email": who, "password": password})


def change(client, user, **what):
    return client.patch("/me", headers=headers_for(user["token"]), json=what)


def test_accounts_start_with_a_random_username(client, email, client2_email):
    names = [signup(client, e).json()["user"]["username"] for e in (email, client2_email)]
    assert all(re.fullmatch("user_[0-9a-f]{8}", n) for n in names)
    assert names[0] != names[1]


def test_accounts_older_than_usernames_get_one(client, email):
    db.run("insert into users (email, user_id, name) values (%s, %s, 'Old')", email, str(uuid.uuid4()))
    assert db.get_user(email)["username"].startswith("user_")


def test_log_in_with_username_or_email(client, email, username):
    assert signup(client, email, username=username.upper()).json()["user"]["username"] == username
    for who in (f" {username.upper()} ", email.upper()):
        assert login(client, who).status_code == 200
    assert login(client, username, "wrong-password").json() == login(client, "nobody_here").json()


def test_taken_usernames_are_refused(client, email, client2_email, username):
    signup(client, email, username=username)
    refused = signup(client, client2_email, username=username.upper())
    assert (refused.status_code, refused.json()["detail"]) == (409, "That username is taken")
    other = signup(client, client2_email).json()
    assert change(client, other, username=username).status_code == 409
    again = signup(client, email, username=f"{username}x")
    assert again.json()["detail"] == "Email already registered"


@pytest.mark.parametrize(
    "bad", ["", "ab", "a" * 21, "has space", "a@b.c", "dash-ed", "skip_support", "Admin", "__official", "名前名前"]
)
def test_bad_usernames_are_refused(client, email, bad):
    assert signup(client, email, username=bad).status_code == 400


def test_posts_show_the_username_and_never_the_name(client, email, username):
    me = signup(client, email, name="Real Name").json()
    client.post("/reviews/cafe_001", headers=headers_for(me["token"]), json={"rating": 3})
    changed = change(client, me, username=username).json()
    assert (changed["username"], changed["name"]) == (username, "Real Name")
    reviews = client.get("/reviews/cafe_001")
    assert username in [r["userName"] for r in reviews.json()["reviews"]]
    assert "Real Name" not in reviews.text
    client.delete("/reviews/cafe_001", headers=headers_for(me["token"]))


def test_forgotten_username_is_emailed_once(client, email, username, outbox):
    signup(client, email, username=username)
    answers = [client.post("/forgot-username", json={"email": e}).json() for e in (email, email, "no@example.com")]
    assert answers[0] == answers[1] == answers[2]
    [message] = about(outbox, "username")
    assert message["to"] == [{"email": email}] and username in message["textContent"]


def test_reset_link_can_be_asked_for_by_username(client, email, username, outbox):
    signup(client, email, username=username)
    client.post("/forgot-password", json={"email": username})
    [message] = about(outbox, "Reset")
    assert message["to"] == [{"email": email}]


def test_delete_account_by_username(client, email, username):
    signup(client, email, username=username)
    assert client.post("/delete-account", json={"email": username, "password": PASSWORD}).status_code == 200
    assert db.get_user(email) is None
