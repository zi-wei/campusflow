from datetime import datetime
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, field_validator


class BootstrapRequest(BaseModel):
    bootstrap_token: str
    password: str = Field(min_length=12, max_length=128)
    device_id: UUID
    device_name: str = Field(min_length=1, max_length=120)


class TokenPair(BaseModel):
    access_token: str
    refresh_token: str
    token_type: str = "bearer"


class BootstrapResponse(TokenPair):
    recovery_codes: list[str]


class LoginRequest(BaseModel):
    password: str
    device_id: UUID
    device_name: str = Field(min_length=1, max_length=120)


class RefreshRequest(BaseModel):
    refresh_token: str


class RecoverRequest(BaseModel):
    recovery_code: str
    new_password: str = Field(min_length=12, max_length=128)


class RecoveryCodesConfirmRequest(BaseModel):
    confirmed: bool = Field(description="Must be true")

    @field_validator("confirmed")
    @classmethod
    def confirmation_must_be_true(cls, value: bool) -> bool:
        if not value:
            raise ValueError("confirmed must be true")
        return value


class LogoutRequest(BaseModel):
    refresh_token: str


class RecoverResponse(BaseModel):
    reauth_required: bool = True


class DeviceRead(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: UUID
    name: str
    first_login_at: datetime
    last_login_at: datetime
    revoked_at: datetime | None
