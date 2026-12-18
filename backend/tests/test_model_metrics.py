"""Model evaluation: the numbers that say whether the model is any good."""

import pandas as pd

from app.ai import model_training


def test_model_info_reports_holdout_accuracy(client):
    body = client.get("/model-info").json()
    assert body["trained"] is True
    assert body["mae"] > 0
    assert body["trained_on"] in ("synthetic", "mixed", "real")


def test_model_beats_predict_the_mean_baseline(client):
    """A model that can't beat predicting the average isn't earning its keep."""
    body = client.get("/model-info").json()
    assert body["mae"] < body["baseline_mae"]


def test_build_training_frame_falls_back_to_synthetic_when_real_data_sparse(monkeypatch):
    monkeypatch.setattr(model_training, "load_real_observations", lambda: pd.DataFrame())
    df, source = model_training.build_training_frame()
    assert source == "synthetic"
    assert len(df) > 0


def test_build_training_frame_uses_real_data_once_threshold_met(monkeypatch):
    fake_real = pd.DataFrame(
        [
            {"place_type": "cafe", "hour": 9, "weekday": 1, "queue_count": 4, "wait_time": 20}
            for _ in range(model_training.MIN_REAL_ROWS)
        ]
    )
    monkeypatch.setattr(model_training, "load_real_observations", lambda: fake_real)
    df, source = model_training.build_training_frame()
    assert source == "mixed"
    # Each once: a duplicate could land in both the training and the test split.
    assert df["is_real"].sum() == len(fake_real)


def test_real_observation_loader_survives_unreachable_table(monkeypatch):
    """Training must never hard-fail just because the database is down."""
    from app.database import db

    def boom():
        raise RuntimeError("database down")

    monkeypatch.setattr(db, "training_rows", boom)
    assert model_training.load_real_observations().empty


def test_retraining_moves_the_model_towards_reports(monkeypatch, tmp_path):
    """End to end: banks that really take 60 minutes must stop predicting ~25."""
    reports = pd.DataFrame(
        [
            {"place_type": "bank", "hour": 9 + i % 8, "weekday": i % 7, "queue_count": 0, "wait_time": 60}
            for i in range(600)
        ]
    )
    monkeypatch.setattr(model_training, "load_real_observations", lambda: reports)
    for name in ("MODEL_PATH", "FEATURE_NAMES_PATH", "METRICS_PATH"):
        monkeypatch.setattr(model_training, name, str(tmp_path / name))

    metrics = model_training.train_and_save()
    assert metrics["trained_on"] == "mixed"
    assert metrics["real_mae"] < 15  # about 35 for the synthetic-only model
