from collections.abc import AsyncIterator, Iterator
from dataclasses import dataclass
from uuid import UUID

import pytest
from httpx import ASGITransport, AsyncClient
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from testcontainers.community.postgres import PostgresContainer

from campusflow.agent.models import NoticeCluster, Task, TaskSource, TaskVersion
from campusflow.auth.models import BootstrapState
from campusflow.auth.service import hasher
from campusflow.db import Base, get_session
from campusflow.ingestion.fingerprint import event_fingerprint
from campusflow.ingestion.models import RawNotificationEvent
from campusflow.main import create_app
from campusflow.sources.models import Reliability, SourceChannel


@dataclass(frozen=True)
class BootstrappedUser:
    access_token: str
    refresh_token: str
    recovery_codes: list[str]


@dataclass(frozen=True)
class BoundSource:
    source_channel_key: UUID


@pytest.fixture(scope="session")
def postgres_url() -> Iterator[str]:
    with PostgresContainer("postgres:16-alpine", driver="asyncpg") as postgres:
        yield postgres.get_connection_url()


@pytest.fixture
async def db_session(postgres_url: str) -> AsyncIterator[AsyncSession]:
    engine = create_async_engine(postgres_url)
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.create_all)
    factory = async_sessionmaker(engine, expire_on_commit=False)
    async with factory() as session:
        yield session
        await session.rollback()
    async with engine.begin() as connection:
        await connection.run_sync(Base.metadata.drop_all)
    await engine.dispose()


@pytest.fixture
async def api_client(db_session: AsyncSession) -> AsyncIterator[AsyncClient]:
    db_session.add(BootstrapState(id=1, token_hash=hasher.hash("test-bootstrap-token")))
    await db_session.commit()
    app = create_app()

    async def override_session() -> AsyncIterator[AsyncSession]:
        yield db_session

    app.dependency_overrides[get_session] = override_session
    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as client:
        yield client


@pytest.fixture
async def bootstrapped_user(api_client: AsyncClient) -> BootstrappedUser:
    response = await api_client.post(
        "/v1/auth/bootstrap",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc01"},
        json={
            "bootstrap_token": "test-bootstrap-token",
            "password": "correct horse battery staple",
            "device_id": "018f78c8-7517-7a0d-8ab4-3b7749f8cc11",
            "device_name": "Pixel Test",
        },
    )
    assert response.status_code == 201
    body = response.json()
    return BootstrappedUser(
        access_token=body["access_token"],
        refresh_token=body["refresh_token"],
        recovery_codes=body["recovery_codes"],
    )


@pytest.fixture
async def authorized_client(
    api_client: AsyncClient, bootstrapped_user: BootstrappedUser
) -> AsyncIterator[AsyncClient]:
    api_client.headers["Authorization"] = f"Bearer {bootstrapped_user.access_token}"
    confirmation = await api_client.post(
        "/v1/auth/recovery-codes/confirm",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc02"},
        json={"confirmed": True},
    )
    assert confirmation.status_code == 204
    yield api_client


@pytest.fixture
async def bound_source(authorized_client: AsyncClient) -> BoundSource:
    source_key = "018f78c8-7517-7a0d-8ab4-3b7749f8cc40"
    response = await authorized_client.post(
        "/v1/source-channels",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc41"},
        json={
            "source_channel_key": source_key,
            "app_package": "com.tencent.mm",
            "display_name": "测试通知群",
            "reliability": "MEDIUM",
            "adapter_version": "wechat-notification-v1",
            "source_app_version": "8.0.60",
        },
    )
    assert response.status_code == 201
    return BoundSource(source_channel_key=UUID(source_key))


@pytest.fixture
async def extracted_task(
    authorized_client: AsyncClient, db_session: AsyncSession
) -> Task:
    from datetime import UTC, datetime
    from uuid import uuid4

    from sqlalchemy import select

    from campusflow.auth.models import User

    user = await db_session.scalar(select(User).limit(1))
    assert user is not None
    now = datetime.now(UTC)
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
    db_session.add(source)
    await db_session.flush()
    event = RawNotificationEvent(
        user_id=user.id,
        source_channel_key=source.source_channel_key,
        idempotency_key=uuid4(),
        capture_method="NOTIFICATION",
        occurred_at=now,
        sender_label="辅导员",
        normalized_text="请完成学籍登记",
        content_fingerprint=event_fingerprint("请完成学籍登记"),
        adapter_version="wechat-notification-v1",
    )
    db_session.add(event)
    await db_session.flush()
    cluster = NoticeCluster(
        user_id=user.id,
        source_channel_key=source.source_channel_key,
        revision=1,
        latest_at=now,
        created_at=now,
    )
    db_session.add(cluster)
    await db_session.flush()
    task = Task(
        user_id=user.id,
        cluster_id=cluster.id,
        current_version=1,
        status="NEEDS_USER_REVIEW",
        updated_at=now,
    )
    db_session.add(task)
    await db_session.flush()
    db_session.add(
        TaskVersion(
            task_id=task.id,
            version_number=1,
            payload={
                "title": "学籍登记",
                "applicability": "RELEVANT",
                "deadline_value": None,
                "missing_information": [],
            },
            user_locked_paths=[],
            created_at=now,
        )
    )
    db_session.add(
        TaskSource(
            task_id=task.id,
            source_event_id=event.id,
            source_event_uuid=event.id,
            excerpt="请完成学籍登记",
            occurred_at=now,
            content_hash=event_fingerprint("请完成学籍登记"),
        )
    )
    await db_session.commit()
    return task
