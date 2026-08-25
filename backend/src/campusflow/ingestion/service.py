from datetime import timedelta
from uuid import UUID

from sqlalchemy import select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from campusflow.auth.routes import Principal
from campusflow.ingestion.fingerprint import canonical_text, event_fingerprint
from campusflow.ingestion.models import RawNotificationEvent
from campusflow.ingestion.schemas import EventAccepted, NotificationEventIn
from campusflow.sources.models import SourceChannel
from campusflow.sources.service import SourceNotFoundError


def _accepted(event: RawNotificationEvent, *, replayed: bool = False) -> EventAccepted:
    canonical_event_id = event.duplicate_of_event_id or event.id
    return EventAccepted(
        event_id=event.id,
        duplicate=replayed or event.duplicate_of_event_id is not None,
        canonical_event_id=canonical_event_id,
    )


async def _find_canonical_event(
    session: AsyncSession,
    principal: Principal,
    payload: NotificationEventIn,
    fingerprint: bytes,
) -> RawNotificationEvent | None:
    if payload.source_event_key is not None:
        source_match = await session.scalar(
            select(RawNotificationEvent)
            .where(
                RawNotificationEvent.user_id == principal.user_id,
                RawNotificationEvent.source_channel_key == payload.source_channel_key,
                RawNotificationEvent.source_event_key == payload.source_event_key,
            )
            .order_by(RawNotificationEvent.occurred_at, RawNotificationEvent.id)
            .limit(1)
        )
        if source_match is not None:
            return source_match

    return await session.scalar(
        select(RawNotificationEvent)
        .where(
            RawNotificationEvent.user_id == principal.user_id,
            RawNotificationEvent.source_channel_key == payload.source_channel_key,
            RawNotificationEvent.sender_label == payload.sender_label,
            RawNotificationEvent.content_fingerprint == fingerprint,
            RawNotificationEvent.capture_method != payload.capture_method.value,
            RawNotificationEvent.occurred_at
            >= payload.occurred_at - timedelta(seconds=120),
            RawNotificationEvent.occurred_at
            <= payload.occurred_at + timedelta(seconds=120),
        )
        .order_by(RawNotificationEvent.occurred_at, RawNotificationEvent.id)
        .limit(1)
    )


async def ingest_event(
    session: AsyncSession,
    principal: Principal,
    payload: NotificationEventIn,
    idempotency_key: UUID,
) -> EventAccepted:
    source = await session.scalar(
        select(SourceChannel).where(
            SourceChannel.source_channel_key == payload.source_channel_key,
            SourceChannel.user_id == principal.user_id,
            SourceChannel.deleted_at.is_(None),
        )
    )
    if source is None:
        raise SourceNotFoundError

    replayed = await session.scalar(
        select(RawNotificationEvent).where(
            RawNotificationEvent.user_id == principal.user_id,
            RawNotificationEvent.idempotency_key == idempotency_key,
        )
    )
    if replayed is not None:
        return _accepted(replayed, replayed=True)

    normalized_text = canonical_text(payload.normalized_text)
    fingerprint = event_fingerprint(normalized_text)
    canonical = await _find_canonical_event(session, principal, payload, fingerprint)
    canonical_id = None
    if canonical is not None:
        canonical_id = canonical.duplicate_of_event_id or canonical.id
    event = RawNotificationEvent(
        user_id=principal.user_id,
        source_channel_key=payload.source_channel_key,
        idempotency_key=idempotency_key,
        capture_method=payload.capture_method.value,
        occurred_at=payload.occurred_at,
        sender_label=payload.sender_label,
        source_event_key=payload.source_event_key,
        normalized_text=normalized_text,
        content_fingerprint=fingerprint,
        adapter_version=payload.adapter_version,
        duplicate_of_event_id=canonical_id,
    )
    try:
        async with session.begin_nested():
            session.add(event)
            await session.flush()
    except IntegrityError:
        winner = await session.scalar(
            select(RawNotificationEvent).where(
                RawNotificationEvent.user_id == principal.user_id,
                RawNotificationEvent.idempotency_key == idempotency_key,
            )
        )
        if winner is None:
            raise
        return _accepted(winner, replayed=True)
    return _accepted(event)
