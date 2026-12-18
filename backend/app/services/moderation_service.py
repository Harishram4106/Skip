"""Reports about reviews and photos, and what is done about them.

A post several people report disappears at once and waits for a decision. Whoever runs
Skip decides through a link in an email, so there is no admin account to protect.
"""

import os
from datetime import datetime, timedelta, timezone

from fastapi import BackgroundTasks, HTTPException
from jose import JWTError, jwt

from app.database import db
from app.schemas.photo import ContentReportRequest, ModerationItem
from app.services import photo_service
from app.utils.email import send_email
from app.utils.public_url import public_url
from app.utils.security import JWT_ALGORITHM, jwt_secret

HIDE_AFTER = 3
_LINK_LIFETIME = timedelta(days=30)
_REASONS = {
    "offensive": "Offensive or sexual",
    "wrong_place": "Not about this place",
    "privacy": "Shows or names someone without permission",
    "spam": "Spam or advertising",
    "other": "Something else",
}


def report(reporter_id: str, req: ContentReportRequest, background: BackgroundTasks) -> None:
    post = db.get_post(req.kind, req.id)
    if post is None:
        raise HTTPException(status_code=404, detail="That has already been removed")
    if post["userId"] == reporter_id:
        raise HTTPException(status_code=400, detail="You can delete your own posts in My contributions")
    if not db.put_content_report(req.kind, req.id, reporter_id, req.reason):
        return  # they have already reported it

    count = len(db.content_reports(req.kind, req.id))
    if post["status"] == "kept":
        return  # already looked at and found fine
    if count == HIDE_AFTER:
        db.set_post_status(req.kind, req.id, "hidden")
    if count in (1, HIDE_AFTER):  # not one email per report
        background.add_task(_tell_operator, req.kind, req.id, post, count)


def _tell_operator(kind: str, post_id: str, post: dict, count: int) -> None:
    operator = os.getenv("CONTACT_EMAIL")
    if not operator:
        return
    state = "It is hidden until you decide." if count >= HIDE_AFTER else "It is still visible."
    send_email(
        to=operator,
        subject=f"Skip: a {kind} was reported",
        body=(
            f"A {kind} of {post['placeName']} by {post['userName']} has {count} "
            f"report{'s' if count > 1 else ''}. {state}\n\n"
            f"Look at it and decide:\n{public_url()}/moderate#{_sign(kind, post_id)}\n\n"
            "Anyone with this link can decide, so don't forward it. It works for 30 days."
        ),
    )


def _sign(kind: str, post_id: str) -> str:
    claims = {"type": "moderate", "kind": kind, "id": post_id, "exp": datetime.now(timezone.utc) + _LINK_LIFETIME}
    return jwt.encode(claims, jwt_secret(), algorithm=JWT_ALGORITHM)


def _open(token: str) -> tuple[str, str, dict]:
    try:
        claims = jwt.decode(token, jwt_secret(), algorithms=[JWT_ALGORITHM])
    except JWTError:
        claims = {}
    if claims.get("type") != "moderate":
        raise HTTPException(status_code=400, detail="This link is not valid or has expired")
    post = db.get_post(claims["kind"], claims["id"])
    if post is None:
        raise HTTPException(status_code=404, detail="Already removed. Nothing left to do")
    return claims["kind"], claims["id"], post


def look_up(token: str) -> ModerationItem:
    kind, post_id, post = _open(token)
    return ModerationItem(
        kind=kind,
        placeName=post["placeName"],
        userName=post["userName"],
        text=post.get("comment", ""),
        rating=post.get("rating"),
        photoUrl=photo_service.to_response(post).url if kind == "photo" else None,
        status=post["status"],
        reasons=[_REASONS[r["reason"]] for r in db.content_reports(kind, post_id)],
    )


def decide(token: str, action: str) -> str:
    kind, post_id, post = _open(token)
    if action == "keep":
        db.set_post_status(kind, post_id, "kept")
        return "Kept. Further reports won't hide it."
    if action == "suspend":
        db.suspend_user(post["userId"])
        return f"Everything {post['userName']} posted is removed, and they can't post again."
    db.remove_post(kind, post_id)
    return f"The {kind} is removed."
