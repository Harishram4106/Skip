"""Load real places from an OpenStreetMap extract into the database.

    python -m app.import_places NewYork.osm.pbf

City extracts: https://download.bbbike.org/osm/bbbike/ (countries: download.geofabrik.de).
For a city without one, such as Chennai, the README has a query that fetches its places.
Run it again with a newer file to refresh; reviews, reports and favourites are kept.

Needs `pip install -r requirements-import.txt`. The data is (c) OpenStreetMap
contributors under the ODbL, which the app credits on its map.

# ponytail: a place that has since closed stays until deleted by hand. Compare ids
# against the previous import if that starts to matter.
"""

import re
import sys
from collections import Counter
from unicodedata import normalize

import osmium
from osmium.filter import KeyFilter
from tzfpy import get_tz

from app.database import db
from app.services import opening_hours

_AMENITIES = {
    "hospital": "hospital",
    "bank": "bank",
    "cafe": "cafe",
    "restaurant": "restaurant",
    "fast_food": "restaurant",
    "townhall": "government",
    "post_office": "government",
}


def place_type(tags) -> str | None:
    return "mall" if tags.get("shop") == "mall" else _AMENITIES.get(tags.get("amenity"))


def _location(item) -> tuple[str, float, float] | None:
    """(id, latitude, longitude); buildings use the middle of their outline."""
    if item.is_node():
        return f"osm_n{item.id}", item.location.lat, item.location.lon
    points = [(n.lat, n.lon) for ring in item.outer_rings() for n in ring if n.location.valid()]
    if not points:
        return None
    lats, lngs = zip(*points)
    kind = "w" if item.from_way() else "r"
    return f"osm_{kind}{item.orig_id()}", sum(lats) / len(lats), sum(lngs) / len(lngs)


def _names(tags) -> tuple[str, list[str]]:
    """Keep the existing display name and all distinct local and translated names."""
    names = [normalize("NFC", (tags.get(key) or "").strip()) for key in ("name", "name:en", "name:ta")]
    local, english, tamil = names
    primary = local if re.search("[A-Za-z]", local) else english or local or tamil
    return primary, [n for n in dict.fromkeys(names) if n and n != primary]


def to_place(tags, place_id: str, latitude: float, longitude: float) -> dict:
    street = " ".join(filter(None, (tags.get("addr:housenumber"), tags.get("addr:street"))))
    phone = tags.get("phone") or tags.get("contact:phone")
    hours = opening_hours.tidy(tags.get("opening_hours") or "")
    name, alternates = _names(tags)
    return {
        "place_id": place_id,
        "name": name,
        "alternate_names": alternates,
        "type": place_type(tags),
        "latitude": latitude,
        "longitude": longitude,
        "address": ", ".join(filter(None, (street, tags.get("addr:city")))),
        "phone": phone.split(";")[0].strip() if phone else None,
        "timezone": get_tz(longitude, latitude),
        # Anyone can edit the map, so some entries don't parse. Better unlisted than wrong.
        "opening_hours": hours if hours and opening_hours.is_valid(hours) else None,
    }


def read_places(path: str):
    named = KeyFilter("name", "name:ta", "name:en")
    for item in osmium.FileProcessor(path).with_areas(named).with_filter(named):
        # Closed outlines arrive a second time as areas, which have a usable middle.
        if item.is_way() or item.is_relation() or not place_type(item.tags):
            continue
        location = _location(item)
        if location:
            place = to_place(item.tags, *location)
            if place["name"]:
                yield place


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    places = list(read_places(sys.argv[1]))
    db.init()
    db.save_places(places)
    db.close()
    print(f"Saved {len(places)} places:", dict(Counter(p["type"] for p in places)))
    print("With opening hours:", sum(p["opening_hours"] is not None for p in places))
