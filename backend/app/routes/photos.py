from fastapi import APIRouter, BackgroundTasks, Depends, HTTPException, Request
from fastapi.responses import FileResponse

from app.database import db
from app.schemas.photo import (
    BlockedUser,
    ContentReportRequest,
    ModerationDecision,
    ModerationItem,
    ModerationLookup,
    PhotoResponse,
)
from app.services import moderation_service, photo_service
from app.utils import storage
from app.utils.deps import get_current_user, get_optional_user, get_verified_user
from app.utils.rate_limit import rate_limit

router = APIRouter(tags=["photos"])


# ─── Photos ───────────────────────────────────────────────────────────────────

async def _photo_bytes(request: Request) -> bytes:
    """The request body, given up on as soon as it is too big rather than once it has all
    arrived.
    """
    data = bytearray()
    async for chunk in request.stream():
        data += chunk
        if len(data) > photo_service.MAX_BYTES:
            raise HTTPException(status_code=413, detail="That photo is too large")
    return bytes(data)


@router.get("/places/{place_id}/photos", response_model=list[PhotoResponse])
def get_photos(place_id: str, user: dict | None = Depends(get_optional_user)):
    return photo_service.list_for_place(place_id, user["user_id"] if user else None)


# The user is checked first, so strangers can't make the server read large uploads.
@router.post("/places/{place_id}/photos", response_model=PhotoResponse)
def add_photo(
    place_id: str, user: dict = Depends(get_verified_user), data: bytes = Depends(_photo_bytes)
):
    return photo_service.add(user["user_id"], place_id, data)


@router.delete("/photos/{photo_id}")
def delete_photo(photo_id: str, background: BackgroundTasks, user: dict = Depends(get_current_user)):
    photo_service.delete(user["user_id"], photo_id)
    background.add_task(photo_service.empty_trash)
    return {"message": "Photo deleted"}


@router.get("/photo-files/{name}", include_in_schema=False)
def photo_file(name: str):
    """Development only: in production, photos come straight from Supabase."""
    folder = storage.local_dir()
    path = (folder / name).resolve() if folder else None
    if path is None or path.parent != folder.resolve() or not path.is_file():
        raise HTTPException(status_code=404, detail="Not found")
    return FileResponse(path, media_type="image/jpeg")


# ─── Reporting and blocking ───────────────────────────────────────────────────

@router.post("/content-reports")
def report_content(
    req: ContentReportRequest, background: BackgroundTasks, user: dict = Depends(get_verified_user)
):
    moderation_service.report(user["user_id"], req, background)
    return {"message": "Thanks. We'll take a look."}


@router.get("/blocks", response_model=list[BlockedUser])
def get_blocks(user: dict = Depends(get_current_user)):
    return db.blocked_users(user["user_id"])


@router.put("/blocks/{user_id}")
def block(user_id: str, user: dict = Depends(get_current_user)):
    if user_id == user["user_id"]:
        raise HTTPException(status_code=400, detail="You can't block yourself")
    if db.get_user_by_id(user_id) is None:
        raise HTTPException(status_code=404, detail="That person no longer has an account")
    db.block(user["user_id"], user_id)
    return {"message": "Blocked. You won't see their posts."}


@router.delete("/blocks/{user_id}")
def unblock(user_id: str, user: dict = Depends(get_current_user)):
    db.unblock(user["user_id"], user_id)
    return {"message": "Unblocked"}


# ─── Deciding about reported posts ────────────────────────────────────────────

@router.post("/moderation", response_model=ModerationItem, dependencies=[Depends(rate_limit)])
def moderation_item(req: ModerationLookup):
    return moderation_service.look_up(req.token)


@router.post("/moderation/decide", dependencies=[Depends(rate_limit)])
def moderation_decide(req: ModerationDecision, background: BackgroundTasks):
    message = moderation_service.decide(req.token, req.action)
    background.add_task(photo_service.empty_trash)
    return {"message": message}
