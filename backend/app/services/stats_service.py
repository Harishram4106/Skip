"""Figures about people and predictions, each worked out from what really happened.

Where there is too little to go on they say so, rather than showing a number.
"""

from math import ceil

from app.database import db
from app.schemas.place import StatsResponse

_MIN_PEOPLE = 20
_MIN_REPORTS_HERE = 5
_MIN_REPORTS_ALIKE = 20


def for_user(user_id: str) -> StatsResponse:
    saved = db.time_saved(user_id)
    rank, note = _rank(**db.contribution_rank(user_id))
    return StatsResponse(**saved, rank=rank, rankNote=note)


def _rank(mine: int, people: int, atLeastMine: int) -> tuple[str | None, str]:
    if not mine:
        return None, "Review a place, add a photo or report a wait to join the ranking."
    if people < _MIN_PEOPLE:
        return None, f"Ranking starts once {_MIN_PEOPLE} people have posted in the last 30 days."
    posts = f"{mine} post{'s' if mine > 1 else ''} in the last 30 days"
    # Counting ties against you: if everyone has posted once, nobody is near the top.
    top = ceil(100 * atLeastMine / people)
    if top > 50:
        return None, f"{posts}. The ranking shows the top half."
    return f"Top {top}%", f"For your {posts}."


def confidence(place_id: str, place_type: str) -> str:
    """How close the estimates have come to what people then reported."""
    found = db.estimate_misses(place_id, place_type)
    if found["here"] >= _MIN_REPORTS_HERE:
        miss, source = found["hereMiss"], f"{found['here']} reports here"
    elif found["alike"] >= _MIN_REPORTS_ALIKE:
        miss, source = found["alikeMiss"], f"{found['alike']} reports at similar places"
    else:
        return "Too few reports yet to say how close this is."
    return f"Usually within {max(1, miss)} min, going by {source}."
