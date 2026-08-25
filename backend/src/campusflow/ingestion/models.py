import uuid
from datetime import datetime

from sqlalchemy import DateTime, ForeignKey, LargeBinary, String, Text, UniqueConstraint, Uuid
from sqlalchemy.orm import Mapped, mapped_column

from campusflow.db import Base


class RawNotificationEvent(Base):
    __tablename__ = "raw_notification_events"
    __table_args__ = (UniqueConstraint("user_id", "idempotency_key"),)

    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    user_id: Mapped[uuid.UUID] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), index=True
    )
    source_channel_key: Mapped[uuid.UUID] = mapped_column(
        ForeignKey("source_channels.source_channel_key")
    )
    idempotency_key: Mapped[uuid.UUID] = mapped_column(Uuid)
    capture_method: Mapped[str] = mapped_column(String(24))
    occurred_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    sender_label: Mapped[str | None] = mapped_column(String(240), default=None)
    source_event_key: Mapped[str | None] = mapped_column(String(240), default=None)
    normalized_text: Mapped[str] = mapped_column(Text)
    content_fingerprint: Mapped[bytes] = mapped_column(LargeBinary(32), index=True)
    adapter_version: Mapped[str] = mapped_column(String(80))
    duplicate_of_event_id: Mapped[uuid.UUID | None] = mapped_column(
        ForeignKey("raw_notification_events.id", ondelete="SET NULL"), default=None
    )


class IdempotencyRecord(Base):
    __tablename__ = "idempotency_records"
    __table_args__ = (UniqueConstraint("scope_key", "route_name", "idempotency_key"),)

    id: Mapped[uuid.UUID] = mapped_column(Uuid, primary_key=True, default=uuid.uuid4)
    scope_key: Mapped[str] = mapped_column(String(160))
    user_id: Mapped[uuid.UUID | None] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=True
    )
    route_name: Mapped[str] = mapped_column(String(160))
    idempotency_key: Mapped[uuid.UUID] = mapped_column(Uuid)
    request_hash: Mapped[bytes] = mapped_column(LargeBinary(32))
    status_code: Mapped[int] = mapped_column()
    response_nonce: Mapped[bytes] = mapped_column(LargeBinary(12))
    response_ciphertext: Mapped[bytes] = mapped_column(LargeBinary)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
