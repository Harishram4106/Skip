"""Serve a single immutable snapshot of the forest's predictions and metrics."""

import json
import os
from bisect import bisect_right
from dataclasses import dataclass
from datetime import datetime
from functools import lru_cache
from itertools import product

import joblib
import numpy as np
import pandas as pd

from app.ai import model_training
from app.ai.model_training import FEATURE_NAMES_PATH, MODEL_PATH, _build_features


@dataclass(frozen=True)
class Snapshot:
    categories: list[str]
    starts: list[int]
    values: np.ndarray
    metrics: dict
    version: int = 0  # 0 is the bundled model

    def __post_init__(self):
        if not self.starts or self.starts[0] != 0 or self.starts != sorted(set(self.starts)):
            raise ValueError("Invalid queue intervals")
        if self.values.shape != (len(self.categories) + 1, 7, 24, len(self.starts)):
            raise ValueError("Invalid prediction dimensions")
        if not np.isfinite(self.values).all() or self.values.min() < 0:
            raise ValueError("Invalid predicted waits")
        self.values.setflags(write=False)

    def lookup(self, category: str, queue: int, at: datetime) -> float:
        # Unknown types have all their one-hot columns zero, as in training.
        index = self.categories.index(category) if category in self.categories else -1
        return float(self.values[index, at.weekday(), at.hour, bisect_right(self.starts, queue) - 1])


def compile_model(model, names: list[str], metrics: dict) -> Snapshot:
    """Tabulate the exact forest output for every possible input.

    Queue counts are nonnegative integers. Between two consecutive tree splits
    every tree follows the same path, even for queues beyond the training range.
    The other inputs are categorical. Only numeric data needs to leave the trainer.
    """
    categories = [name.removeprefix("type_") for name in names if name.startswith("type_")]
    queue_index = names.index("queue_count")
    boundaries = {0}
    for estimator in model.estimators_:
        tree = estimator.tree_
        boundaries.update(int(t) + 1 for t in tree.threshold[tree.feature == queue_index])
    starts = sorted(boundaries)
    values = np.empty((len(categories) + 1, 7, 24, len(starts)), dtype="<f8")
    for i, category in enumerate([*categories, None]):
        frame = pd.DataFrame(product(range(7), range(24), starts),
                             columns=["weekday", "hour", "queue_count"])
        frame["place_type"] = category
        features = _build_features(frame, names)
        values[i] = model.predict(features).reshape(7, 24, len(starts))
    return Snapshot(categories, starts, values, metrics)


_active: Snapshot | None = None


@lru_cache(maxsize=1)
def _bundled(model_path: str, names_path: str, modified: tuple[int, ...]) -> Snapshot:
    with open(names_path) as f:
        names = json.load(f)
    return compile_model(joblib.load(model_path), names, model_training.load_metrics() or {})


def load_model() -> None:
    model_training.ensure_trained()
    modified = tuple(os.stat(path).st_mtime_ns for path in (MODEL_PATH, FEATURE_NAMES_PATH))
    activate(_bundled(MODEL_PATH, FEATURE_NAMES_PATH, modified))


def activate(snapshot: Snapshot) -> None:
    global _active
    _active = snapshot


def current() -> Snapshot:
    if _active is None:
        raise RuntimeError("Model has not been loaded")
    return _active


def is_model_loaded() -> bool:
    return _active is not None


def predict(rows: list[tuple[str, int, datetime]]) -> list[float]:
    """Typical waits before wait_service blends in recent reports."""
    snapshot = current()
    return [snapshot.lookup(*row) for row in rows]
