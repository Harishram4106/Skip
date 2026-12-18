"""Finding places around a point, and importing them."""

import pytest

from app.database import db

LAT, LNG = 51.5, -0.12  # London, far from the sample places


@pytest.fixture
def london(client):
    def place(i, north_km, kind="cafe", name=None):
        return {
            "place_id": f"ldn-{i}", "name": name or f"Cafe {i}", "type": kind,
            "latitude": LAT + north_km / 111, "longitude": LNG, "address": "", "phone": None,
            "timezone": "Europe/London", "opening_hours": "24/7",
        }

    db.save_places(
        [place(1, 3), place(2, 1), place(3, 2, "bank", "Far Bank"), place(4, 20, name="Distant Cafe")]
    )
    yield
    db.run("delete from places where place_id like 'ldn-%%'")


def ids(client, query):
    body = client.get(f"/places{query}").json()
    return [p["placeId"] for p in (body["items"] if "items" in body else body)]


def test_map_shows_only_nearby_places_nearest_first(client, london):
    assert ids(client, f"?lat={LAT}&lng={LNG}") == ["ldn-2", "ldn-3", "ldn-1"]


def test_map_can_show_one_type(client, london):
    assert ids(client, f"?lat={LAT}&lng={LNG}&type=bank") == ["ldn-3"]


def test_text_search_reaches_across_the_city(client, london):
    assert ids(client, f"/search?lat={LAT}&lng={LNG}&q=distant") == ["ldn-4"]
    assert "ldn-4" not in ids(client, f"/search?lat={LAT}&lng={LNG}")


def test_search_text_is_never_treated_as_a_pattern(client, london):
    assert ids(client, "/search?q=%25") == []
    assert ids(client, "/search?q=';drop table places;--") == []


def test_favorites_are_found_from_anywhere(client, london, auth):
    h = {"Authorization": f"Bearer {auth[0]}"}
    client.post("/favorites/ldn-4", headers=h)
    found = client.get("/places/search?favorites_only=true&lat=40.7&lng=-74", headers=h).json()
    assert [p["placeId"] for p in found["items"]] == ["ldn-4"]


def test_reimport_updates_a_place_and_keeps_its_reviews(client, london, auth):
    db.put_review("ldn-1", auth[1], 5, "great")
    renamed = {
        "place_id": "ldn-1", "name": "New Name", "type": "cafe", "latitude": LAT, "longitude": LNG,
        "address": "1 New St", "phone": None, "timezone": "Europe/London", "opening_hours": None,
    }
    db.save_places([renamed])
    place = client.get("/places/ldn-1").json()
    assert (place["name"], place["reviewCount"], place["hoursListed"]) == ("New Name", 1, False)


def test_reads_places_from_an_openstreetmap_file(tmp_path):
    pytest.importorskip("osmium")
    from app.import_places import read_places

    file = tmp_path / "town.osm"
    file.write_text(
        """<osm version="0.6">
        <node id="1" lat="40.70" lon="-74.00" version="1"><tag k="amenity" v="bank"/><tag k="name" v="First Bank"/>
          <tag k="addr:housenumber" v="5"/><tag k="addr:street" v="Main St"/><tag k="addr:city" v="New York"/>
          <tag k="phone" v="+1 212 555 0100; +1 212 555 0199"/><tag k="opening_hours" v="Mo-Fr 09:00-17:00"/></node>
        <node id="2" lat="40.71" lon="-74.01" version="1"><tag k="amenity" v="fast_food"/><tag k="name" v="Bad Hours"/>
          <tag k="opening_hours" v="whenever"/></node>
        <node id="3" lat="40.72" lon="-74.02" version="1"><tag k="amenity" v="cafe"/></node>
        <node id="4" lat="40.72" lon="-74.02" version="1"><tag k="amenity" v="bench"/><tag k="name" v="Bench"/></node>
        <node id="5" lat="13.04" lon="80.23" version="1"><tag k="amenity" v="restaurant"/><tag k="name" v="வசந்த பவன்"/>
          <tag k="name:en" v="Vasantha Bhavan"/></node>
        <node id="6" lat="13.04" lon="80.23" version="1"><tag k="amenity" v="cafe"/>
          <tag k="name:ta" v="காபி"/></node>
        <node id="7" lat="13.04" lon="80.23" version="1"><tag k="amenity" v="bank"/>
          <tag k="name:en" v="City Bank"/></node>
        <node id="11" lat="40.0" lon="-74.0" version="1"/><node id="12" lat="40.0" lon="-74.2" version="1"/>
        <node id="13" lat="40.2" lon="-74.2" version="1"/><node id="14" lat="40.2" lon="-74.0" version="1"/>
        <way id="20" version="1"><nd ref="11"/><nd ref="12"/><nd ref="13"/><nd ref="14"/><nd ref="11"/>
          <tag k="amenity" v="hospital"/><tag k="name" v="Big Hospital"/></way>
        </osm>"""
    )
    found = {p["place_id"]: p for p in read_places(str(file))}
    assert set(found) == {"osm_n1", "osm_n2", "osm_n5", "osm_n6", "osm_n7", "osm_w20"}

    bank = found["osm_n1"]
    assert (bank["address"], bank["phone"]) == ("5 Main St, New York", "+1 212 555 0100")
    assert (bank["timezone"], bank["opening_hours"]) == ("America/New_York", "Mo-Fr 09:00-17:00")
    assert (found["osm_n2"]["type"], found["osm_n2"]["opening_hours"]) == ("restaurant", None)
    assert (found["osm_n5"]["name"], found["osm_n5"]["timezone"]) == ("Vasantha Bhavan", "Asia/Kolkata")
    assert found["osm_n5"]["alternate_names"] == ["வசந்த பவன்"]
    assert found["osm_n6"]["name"] == "காபி"
    assert found["osm_n7"]["name"] == "City Bank"
    assert 40.0 < found["osm_w20"]["latitude"] < 40.2


def test_search_by_tamil_or_english_including_favorites_and_reimport(client, auth):
    from unicodedata import normalize
    from tests.conftest import headers_for

    pytest.importorskip("osmium")
    from app.import_places import to_place

    tags = {"name": "கோவை உணவகம்", "name:en": "Kovai Cafe", "amenity": "restaurant"}
    place = to_place(tags, "bilingual", 13.04, 80.23)
    db.save_places([place])
    headers = headers_for(auth[0])
    try:
        assert client.post("/favorites/bilingual", headers=headers).is_success
        for favorites in (True, False):
            for query in ("கோவை", normalize("NFD", "கோவை"), "KOVAI", "உணவகம்"):
                result = client.get("/places/search", params={"q": query, "favorites_only": favorites}, headers=headers)
                [match] = result.json()["items"]
                assert match["name"] == "Kovai Cafe"
                assert match["alternateNames"] == [tags["name"]]
        renamed = {"name": "Kovai Cafe", "name:ta": "வசந்த பவன்", "amenity": "restaurant"}
        db.save_places([to_place(renamed, "bilingual", 13.04, 80.23)])
        assert ids(client, "/search?q=வசந்த") == ["bilingual"]
        assert ids(client, "/search?q=கோவை") == []
        assert db.favorite_ids(auth[1]) == {"bilingual"}
    finally:
        db.run("delete from places where place_id = 'bilingual'")


def test_tied_places_have_stable_non_overlapping_pages(client):
    rows = [
        dict(place_id=f"page-{i:02}", name="Page test", type="cafe", latitude=13.04, longitude=80.23,
             address="", phone=None, timezone="Asia/Kolkata", opening_hours="24/7")
        for i in reversed(range(43))
    ]
    db.save_places(rows)
    try:
        for sort in ("near", "queue", "rating", "name"):
            pages = [
                client.get("/places/search", params=dict(q="Page test", lat=13.04, lng=80.23,
                           sort=sort, offset=offset, limit=20)).json()
                for offset in (0, 20, 40)
            ]
            assert all(page["total"] == 43 for page in pages)
            assert [p["placeId"] for page in pages for p in page["items"]] == [f"page-{i:02}" for i in range(43)]
    finally:
        db.run("delete from places where place_id = any(%s)", [r["place_id"] for r in rows])
