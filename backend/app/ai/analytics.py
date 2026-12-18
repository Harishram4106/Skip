from app.ai.data_generation import load_or_generate

_cache: dict | None = None


def build_cache() -> None:
    """Load the synthetic dataset once and cache aggregate stats. Never reloaded per request."""
    global _cache
    df = load_or_generate()
    _cache = {
        "total_records": int(len(df)),
        "overall_avg_wait": round(float(df["wait_time"].mean()), 1),
        "avg_wait_by_place_type": {
            k: round(float(v), 1) for k, v in df.groupby("place_type")["wait_time"].mean().items()
        },
        "avg_wait_by_hour": {
            str(k): round(float(v), 1) for k, v in df.groupby("hour")["wait_time"].mean().items()
        },
        "busiest_hour": int(df.groupby("hour")["wait_time"].mean().idxmax()),
        "quietest_hour": int(df.groupby("hour")["wait_time"].mean().idxmin()),
    }


def is_cache_built() -> bool:
    return _cache is not None


def get_analytics() -> dict:
    return _cache
