from datetime import datetime
from enum import StrEnum
from uuid import UUID

from pydantic import BaseModel, Field


class ApplicabilityLabel(StrEnum):
    RELEVANT = "RELEVANT"
    IRRELEVANT = "IRRELEVANT"
    UNKNOWN = "UNKNOWN"


class EvidenceRef(BaseModel):
    event_id: UUID
    quote: str = Field(min_length=1, max_length=500)


class NoticeAnalysis(BaseModel):
    title: str = Field(min_length=1, max_length=200)
    category: str = Field(min_length=1, max_length=80)
    action: str = Field(min_length=1, max_length=500)
    applicability: ApplicabilityLabel
    applicability_reason: str = Field(max_length=500)
    deadline_original: str | None = Field(default=None, max_length=200)
    deadline_value: datetime | None = None
    required_material_names: list[str] = Field(default_factory=list, max_length=30)
    submission_url: str | None = None
    missing_information: list[str] = Field(default_factory=list, max_length=30)
    relation: str = Field(pattern="^(NEW|SUPPLEMENT|CORRECTION|CANCELLATION)$")
    evidence: list[EvidenceRef] = Field(min_length=1)
    confidence: float = Field(ge=0, le=1)


class ApprovalDescriptor(BaseModel):
    action: str = Field(pattern="^(BIND_CHANNEL|REVIEW_TASK|MODEL_CONSENT)$")
    data_scope: list[str]
    target: str
    evidence: list[EvidenceRef]
    cancellable: bool = True


class ToolResult(BaseModel):
    tool_name: str
    idempotency_key: UUID
    status: str = Field(pattern="^(OK|RETRYABLE_ERROR|TERMINAL_ERROR)$")
    error_code: str | None = None
    correlation_id: UUID
    payload: dict = Field(default_factory=dict)
