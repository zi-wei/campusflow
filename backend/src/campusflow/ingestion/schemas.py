from datetime import datetime
from enum import StrEnum
from uuid import UUID

from pydantic import BaseModel, Field, field_validator


class CaptureMethod(StrEnum):
    NOTIFICATION = "NOTIFICATION"
    ACCESSIBILITY = "ACCESSIBILITY"
    SCREEN_OCR = "SCREEN_OCR"


class NotificationEventIn(BaseModel):
    source_channel_key: UUID
    capture_method: CaptureMethod
    occurred_at: datetime
    sender_label: str | None = Field(default=None, max_length=240)
    source_event_key: str | None = Field(default=None, max_length=240)
    normalized_text: str = Field(min_length=1, max_length=20_000)
    adapter_version: str = Field(min_length=1, max_length=80)


class EventAccepted(BaseModel):
    event_id: UUID
    duplicate: bool
    canonical_event_id: UUID


class NotificationBatchItem(NotificationEventIn):
    client_event_key: UUID

    @field_validator("client_event_key")
    @classmethod
    def require_uuid7(cls, value: UUID) -> UUID:
        if value.version != 7:
            raise ValueError("client_event_key must be UUIDv7")
        return value


class NotificationBatchIn(BaseModel):
    events: list[NotificationBatchItem] = Field(min_length=1, max_length=100)


class NotificationBatchAccepted(BaseModel):
    results: list[EventAccepted]
