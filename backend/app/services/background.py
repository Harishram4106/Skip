import asyncio
import logging
import os

from app.ai import retraining
from app.database import db
from app.services import photo_service, places_service

log = logging.getLogger(__name__)

SWEEP_INTERVAL_SECONDS = int(os.getenv("SWEEP_INTERVAL_SECONDS", "60"))


def sweep_expired_checkins() -> int:
    """Close check-ins that have passed their expiry. Returns how many were expired.

    Expired ones already stopped counting towards the queue; this lets the user
    check in again and records in their history that they were checked out.
    """
    expired = db.expired_active_checkins()
    for active in expired:
        try:
            places_service.expire_checkin(active)
        except Exception:
            log.exception("Failed to expire check-in for user %s", active.get("userId"))
    return len(expired)


def sweep() -> None:
    sweep_expired_checkins()
    db.purge_expired_tokens()
    db.purge_stale_reports()
    photo_service.empty_trash()


async def _loop(fn, interval_seconds: int, name: str):
    while True:
        # Work first: a free host sleeps when idle, so there is a backlog on waking.
        try:
            await asyncio.to_thread(fn)
        except Exception:
            log.exception("%s task failed; will retry next interval", name)
        await asyncio.sleep(interval_seconds)


def start_background_tasks() -> list[asyncio.Task]:
    tasks = [asyncio.create_task(_loop(sweep, SWEEP_INTERVAL_SECONDS, "sweeper"))]
    if retraining.INTERVAL_SECONDS > 0:
        # Check immediately on wake, then poll for new versions across replicas.
        poll = min(900, retraining.INTERVAL_SECONDS)
        tasks.append(asyncio.create_task(_loop(retraining.retrain_if_due, poll, "retraining")))
    return tasks
