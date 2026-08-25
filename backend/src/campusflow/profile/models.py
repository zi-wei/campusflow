import uuid
from datetime import datetime

from sqlalchemy import JSON, DateTime, ForeignKey, String, UniqueConstraint, Uuid
from sqlalchemy.orm import Mapped, mapped_column

from campusflow.db import Base


class UserProfile(Base):
    __tablename__ = "user_profiles"

    user_id: Mapped[uuid.UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), primary_key=True
    )
    college: Mapped[str] = mapped_column(String(120))
    grade: Mapped[str] = mapped_column(String(40))
    major: Mapped[str] = mapped_column(String(120))
    class_name: Mapped[str] = mapped_column(String(80))


class ModelConsent(Base):
    __tablename__ = "consents"
    __table_args__ = (UniqueConstraint("user_id", "provider", "policy_version"),)

    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    user_id: Mapped[uuid.UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), index=True
    )
    provider: Mapped[str] = mapped_column(String(40))
    policy_url: Mapped[str] = mapped_column(String(500))
    policy_version: Mapped[str] = mapped_column(String(80))
    allowed_fields: Mapped[list[str]] = mapped_column(JSON)
    confirmed_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
