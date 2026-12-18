"""Optional natural-language explanation for a prediction, via the Gemini API.

Disabled unless GEMINI_API_KEY is set in backend/.env. When disabled - or when
the API errors, times out, or is slow - callers transparently fall back to the
templated reason, so this can never break a prediction response.
"""

import logging
import os
from datetime import datetime

import httpx

log = logging.getLogger(__name__)

GEMINI_MODEL = os.getenv("GEMINI_MODEL", "gemini-2.0-flash")
GEMINI_TIMEOUT_SECONDS = float(os.getenv("GEMINI_TIMEOUT_SECONDS", "4"))
_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent"

# ponytail: emptied outright when full. Swap for an LRU if that ever costs
# noticeable API calls.
_CACHE_LIMIT = 1000
_cache: dict[tuple, str] = {}


def is_enabled() -> bool:
    return bool(os.getenv("GEMINI_API_KEY"))


def _prompt(place_name: str, place_type: str, queue_count: int, wait: int, crowd: str, hour: int) -> str:
    return (
        "You write one-sentence explanations for queue wait-time predictions in a "
        "mobile app. Be concrete and factual, no more than 20 words, no greeting, "
        "no emoji.\n\n"
        f"Place: {place_name} (a {place_type})\n"
        f"Time of day: {hour}:00\n"
        f"People checked in through the app: {queue_count}\n"
        f"Predicted wait: {wait} minutes ({crowd} crowd)\n\n"
        "Explain why the wait is what it is."
    )


def explain(
    place_name: str,
    place_type: str,
    queue_count: int,
    wait: int,
    crowd_level: str,
    at: datetime,
) -> str | None:
    """Returns a generated sentence, or None to signal 'use the fallback'."""
    api_key = os.getenv("GEMINI_API_KEY")
    if not api_key:
        return None

    # Keyed by everything the prompt mentions: the text can quote any of it, so a
    # looser key would show one place's name or wait against another's.
    cache_key = (place_name, queue_count, wait, at.hour)
    if cache_key in _cache:
        return _cache[cache_key]

    try:
        response = httpx.post(
            _ENDPOINT.format(model=GEMINI_MODEL),
            params={"key": api_key},
            json={
                "contents": [
                    {
                        "parts": [
                            {
                                "text": _prompt(
                                    place_name, place_type, queue_count, wait, crowd_level, at.hour
                                )
                            }
                        ]
                    }
                ],
                "generationConfig": {"maxOutputTokens": 60, "temperature": 0.4},
            },
            timeout=GEMINI_TIMEOUT_SECONDS,
        )
        response.raise_for_status()
        text = response.json()["candidates"][0]["content"]["parts"][0]["text"].strip()
    except Exception as e:
        # Never let the LLM take down a prediction - fall back silently.
        log.warning("Gemini explanation unavailable (%s); using templated reason", type(e).__name__)
        return None

    if not text:
        return None
    if len(_cache) >= _CACHE_LIMIT:
        _cache.clear()
    _cache[cache_key] = text
    return text
