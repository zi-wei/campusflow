from datetime import UTC, datetime
from uuid import UUID

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from campusflow.agent.models import AuditEvent
from campusflow.sources.models import SourceChannel
from campusflow.sources.schemas import SourceChannelCreate, SourceChannelUpdate


class SourceKeyReusedError(Exception):
    pass


class SourceNotFoundError(Exception):
    pass


async def register_source(
    session: AsyncSession, user_id: UUID, body: SourceChannelCreate
) -> SourceChannel:
    existing = await session.scalar(
        select(SourceChannel)
        .where(SourceChannel.source_channel_key == body.source_channel_key)
        .with_for_update()
    )
    if existing is not None:
        expected = body.model_dump()
        actual = {
            "source_channel_key": existing.source_channel_key,
            "app_package": existing.app_package,
            "display_name": existing.display_name,
            "reliability": existing.reliability,
            "adapter_version": existing.adapter_version,
            "source_app_version": existing.source_app_version,
        }
        if existing.user_id != user_id or existing.deleted_at is not None or actual != expected:
            raise SourceKeyReusedError
        return existing
    source = SourceChannel(
        user_id=user_id,
        bound_at=datetime.now(UTC),
        **body.model_dump(),
    )
    session.add(source)
    await session.flush()
    return source


async def list_sources(session: AsyncSession, user_id: UUID) -> list[SourceChannel]:
    rows = await session.scalars(
        select(SourceChannel)
        .where(SourceChannel.user_id == user_id, SourceChannel.deleted_at.is_(None))
        .order_by(SourceChannel.bound_at)
    )
    return list(rows)


async def update_source(
    session: AsyncSession,
    user_id: UUID,
    source_channel_key: UUID,
    body: SourceChannelUpdate,
) -> SourceChannel:
    source = await session.scalar(
        select(SourceChannel)
        .where(
            SourceChannel.source_channel_key == source_channel_key,
            SourceChannel.user_id == user_id,
            SourceChannel.deleted_at.is_(None),
        )
        .with_for_update()
    )
    if source is None:
        raise SourceNotFoundError
    for field, value in body.model_dump(exclude_unset=True).items():
        setattr(source, field, value)
    await session.flush()
    return source


async def soft_delete_source(
    session: AsyncSession,
    user_id: UUID,
    source_channel_key: UUID,
    operation_id: UUID,
) -> None:
    source = await session.scalar(
        select(SourceChannel)
        .where(
            SourceChannel.source_channel_key == source_channel_key,
            SourceChannel.user_id == user_id,
        )
        .with_for_update()
    )
    if source is None:
        raise SourceNotFoundError
    if source.deleted_at is None:
        source.deleted_at = datetime.now(UTC)
        source.display_name = None
        session.add(
            AuditEvent(
                user_id=user_id,
                action="SOURCE_CHANNEL_DELETED",
                subject_type="SOURCE_CHANNEL",
                subject_id=source_channel_key,
                operation_id=operation_id,
                details={},
                created_at=datetime.now(UTC),
            )
        )
    await session.flush()
