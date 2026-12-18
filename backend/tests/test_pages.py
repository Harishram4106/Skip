import pytest

from app.database import db
from app.utils import rate_limit


@pytest.mark.parametrize("path", ["privacy", "terms", "help", "delete-account", "reset-password", "verify-email"])
def test_pages_load_with_a_strict_policy(client, path):
    response = client.get(f"/{path}")
    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/html")
    assert "$" not in response.text  # every placeholder was filled in
    assert "script-src 'self'" in response.headers["content-security-policy"]


def test_contact_address_is_shown_and_escaped(client, monkeypatch):
    monkeypatch.delenv("CONTACT_EMAIL", raising=False)
    assert client.get("/health").json()["contact_address"] is False
    monkeypatch.setenv("CONTACT_EMAIL", "help@example.com")
    monkeypatch.setenv("OPERATOR_NAME", "Reed & <Co>")
    page = client.get("/privacy").text
    assert "mailto:help@example.com" in page
    assert "Skip is run by Reed &amp; &lt;Co&gt;." in page
    assert client.get("/health").json()["contact_address"] is True


def test_addresses_are_forgotten_after_a_minute(client, monkeypatch):
    client.post("/login", json={"email": "a@b.co", "password": "x"})
    assert len(rate_limit._buckets) == 1
    later = rate_limit.time.monotonic() + 61
    monkeypatch.setattr(rate_limit.time, "monotonic", lambda: later)
    client.post("/signup", json={"name": "", "email": "a@b.co", "password": "x"})
    assert [path for _, path in rate_limit._buckets] == ["/signup"]


def test_shared_place_page_shows_the_wait_and_opens_the_app(client):
    page = client.get("/place/hosp_001")
    wait = client.get("/queue/hosp_001").json()["estimatedWait"]
    assert page.status_code == 200
    assert "<h1>City General Hospital</h1>" in page.text
    assert f"About {wait} min wait" in page.text
    assert 'href="skip://place/hosp_001"' in page.text
    assert client.get("/place/nope").status_code == 404


def test_place_names_cannot_inject_markup(client):
    """Anyone can edit OpenStreetMap, so a name may be anything."""
    db.save_places(
        [
            {
                "place_id": "evil-1", "name": "<script>alert(1)</script>", "type": "cafe", "latitude": 0,
                "longitude": 0, "address": '"><img src=x>', "phone": None, "timezone": "UTC",
                "opening_hours": "off",
            }
        ]
    )
    try:
        page = client.get("/place/evil-1").text
        assert "<script>alert" not in page and "<img" not in page
        assert "&lt;script&gt;" in page
        assert "Closed now" in page and "min wait" not in page
    finally:
        db.run("delete from places where place_id = 'evil-1'")
