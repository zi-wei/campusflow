import enum
import uuid
from datetime import datetime

from sqlalchemy import DateTime, Enum, ForeignKey, String, Uuid
from sqlalchemy.orm import Mapped, mapped_column

from campusflow.db import Base


class Reliability(str, enum.Enum):
    HIGH = "HIGH"
    MEDIUM = "MEDIUM"
    LOW = "LOW"


class SourceChannel(Base):
    __tablename__ = "source_channels"

    source_channel_key: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True)
    user_id: Mapped[uuid.UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), index=True
    )
    app_package: Mapped[str] = mapped_column(String(160))
    display_name: Mapped[str | None] = mapped_column(String(240))
    reliability: Mapped[Reliability] = mapped_column(Enum(Reliability))
    adapter_version: Mapped[str] = mapped_column(String(80))
    source_app_version: Mapped[str] = mapped_column(String(80))
    bound_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), default=None)
