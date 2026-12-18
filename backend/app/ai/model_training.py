import json
import os
from datetime import datetime, timezone

import joblib
import numpy as np
import pandas as pd
from sklearn.ensemble import RandomForestRegressor
from sklearn.metrics import mean_absolute_error, mean_squared_error
from sklearn.model_selection import train_test_split

from app.ai.data_generation import load_or_generate
from app.database import db

MODEL_PATH = os.path.join(os.path.dirname(__file__), "skip_rf_model.joblib")
FEATURE_NAMES_PATH = os.path.join(os.path.dirname(__file__), "skip_feature_names.json")
METRICS_PATH = os.path.join(os.path.dirname(__file__), "skip_model_metrics.json")

FEATURE_COLUMNS = ["hour", "weekday", "queue_count"]

# Below this many real observations, real data is too sparse to train on alone.
MIN_REAL_ROWS = max(1, int(os.getenv("MIN_REAL_ROWS_FOR_TRAINING", "500")))

# How many synthetic rows one real report outweighs.
REAL_WEIGHT = 2


def _build_features(df: pd.DataFrame, feature_names: list[str] | None = None) -> pd.DataFrame:
    """One-hot encode place_type alongside the numeric features.

    When `feature_names` is given (inference time), the result is reindexed
    to that exact column set/order so it matches what the model was trained on.
    """
    encoded = pd.get_dummies(df, columns=["place_type"], prefix="type")
    if feature_names is None:
        return encoded
    return encoded.reindex(columns=feature_names, fill_value=0)


def load_real_observations() -> pd.DataFrame:
    """User-reported waits reshaped into the model's training schema.

    Returns an empty frame if the table is unreachable or empty, so training
    always has the synthetic fallback available.
    """
    try:
        rows = db.training_rows()
    except Exception:
        return pd.DataFrame()

    return observations_frame(rows)


def observations_frame(rows: list[dict]) -> pd.DataFrame:
    if not rows:
        return pd.DataFrame()

    return pd.DataFrame(
        [
            {
                "place_type": r["type"],
                "hour": r["hour"],
                "weekday": r["weekday"],
                "queue_count": r["queueCount"],
                "wait_time": r["waitMinutes"],
            }
            for r in rows
        ]
    )


def build_training_frame(real: pd.DataFrame | None = None) -> tuple[pd.DataFrame, str]:
    """Pick the training set: real data once there's enough, else synthetic.

    Returns (frame, source) where source is 'mixed' or 'synthetic'. The frame's
    `is_real` column marks observed rows.
    """
    if real is None:
        real = load_real_observations()
    synthetic = load_or_generate().assign(is_real=False)

    if len(real) >= MIN_REAL_ROWS:
        # Keep synthetic rows as a prior so rarely-visited hours stay covered.
        return pd.concat([real.assign(is_real=True), synthetic], ignore_index=True), "mixed"
    return synthetic, "synthetic"


def train(real: pd.DataFrame) -> tuple[RandomForestRegressor, dict]:
    """Fit and evaluate one snapshot, without modifying the running model."""
    df, source = build_training_frame(real)

    features = _build_features(df[FEATURE_COLUMNS + ["place_type"]])
    target = df["wait_time"]

    x_train, x_test, y_train, y_test, real_train, real_test = train_test_split(
        features, target, df["is_real"], test_size=0.2, random_state=42
    )

    model = RandomForestRegressor(n_estimators=100, max_depth=12, random_state=42)
    model.fit(x_train, y_train, sample_weight=np.where(real_train, REAL_WEIGHT, 1))

    predictions = model.predict(x_test)
    metrics = {
        "trained_at": datetime.now(timezone.utc).isoformat(),
        "trained_on": source,
        "total_rows": int(len(df)),
        "real_observation_rows": len(real),
        "test_rows": int(len(y_test)),
        "mae": round(float(mean_absolute_error(y_test, predictions)), 2),
        "rmse": round(float(np.sqrt(mean_squared_error(y_test, predictions))), 2),
        "baseline_mae": round(float(mean_absolute_error(y_test, np.full_like(predictions, y_train.mean()))), 2),
    }

    if real_test.any():
        # The figure that matters: error against waits people actually reported.
        metrics["real_mae"] = round(
            float(mean_absolute_error(y_test[real_test], predictions[real_test.to_numpy()])), 2
        )

    return model, metrics


def train_and_save() -> dict:
    """Build the local fallback bundled with the API image."""
    model, metrics = train(load_real_observations())
    feature_names = list(model.feature_names_in_)
    joblib.dump(model, MODEL_PATH)
    with open(FEATURE_NAMES_PATH, "w") as f:
        json.dump(feature_names, f)
    with open(METRICS_PATH, "w") as f:
        json.dump(metrics, f, indent=2)

    return metrics


def load_metrics() -> dict | None:
    if not os.path.exists(METRICS_PATH):
        return None
    with open(METRICS_PATH) as f:
        return json.load(f)


def is_trained() -> bool:
    return os.path.exists(MODEL_PATH) and os.path.exists(FEATURE_NAMES_PATH)


def ensure_trained() -> None:
    """Local bootstrap. Production images already contain the fallback."""
    if not is_trained():
        train_and_save()


if __name__ == "__main__":
    result = train_and_save()
    print(json.dumps(result, indent=2))
