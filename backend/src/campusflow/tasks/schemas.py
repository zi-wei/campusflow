from datetime import datetime
from enum import StrEnum
from typing import Any, Self
from uuid import UUID

from pydantic import BaseModel, Field, model_validator


class ReviewAction(StrEnum):
    CONFIRM = "CONFIRM"
    CORRECT = "CORRECT"
    MARK_IRRELEVANT = "MARK_IRRELEVANT"


class FieldCorrection(BaseModel):
    path: str = Field(pattern=r"^(title|deadline\.value|applicability|submission\.url)$")
    value: Any


class TaskReviewRequest(BaseModel):
    expected_version: int = Field(ge=1)
    action: ReviewAction
    corrections: list[FieldCorrection] = Field(default_factory=list, max_length=20)
    note: str | None = Field(default=None, max_length=1000)

    @model_validator(mode="after")
    def require_correction_for_correct_action(self) -> Self:
        if self.action == ReviewAction.CORRECT and not self.corrections:
            raise ValueError("CORRECT_REQUIRES_FIELD_CORRECTION")
        return self


class TaskSummary(BaseModel):
    id: UUID
    title: str
    status: str
    deadline: datetime | None
    current_version: int


class EvidenceSnapshot(BaseModel):
    source_event_uuid: UUID
    excerpt: str
    occurred_at: datetime
    content_sha256: str


class TaskDetail(TaskSummary):
    payload: dict[str, Any]
    evidence: list[EvidenceSnapshot]
    version_history: list[int]


class TaskPage(BaseModel):
    items: list[TaskSummary]
    next_cursor: str | None
