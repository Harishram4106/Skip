"""Photos, and what happens to posts people report."""

import re
import uuid
from io import BytesIO

import httpx
import pytest
from conftest import PASSWORD, headers_for, signup
from PIL import Image

from app.database import db
from app.services import moderation_service, photo_service
from app.utils import storage


def picture(size=(2000, 1000), kind="JPEG", **extra) -> bytes:
    out = BytesIO()
    Image.new("RGB", size, "teal").save(out, kind, **extra)
    return out.getvalue()


@pytest.fixture
def person(client):
    """Makes signed-up people; returns (headers, user id) for each."""
    made = []

    def make(username=None):
        address = f"photo-{uuid.uuid4()}@example.com"
        body = signup(client, address, username=username).json()
        made.append((address, body["user"]["userId"]))
        return headers_for(body["token"]), body["user"]["userId"]

    yield make
    for address, user_id in made:
        db.delete_user(user_id, address)
    photo_service.empty_trash()


def add(client, headers, data=None, place="cafe_001"):
    return client.post(f"/places/{place}/photos", headers=headers, content=data or picture())


def report(client, headers, kind, post_id, reason="offensive"):
    return client.post("/content-reports", headers=headers, json={"kind": kind, "id": post_id, "reason": reason})


def photo_ids(client, headers=None):
    return [p["photoId"] for p in client.get("/places/cafe_001/photos", headers=headers).json()]


def test_photo_is_resized_stripped_and_shown(client, person):
    h, _ = person("dana")
    exif = Image.Exif()
    exif[0x0110] = "SecretPhone"
    exif[0x0112] = 6  # taken sideways
    added = add(client, h, picture(exif=exif)).json()

    full, thumb = client.get(added["url"]).content, client.get(added["thumbUrl"]).content
    assert b"SecretPhone" not in full and b"Exif" not in full
    assert Image.open(BytesIO(full)).size == (640, 1280)  # upright
    assert max(Image.open(BytesIO(thumb)).size) == 320
    assert client.get("/places/cafe_001").json()["photoUrl"] == added["thumbUrl"]
    assert client.get("/places/cafe_001/photos").json()[0]["userName"] == "dana"
    assert client.get("/me/contributions", headers=h).json()["photos"][0]["photoId"] == added["photoId"]


def test_bad_uploads_are_refused(client, person):
    h, _ = person()
    assert add(client, {}).status_code == 401
    assert add(client, h, b"<script>alert(1)</script>").status_code == 400
    assert add(client, h, picture(kind="GIF")).status_code == 400
    assert add(client, h, b"x" * (photo_service.MAX_BYTES + 1)).status_code == 413
    assert add(client, h, picture((6000, 5000))).status_code == 413
    assert add(client, h, place="nowhere").status_code == 404
    assert client.get("/photo-files/..%2Fsecret").status_code == 404


def test_photo_limit_per_place(client, person):
    h, _ = person()
    codes = [add(client, h, picture((20, 20))).status_code for _ in range(6)]
    assert codes == [200] * 5 + [409]


def test_only_the_owner_deletes_a_photo_and_its_files_go(client, person):
    (owner, _), (other, _) = person(), person()
    photo = add(client, owner).json()
    assert client.delete(f"/photos/{photo['photoId']}", headers=other).status_code == 404
    assert client.delete(f"/photos/{photo['photoId']}", headers=owner).status_code == 200
    assert photo_ids(client) == []
    assert client.get(photo["url"]).status_code == client.get(photo["thumbUrl"]).status_code == 404


def test_deleting_the_account_deletes_its_photo_files(client, person):
    h, _ = person()
    photo = add(client, h).json()
    proof = {"email": client.get("/me", headers=h).json()["email"], "password": PASSWORD}
    assert client.post("/delete-account", json=proof).status_code == 200
    assert client.get(photo["url"]).status_code == 404


def test_files_stay_listed_until_storage_confirms(client, person, monkeypatch):
    h, _ = person()
    photo = add(client, h).json()

    def down(names):
        raise httpx.ConnectError("down")

    with monkeypatch.context() as m:
        m.setattr(storage, "delete", down)
        assert db.delete_photo(photo["photoId"], client.get("/me", headers=h).json()["userId"])
        with pytest.raises(httpx.ConnectError):
            photo_service.empty_trash()
    assert len(db.trashed_files()) == 2
    photo_service.empty_trash()
    assert db.trashed_files() == []


@pytest.mark.parametrize("kind", ["review", "photo"])
def test_three_reports_hide_a_post_until_it_is_judged(client, person, kind, caplog, monkeypatch):
    monkeypatch.setenv("CONTACT_EMAIL", "operator@example.com")
    author, author_id = person("author")

    def visible(headers=None):
        if kind == "photo":
            return photo_ids(client, headers)
        return [r["reviewId"] for r in client.get("/reviews/cafe_001", headers=headers).json()["reviews"]]

    if kind == "photo":
        post_id = add(client, author).json()["photoId"]
    else:
        post_id = client.post(
            "/reviews/cafe_001", headers=author, json={"rating": 1, "comment": "Rude"}
        ).json()["reviewId"]

    assert report(client, author, kind, post_id).status_code == 400  # their own
    first, _ = person()
    for _ in range(4):  # one person can't hide anything alone
        assert report(client, first, kind, post_id).status_code == 200
    assert visible() == [post_id]
    for _ in range(2):
        report(client, person()[0], kind, post_id)
    assert visible() == []
    mine = client.get("/me/contributions", headers=author).json()[f"{kind}s"]
    assert mine[0]["hidden"] is True

    links = re.findall(r"/moderate#(\S+)", caplog.text)
    assert len(links) == 2  # the first report, and when it was hidden
    token = links[-1]
    item = client.post("/moderation", json={"token": token}).json()
    assert (item["userName"], item["status"], len(item["reasons"])) == ("author", "hidden", 3)

    client.post("/moderation/decide", json={"token": token, "action": "keep"})
    assert visible() == [post_id]
    report(client, person()[0], kind, post_id)
    assert visible() == [post_id]  # judged fine, so more reports don't hide it

    client.post("/moderation/decide", json={"token": token, "action": "suspend"})
    assert visible() == []
    assert add(client, author).status_code == 403
    assert client.post("/reviews/cafe_001", headers=author, json={"rating": 5}).status_code == 403
    assert client.post("/moderation", json={"token": token}).status_code == 404


def test_editing_a_hidden_review_does_not_bring_it_back(client, person):
    author, _ = person()

    def write(text):
        body = {"rating": 1, "comment": text}
        return client.post("/reviews/cafe_001", headers=author, json=body).json()["reviewId"]

    post_id = write("Rude")
    for _ in range(3):
        report(client, person()[0], "review", post_id)
    write("Still rude")
    assert client.get("/reviews/cafe_001").json()["reviews"] == []


def test_a_sign_in_token_is_not_a_moderation_link(client, person):
    h, _ = person()
    token = h["Authorization"].removeprefix("Bearer ")
    assert client.post("/moderation", json={"token": token}).status_code == 400
    link = moderation_service._sign("photo", "x")
    assert client.get("/me", headers=headers_for(link)).status_code == 401


def test_blocking_hides_a_persons_posts_from_the_blocker_only(client, person):
    (author, author_id), (viewer, viewer_id) = person("author"), person()
    add(client, author)
    client.post("/reviews/cafe_001", headers=author, json={"rating": 1, "comment": "Rude"})

    def seen(h):
        return (
            len(photo_ids(client, h)),
            len(client.get("/reviews/cafe_001", headers=h).json()["reviews"]),
            client.get("/places/cafe_001", headers=h).json()["photoUrl"] is not None,
        )

    assert client.put(f"/blocks/{viewer_id}", headers=viewer).status_code == 400
    assert client.put(f"/blocks/{author_id}", headers=viewer).status_code == 200
    assert seen(viewer) == (0, 0, False)
    assert seen(author) == seen(None) == (1, 1, True)
    assert client.get("/blocks", headers=viewer).json() == [{"userId": author_id, "userName": "author"}]
    client.delete(f"/blocks/{author_id}", headers=viewer)
    assert seen(viewer) == (1, 1, True)


def test_supabase_requests(monkeypatch):
    sent = []

    def fake(method, url, **kwargs):
        sent.append((method, url, kwargs))
        return httpx.Response(200, request=httpx.Request(method, url))

    monkeypatch.setattr(httpx, "request", fake)
    monkeypatch.setenv("SUPABASE_URL", "https://abc.supabase.co/")
    monkeypatch.setenv("SUPABASE_SECRET_KEY", "sb_secret_x")
    storage.save("a.jpg", b"jpeg")
    storage.delete(["a.jpg"])
    assert [(m, u) for m, u, _ in sent] == [
        ("POST", "https://abc.supabase.co/storage/v1/object/photos/a.jpg"),
        ("DELETE", "https://abc.supabase.co/storage/v1/object/photos"),
    ]
    assert sent[0][2]["headers"]["apikey"] == "sb_secret_x"
    assert "Authorization" not in sent[0][2]["headers"]
    assert storage.url("a.jpg") == "https://abc.supabase.co/storage/v1/object/public/photos/a.jpg"
