from datetime import datetime
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field

from campusflow.sources.models import Reliability


class SourceChannelCreate(BaseModel):
    source_channel_key: UUID
    app_package: str = Field(min_length=1, max_length=160)
    display_name: str = Field(min_length=1, max_length=240)
    reliability: Reliability
    adapter_version: str = Field(min_length=1, max_length=80)
    source_app_version: str = Field(min_length=1, max_length=80)


class SourceChannelUpdate(BaseModel):
    display_name: str | None = Field(default=None, min_length=1, max_length=240)
    reliability: Reliability | None = None
    adapter_version: str | None = Field(default=None, min_length=1, max_length=80)
    source_app_version: str | None = Field(default=None, min_length=1, max_length=80)


class SourceChannelRead(SourceChannelCreate):
    model_config = ConfigDict(from_attributes=True)

    bound_at: datetime
