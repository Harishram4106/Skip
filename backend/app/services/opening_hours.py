"""Opening hours in OpenStreetMap's syntax, read on the place's own clock.

Handles weekday rules, several sessions a day, overnight hours and public holidays.
"""

import re
from datetime import datetime
from functools import lru_cache
from zoneinfo import ZoneInfo

from opening_hours import OpeningHours, State

# Assumed when a place doesn't list its hours. The app says so rather than
# presenting these as fact.
_USUAL = {
    "hospital": "24/7",
    "bank": "Mo-Fr 09:00-17:00",
    "cafe": "07:00-19:00",
    "restaurant": "11:00-22:00",
    "government": "Mo-Fr 09:00-17:00",
    "mall": "10:00-21:00",
}


@lru_cache(maxsize=5000)
def _parse(hours: str, timezone: str, latitude: float, longitude: float) -> OpeningHours:
    # Coordinates tell the library which country's public holidays apply.
    return OpeningHours(hours, timezone=ZoneInfo(timezone), coords=(latitude, longitude))


_DAY = "(?:Mo|Tu|We|Th|Fr|Sa|Su|PH|SH)"
_SPACED_DAYS = re.compile(rf"({_DAY}) *, +(?={_DAY})")


def tidy(hours: str) -> str:
    """Fixes a common slip in the map data: "Mo-Th, Su 09:00-17:00".

    Strictly, a comma and a space start a new rule, so that says open all day Monday to
    Thursday. A day right before the comma, with no time, shows a list was meant.
    """
    return _SPACED_DAYS.sub(r"\1,", hours)


def is_valid(hours: str) -> bool:
    try:
        OpeningHours(hours)
        return True
    except Exception:
        return False


def _schedule(place: dict) -> OpeningHours:
    hours = place["openingHours"] or _USUAL.get(place["type"], "24/7")
    # Rounded to about 10 km: enough to find the country, and neighbours share a parse.
    return _parse(hours, place["timezone"], round(place["latitude"], 1), round(place["longitude"], 1))


def is_open(place: dict, at: datetime) -> bool:
    """Whether a stored place is open at a given moment."""
    return _schedule(place).is_open(at)


def next_session(place: dict, now: datetime, until: datetime) -> tuple[datetime, datetime] | None:
    """The remaining open interval or the next one, including short openings."""
    for start, end, state, _ in _schedule(place).intervals(now, until):
        if state == State.OPEN:
            return start, end
    return None
