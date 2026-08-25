from datetime import datetime

from pydantic import BaseModel, ConfigDict, Field, HttpUrl, field_validator

MODEL_ALLOWED_FIELDS = frozenset(
    {"message_text", "college", "grade", "major", "class_name"}
)


class ProfileData(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    college: str = Field(min_length=1, max_length=120)
    grade: str = Field(min_length=1, max_length=40)
    major: str = Field(min_length=1, max_length=120)
    class_name: str = Field(min_length=1, max_length=80)


class ModelConsentIn(BaseModel):
    provider: str = Field(pattern="^openai$")
    policy_url: HttpUrl
    policy_version: str = Field(min_length=1, max_length=80)
    allowed_fields: list[str]

    @field_validator("policy_url")
    @classmethod
    def require_official_https_policy(cls, value: HttpUrl) -> HttpUrl:
        if value.scheme != "https" or value.host != "platform.openai.com":
            raise ValueError("policy_url must use the official OpenAI HTTPS host")
        return value

    @field_validator("allowed_fields")
    @classmethod
    def require_exact_allowed_fields(cls, value: list[str]) -> list[str]:
        if len(value) != len(MODEL_ALLOWED_FIELDS) or set(value) != MODEL_ALLOWED_FIELDS:
            raise ValueError("allowed_fields must exactly match the CampusFlow model boundary")
        return value


class ModelConsentRead(ModelConsentIn):
    model_config = ConfigDict(from_attributes=True)

    confirmed_at: datetime


class ModelStatusRead(BaseModel):
    status: str = Field(pattern="^(READY|CONSENT_REQUIRED|MODEL_UNAVAILABLE)$")
    provider: str = "openai"
    model: str
    repair_action: str | None = None
