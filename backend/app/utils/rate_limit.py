import os
import time
from collections import defaultdict

from fastapi import HTTPException, Request

_WINDOW_SECONDS = 60
_MAX_REQUESTS = 5

# ponytail: single-process in-memory counter, resets on restart. Fine for one
# uvicorn worker; won't coordinate across multiple workers/instances - swap
# for Redis or API-Gateway-level throttling if this backend scales out.
_buckets: dict[tuple[str, str], tuple[float, int]] = defaultdict(lambda: (0.0, 0))


# Behind a proxy every request arrives from the proxy's address. Set this to the
# header that proxy overwrites with the real one. Never X-Forwarded-For: callers can
# forge its first entry and dodge the limit.
_IP_HEADER = os.getenv("CLIENT_IP_HEADER", "")


def _client_ip(request: Request) -> str:
    forwarded = request.headers.get(_IP_HEADER) if _IP_HEADER else None
    return forwarded or (request.client.host if request.client else "unknown")


def rate_limit(request: Request) -> None:
    key = (_client_ip(request), request.url.path)
    now = time.monotonic()
    # Forget addresses once they no longer count, as the privacy policy promises.
    for old in [k for k, (start, _) in list(_buckets.items()) if now - start >= _WINDOW_SECONDS]:
        _buckets.pop(old, None)
    window_start, count = _buckets[key]
    if now - window_start >= _WINDOW_SECONDS:
        window_start, count = now, 0
    count += 1
    _buckets[key] = (window_start, count)
    if count > _MAX_REQUESTS:
        raise HTTPException(status_code=429, detail="Too many attempts, try again later")
