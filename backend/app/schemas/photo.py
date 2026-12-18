from typing import Literal

from pydantic import BaseModel, Field


class PhotoResponse(BaseModel):
    photoId: str
    placeId: str
    placeName: str
    userId: str
    userName: str
    url: str
    thumbUrl: str
    timestamp: str
    hidden: bool  # after reports, until someone has looked at it; only its owner sees this


class ContentReportRequest(BaseModel):
    kind: Literal["review", "photo"]
    id: str = Field(max_length=100)
    reason: Literal["offensive", "wrong_place", "privacy", "spam", "other"]


class BlockedUser(BaseModel):
    userId: str
    userName: str


class ModerationItem(BaseModel):
    kind: str
    placeName: str
    userName: str
    text: str
    rating: int | None
    photoUrl: str | None
    status: str
    reasons: list[str]


class ModerationLookup(BaseModel):
    token: str = Field(max_length=2000)


class ModerationDecision(ModerationLookup):
    action: Literal["keep", "remove", "suspend"]
