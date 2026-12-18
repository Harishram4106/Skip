"""The one wait estimate. Every wait shown anywhere in the app comes from here.

The model supplies the typical wait for this kind of place at this hour. Recent
reports from people who are actually there pull it towards what they see.
"""

from collections import defaultdict
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from math import expm1, log1p
from typing import NamedTuple

from app.ai import prediction as ai_prediction
from app.database import db

# A fresh report counts as much as the model; its weight halves every half-life.
REPORT_HALF_LIFE = timedelta(minutes=30)
REPORT_WINDOW = timedelta(hours=2)  # by then a report is worth 1/16


def crowd_level(wait_minutes: float) -> str:
    """Single source of truth for wait -> crowd label."""
    return "Low" if wait_minutes < 15 else "Moderate" if wait_minutes < 30 else "High"


class Query(NamedTuple):
    place_id: str
    place_type: str
    queue_count: int
    at: datetime  # in the place's own timezone: the model learned local busy hours


@dataclass(frozen=True)
class Estimate:
    wait: int
    report_count: int
    latest_report_at: str | None

    @property
    def crowd_level(self) -> str:
        return crowd_level(self.wait)


def _blend(typical: float, reports: list[dict], at: datetime) -> int:
    # Averaged on a log scale: a single wild report (600 min against a typical 30)
    # moves the estimate much less than it would a plain mean.
    total, weight = log1p(typical), 1.0
    for report in reports:
        age = max(timedelta(0), at - datetime.fromisoformat(report["timestamp"]))
        w = 0.5 ** (age / REPORT_HALF_LIFE)
        total += w * log1p(report["waitMinutes"])
        weight += w
    return max(1, round(expm1(total / weight)))


def estimate(queries: list[Query]) -> list[Estimate]:
    if not queries:
        return []
    reports = defaultdict(list)
    since = datetime.now(timezone.utc) - REPORT_WINDOW
    for report in db.latest_reports(list({q.place_id for q in queries}), since):
        reports[report["placeId"]].append(report)
    typical = ai_prediction.predict([(q.place_type, q.queue_count, q.at) for q in queries])
    return [
        Estimate(
            _blend(wait, reports[q.place_id], q.at),
            len(reports[q.place_id]),
            max((r["timestamp"] for r in reports[q.place_id]), default=None),
        )
        for q, wait in zip(queries, typical)
    ]
