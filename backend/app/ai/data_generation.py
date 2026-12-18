import os
import random

import pandas as pd

CSV_PATH = os.path.join(os.path.dirname(__file__), "synthetic_queue_data.csv")

# Baseline wait (minutes) and which hours/weekdays run busy, per place type.
# Weekday: 0=Monday .. 6=Sunday.
PLACE_TYPE_PROFILES = {
    "hospital":   {"base": 25, "peak_hours": (9, 11), "busy_weekdays": range(0, 5)},
    "bank":       {"base": 12, "peak_hours": (11, 13), "busy_weekdays": range(0, 5)},
    "restaurant": {"base": 15, "peak_hours": (12, 13), "busy_weekdays": range(4, 7)},
    "government": {"base": 20, "peak_hours": (9, 11), "busy_weekdays": range(0, 5)},
    "mall":       {"base": 10, "peak_hours": (17, 19), "busy_weekdays": range(4, 7)},
    "cafe":       {"base": 8,  "peak_hours": (8, 9),   "busy_weekdays": range(0, 5)},
}


def _hour_effect(hour: int, peak_hours: tuple[int, int]) -> float:
    peak_center = (peak_hours[0] + peak_hours[1]) / 2
    distance = min(abs(hour - peak_center), 24 - abs(hour - peak_center))
    return max(0.0, 10 - distance * 1.5)


def generate(rows_per_combo: int = 15, seed: int = 42) -> pd.DataFrame:
    rng = random.Random(seed)
    records = []
    for place_type, profile in PLACE_TYPE_PROFILES.items():
        for hour in range(24):
            for weekday in range(7):
                for _ in range(rows_per_combo):
                    queue_count = rng.randint(0, 30)
                    weekday_bonus = 6.0 if weekday in profile["busy_weekdays"] else 0.0
                    wait = (
                        profile["base"]
                        + _hour_effect(hour, profile["peak_hours"])
                        + weekday_bonus
                        + queue_count * 1.4
                        + rng.gauss(0, 3)
                    )
                    records.append(
                        {
                            "place_type": place_type,
                            "hour": hour,
                            "weekday": weekday,
                            "queue_count": queue_count,
                            "wait_time": max(1, round(wait)),
                        }
                    )
    return pd.DataFrame.from_records(records)


def generate_and_save() -> pd.DataFrame:
    df = generate()
    df.to_csv(CSV_PATH, index=False)
    return df


def load_or_generate() -> pd.DataFrame:
    if os.path.exists(CSV_PATH):
        return pd.read_csv(CSV_PATH)
    return generate_and_save()
