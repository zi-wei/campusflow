import asyncio
from collections.abc import AsyncIterator
from datetime import UTC, datetime
from pathlib import Path
from uuid import uuid4

import pytest
from alembic import command
from alembic.config import Config
from sqlalchemy import delete, update
from sqlalchemy.exc import DBAPIError
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine

from campusflow.agent.models import NoticeCluster, WorkflowEvent
from campusflow.auth.models import User
from campusflow.config import get_settings
from campusflow.sources.models import Reliability, SourceChannel


@pytest.fixture
async def migrated_session(postgres_url: str, monkeypatch) -> AsyncIterator[AsyncSession]:
    monkeypatch.setenv("CAMPUSFLOW_DATABASE_URL", postgres_url)
    get_settings.cache_clear()
    backend_root = Path(__file__).resolve().parents[2]
    alembic = Config(str(backend_root / "alembic.ini"))
    alembic.set_main_option("script_location", str(backend_root / "migrations"))
    alembic.set_main_option("prepend_sys_path", str(backend_root / "src"))
    await asyncio.to_thread(command.upgrade, alembic, "head")
    engine = create_async_engine(postgres_url)
    factory = async_sessionmaker(engine, expire_on_commit=False)
    async with factory() as session:
        yield session
    await engine.dispose()
    get_settings.cache_clear()


async def test_workflow_events_reject_update_and_delete(
    migrated_session: AsyncSession,
) -> None:
    now = datetime.now(UTC)
    user = User(password_hash="test-hash", auth_epoch=0, recovery_codes_confirmed_at=now)
    migrated_session.add(user)
    await migrated_session.flush()
    source = SourceChannel(
        source_channel_key=uuid4(),
        user_id=user.id,
        app_package="com.tencent.mm",
        display_name="测试通知群",
        reliability=Reliability.MEDIUM,
        adapter_version="wechat-notification-v1",
        source_app_version="8.0.60",
        bound_at=now,
    )
    migrated_session.add(source)
    await migrated_session.flush()
    cluster = NoticeCluster(
        user_id=user.id,
        source_channel_key=source.source_channel_key,
        revision=1,
        latest_at=now,
        created_at=now,
    )
    migrated_session.add(cluster)
    await migrated_session.flush()
    event = WorkflowEvent(
        cluster_id=cluster.id,
        cluster_revision=1,
        from_state=None,
        to_state="INGESTED",
        correlation_id=uuid4(),
        occurred_at=now,
    )
    migrated_session.add(event)
    await migrated_session.commit()

    with pytest.raises(DBAPIError, match="append-only"):
        async with migrated_session.begin_nested():
            await migrated_session.execute(
                update(WorkflowEvent)
                .where(WorkflowEvent.id == event.id)
                .values(to_state="FILTERED")
            )

    with pytest.raises(DBAPIError, match="append-only"):
        async with migrated_session.begin_nested():
            await migrated_session.execute(
                delete(WorkflowEvent).where(WorkflowEvent.id == event.id)
            )
