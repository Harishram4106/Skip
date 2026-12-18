"""Where photo files live: Supabase Storage, or a folder on this machine in development.

A folder won't do on a real host: Render wipes its disk on every deploy.
"""

import logging
import os
from pathlib import Path

import httpx

log = logging.getLogger(__name__)

BUCKET = "photos"


def local_dir() -> Path | None:
    folder = os.getenv("PHOTO_DIR")
    return Path(folder) if folder else None


def _supabase_url() -> str:
    return os.environ["SUPABASE_URL"].rstrip("/") + "/storage/v1"


def _uses_supabase() -> bool:
    return bool(os.getenv("SUPABASE_URL") and os.getenv("SUPABASE_SECRET_KEY"))


def is_configured() -> bool:
    return _uses_supabase() or local_dir() is not None


def public_origin() -> str:
    """Where browsers load photos from, for a page's security policy."""
    return os.environ["SUPABASE_URL"].rstrip("/") if _uses_supabase() else "'self'"


def url(name: str) -> str:
    """A path on this server in development, so it works from an emulator too."""
    return f"{_supabase_url()}/object/public/{BUCKET}/{name}" if _uses_supabase() else f"/photo-files/{name}"


def _call(method: str, path: str, **kwargs) -> httpx.Response:
    key = os.environ["SUPABASE_SECRET_KEY"]
    headers = {"apikey": key} | kwargs.pop("headers", {})
    if key.startswith("eyJ"):  # the older kind of key, which is also a login token
        headers["Authorization"] = f"Bearer {key}"
    return httpx.request(method, _supabase_url() + path, headers=headers, timeout=30, **kwargs)


def prepare() -> None:
    """Creates the bucket on first use. Photos are public, as the places page is."""
    if _uses_supabase():
        try:
            made = _call("POST", "/bucket", json={"id": BUCKET, "name": BUCKET, "public": True})
            if made.is_error and "already exists" not in made.text:
                log.error("Supabase Storage isn't working (%s): %s", made.status_code, made.text[:200])
        except httpx.HTTPError:
            log.exception("Couldn't reach Supabase Storage")
    elif folder := local_dir():
        folder.mkdir(parents=True, exist_ok=True)


def save(name: str, jpeg: bytes) -> None:
    if not _uses_supabase():
        (local_dir() / name).write_bytes(jpeg)
        return
    headers = {"Content-Type": "image/jpeg", "Cache-Control": "max-age=3600"}
    response = _call("POST", f"/object/{BUCKET}/{name}", content=jpeg, headers=headers)
    if response.is_error:
        raise RuntimeError(f"Supabase refused a photo ({response.status_code}): {response.text[:200]}")


def delete(names: list[str]) -> None:
    """Raises if they might still be there, so the caller can try again later."""
    if not _uses_supabase():
        for name in names:
            (local_dir() / name).unlink(missing_ok=True)
        return
    _call("DELETE", f"/object/{BUCKET}", json={"prefixes": names}).raise_for_status()
