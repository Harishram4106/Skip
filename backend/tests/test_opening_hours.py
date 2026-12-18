from datetime import datetime
from zoneinfo import ZoneInfo

import pytest

from app.services import opening_hours

NEW_YORK = ZoneInfo("America/New_York")


def place(hours, kind="bank"):
    return {
        "openingHours": hours, "type": kind, "timezone": "America/New_York",
        "latitude": 40.7, "longitude": -74.0,
    }


@pytest.mark.parametrize(
    "hours,when,expected",
    [
        ("Mo-Fr 09:00-17:00", (2026, 12, 15, 12), True),    # Tuesday
        ("Mo-Fr 09:00-17:00", (2026, 12, 15, 17), False),   # closing time is exclusive
        ("Mo-Fr 09:00-17:00", (2026, 12, 13, 12), False),   # Sunday
        ("Mo-Fr 09:00-17:00; PH off", (2026, 12, 25, 12), False),  # Christmas, a Friday
        ("24/7", (2026, 12, 13, 3), True),
        ("22:00-06:00", (2026, 12, 15, 3), True),           # overnight
        ("22:00-06:00", (2026, 12, 15, 12), False),
        ("11:00-14:00,17:00-22:00", (2026, 12, 15, 15), False),  # shut between sittings
    ],
)
def test_listed_hours(hours, when, expected):
    assert opening_hours.is_open(place(hours), datetime(*when, tzinfo=NEW_YORK)) is expected


def test_hours_are_read_on_the_places_clock():
    noon_in_london = datetime(2026, 12, 15, 12, tzinfo=ZoneInfo("Europe/London"))  # 7 AM there
    assert opening_hours.is_open(place("09:00-17:00"), noon_in_london) is False


def test_unlisted_hours_assume_what_is_usual_for_the_type():
    sunday, three_am = datetime(2026, 12, 13, 12, tzinfo=NEW_YORK), datetime(2026, 12, 15, 3, tzinfo=NEW_YORK)
    assert opening_hours.is_open(place(None, "bank"), sunday) is False
    assert opening_hours.is_open(place(None, "cafe"), sunday) is True
    assert opening_hours.is_open(place(None, "hospital"), three_am) is True


def test_unreadable_hours_are_detected():
    assert opening_hours.is_valid("Mo-Fr 09:00-17:00")
    assert not opening_hours.is_valid("ask inside, usually mornings")


@pytest.mark.parametrize(
    "written,meant",
    [
        ("Mo-Th, Su 06:30-00:00; Fr, Sa 06:30-01:00", "Mo-Th,Su 06:30-00:00; Fr,Sa 06:30-01:00"),
        ("Mo, We, Fr 09:00-12:00", "Mo,We,Fr 09:00-12:00"),
        ("Mo-Fr 08:00-17:00, Sa 10:00-14:00", "Mo-Fr 08:00-17:00, Sa 10:00-14:00"),  # two real rules
        ("11:00-14:00, 17:00-22:00", "11:00-14:00, 17:00-22:00"),
    ],
)
def test_spaced_lists_of_days_are_read_as_lists(written, meant):
    assert opening_hours.tidy(written) == meant


def test_a_spaced_list_of_days_is_not_open_all_night():
    hours = opening_hours.tidy("Mo-Th, Su 06:30-00:00")
    assert opening_hours.is_open(place(hours), datetime(2026, 12, 16, 3, tzinfo=NEW_YORK)) is False
