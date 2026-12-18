"""Photos people add to places."""

import logging
import threading
import uuid
from io import BytesIO

from fastapi import HTTPException
from PIL import Image, ImageOps

from app.database import db
from app.schemas.photo import PhotoResponse
from app.services import places_service
from app.utils import storage

log = logging.getLogger(__name__)

MAX_BYTES = 8 * 1024 * 1024
_MAX_PIXELS = 25_000_000
_FULL, _THUMB = 1280, 320
_PER_PLACE, _PER_DAY = 5, 20

# One at a time: decoding a large photo takes a good part of a small server's memory.
_decoding = threading.Lock()


def file_names(photo_id: str) -> list[str]:
    return [f"{photo_id}.jpg", f"{photo_id}_s.jpg"]


def to_response(row: dict) -> PhotoResponse:
    full, thumb = file_names(row["photoId"])
    return PhotoResponse(
        **row, url=storage.url(full), thumbUrl=storage.url(thumb), hidden=row["status"] == "hidden"
    )


def _shrink(data: bytes) -> list[bytes]:
    """The photo at two sizes, redrawn from its pixels.

    Redrawing drops everything else in the file, including the place and time phones
    record, and anything disguised as an image.
    """
    try:
        with _decoding, Image.open(BytesIO(data), formats=["JPEG", "PNG", "WEBP"]) as image:
            if image.width * image.height > _MAX_PIXELS:
                raise HTTPException(status_code=413, detail="That photo is too large")
            image.draft("RGB", (_FULL, _FULL))
            picture = ImageOps.exif_transpose(image).convert("RGB")
            sizes = []
            for limit in (_FULL, _THUMB):
                picture.thumbnail((limit, limit))
                out = BytesIO()
                picture.save(out, "JPEG", quality=80, optimize=True)
                sizes.append(out.getvalue())
            return sizes
    except HTTPException:
        raise
    except Exception:
        raise HTTPException(status_code=400, detail="That file isn't a photo we can read")


def add(user_id: str, place_id: str, data: bytes) -> PhotoResponse:
    if not storage.is_configured():
        raise HTTPException(status_code=503, detail="Photos aren't available right now")
    places_service.ensure_exists(place_id)
    here, today = db.photo_counts(user_id, place_id)
    if here >= _PER_PLACE:
        raise HTTPException(status_code=409, detail=f"You can add up to {_PER_PLACE} photos of a place")
    if today >= _PER_DAY:
        raise HTTPException(status_code=429, detail="That's enough photos for today. Try again tomorrow")

    photo_id = str(uuid.uuid4())
    files = dict(zip(file_names(photo_id), _shrink(data)))
    try:
        for name, jpeg in files.items():
            storage.save(name, jpeg)
        return to_response(db.put_photo(photo_id, place_id, user_id))
    except Exception:
        log.exception("Failed to store a photo")
        db.trash_files(list(files))
        raise HTTPException(status_code=503, detail="Couldn't save the photo. Please try again")


def list_for_place(place_id: str, viewer_id: str | None) -> list[PhotoResponse]:
    places_service.ensure_exists(place_id)
    return [to_response(r) for r in db.photos_for_place(place_id, viewer_id)]


def delete(user_id: str, photo_id: str) -> None:
    if not db.delete_photo(photo_id, user_id):
        raise HTTPException(status_code=404, detail="That photo no longer exists")


def empty_trash() -> None:
    """Deletes the files of removed photos. Whatever fails stays listed for next time."""
    names = db.trashed_files()
    if names and storage.is_configured():
        storage.delete(names)
        db.forget_files(names)
