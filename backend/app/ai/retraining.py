"""Periodic training on reported waits, shared across API replicas through Postgres."""

import hashlib
import logging
import os
from dataclasses import replace

import numpy as np

from app.ai import model_training, prediction
from app.database import db

log = logging.getLogger(__name__)
INTERVAL_SECONDS = int(os.getenv("MODEL_RETRAIN_INTERVAL_SECONDS", "86400"))


def refresh() -> None:
    """Also runs on startup. Keep serving the last good snapshot on failure."""
    for record in db.newer_models(prediction.current().version):
        try:
            data = record["predictions"]
            if hashlib.sha256(data).hexdigest() != record["checksum"]:
                raise ValueError("Bad prediction checksum")
            values = np.frombuffer(data, dtype="<f8").reshape(
                len(record["categories"]) + 1, 7, 24, len(record["starts"])
            )
            snapshot = prediction.Snapshot(
                record["categories"], record["starts"], values, record["metrics"], record["version"]
            )
        except (TypeError, ValueError):
            log.exception("Invalid model version %s", record["version"])
            continue
        prediction.activate(snapshot)
        return


def retrain_if_due() -> None:
    """Run off the event loop. No files or live state change until the DB commits."""
    refresh()
    minimum = model_training.MIN_REAL_ROWS
    with db.connection() as conn:
        rows = db.due_observations(conn, minimum, INTERVAL_SECONDS)
        if len(rows) < minimum:
            return
        model, metrics = model_training.train(model_training.observations_frame(rows))
        if metrics["trained_on"] != "mixed" or not metrics["mae"] < metrics["baseline_mae"]:
            log.warning("Skipping model that failed the holdout baseline")
            return
        snapshot = prediction.compile_model(model, list(model.feature_names_in_), metrics)
        data = snapshot.values.tobytes()
        version = db.publish_model(
            conn, rows[-1]["id"], metrics, snapshot.categories, snapshot.starts,
            data, hashlib.sha256(data).hexdigest(),
        )
    prediction.activate(replace(snapshot, version=version))
    log.info("Published wait model %s using %s real reports", version, len(rows))
