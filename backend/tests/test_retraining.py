"""End-to-end publication, reload, and safety checks for scheduled training."""

import asyncio
from datetime import datetime
from itertools import product

import joblib
import numpy as np
import pandas as pd
import pytest

from app.ai import model_training, prediction, retraining
from app.database import db
from app.services import background


@pytest.fixture
def training(client, monkeypatch):
    original = prediction.current()
    monkeypatch.setattr(retraining, "INTERVAL_SECONDS", 86400)
    try:
        yield original
    finally:
        db.run("delete from reports where user_id = 'training-fixture'")
        db.run("delete from wait_models")
        prediction.activate(original)


def add_reports(n):
    db.run(
        """insert into reports (place_id, user_id, wait_minutes, timestamp)
           select 'bank_001', 'training-fixture', 60,
                  timestamptz '2026-01-01 14:00 UTC' + i * interval '1 day'
           from generate_series(1, %s) i""", n,
    )


def test_lookup_matches_the_forest_for_all_hours_and_queue_boundaries(client):
    model = joblib.load(model_training.MODEL_PATH)
    rows = list(product(["bank", "hospital", "other"], range(33), range(7), range(24)))
    frame = pd.DataFrame(rows, columns=["place_type", "queue_count", "weekday", "hour"])
    expected = model.predict(model_training._build_features(frame, list(model.feature_names_in_)))
    actual = prediction.predict([(kind, n, datetime(2026, 1, 5 + day, h)) for kind, n, day, h in rows])
    np.testing.assert_allclose(actual, expected, atol=1e-10)
    assert prediction.predict([("bank", 1_000_000, datetime(2026, 1, 5))])[0] == actual[32 * 168]


def test_training_reloads_the_published_snapshot_and_skips_unchanged_data(client, training, monkeypatch):
    add_reports(500)
    retraining.retrain_if_due()
    info = client.get("/model-info").json()
    assert info["trained_on"] == "mixed" and info["real_observation_rows"] >= 500
    assert info["version"] > 0 and info["real_mae"] >= 0
    sample = [("bank", 0, datetime(2026, 1, 5, 9))]
    trained = prediction.predict(sample)
    prediction.load_model()
    assert prediction.predict(sample)[0] < trained[0]
    retraining.refresh()
    assert prediction.predict(sample) == trained
    assert client.get("/model-info").json() == info

    def unexpected(*args):
        pytest.fail("should skip fitting")

    monkeypatch.setattr(model_training, "train", unexpected)
    db.run("update wait_models set published_at = now() - interval '2 days'")
    retraining.retrain_if_due()  # enough time, no change
    db.run("update wait_models set published_at = now()")
    add_reports(1)
    retraining.retrain_if_due()  # new data, too soon


def test_lock_sparse_data_and_failed_training_leave_model_intact(training, monkeypatch):
    def fail(*args):
        raise RuntimeError("fit failed")

    monkeypatch.setattr(model_training, "train", fail)
    retraining.retrain_if_due()
    add_reports(500)
    with db.connection() as other_worker:
        assert db.due_observations(other_worker, 500, 86400)
        retraining.retrain_if_due()
    with pytest.raises(RuntimeError, match="fit failed"):
        retraining.retrain_if_due()
    assert prediction.current() is training
    assert not db.newer_models(0)


def test_bad_fit_is_not_published(training, monkeypatch):
    add_reports(500)
    monkeypatch.setattr(model_training, "train", lambda _: (None, {
        "trained_on": "mixed", "mae": 15, "baseline_mae": 12,
    }))
    retraining.retrain_if_due()
    assert not db.newer_models(0)
    assert prediction.current() is training


def test_corrupt_publication_falls_back_to_previous_version(training):
    import hashlib

    data = training.values.tobytes()
    with db.connection() as conn:
        for _ in range(3):
            version = db.publish_model(conn, 1, training.metrics, training.categories, training.starts,
                                       data, hashlib.sha256(data).hexdigest())
    db.run("update wait_models set predictions = 'bad' where version = %s", version)
    retraining.refresh()
    assert len(db.newer_models(0)) == 2
    assert prediction.current().version == version - 1
    np.testing.assert_array_equal(prediction.current().values, training.values)


def test_background_scheduler_runs_on_wake_and_respects_pause(monkeypatch):
    async def run(interval):
        monkeypatch.setattr(retraining, "INTERVAL_SECONDS", interval)
        calls = []
        async def record(fn, seconds, name):
            calls.append((fn, seconds))
        monkeypatch.setattr(background, "_loop", record)
        await asyncio.gather(*background.start_background_tasks())
        return calls

    assert (retraining.retrain_if_due, 900) in asyncio.run(run(86400))
    assert len(asyncio.run(run(0))) == 1
