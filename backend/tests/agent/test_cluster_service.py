from datetime import UTC, datetime, timedelta
from uuid import UUID, uuid4

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from campusflow.agent.cluster_service import assign_canonical_event
from campusflow.agent.models import AgentRun, ClusterEvent, WorkflowEvent
from campusflow.auth.models import User
from campusflow.ingestion.fingerprint import event_fingerprint
from campusflow.ingestion.models import RawNotificationEvent
from campusflow.sources.models import Reliability, SourceChannel


async def create_source(db_session: AsyncSession) -> tuple[User, SourceChannel]:
    now = datetime.now(UTC)
    user = User(password_hash="test-hash", auth_epoch=0, recovery_codes_confirmed_at=now)
    db_session.add(user)
    await db_session.flush()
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
    return user, source


async def create_event(
    db_session: AsyncSession,
    user: User,
    source: SourceChannel,
    text: str,
    occurred_at: datetime,
) -> RawNotificationEvent:
    event = RawNotificationEvent(
        user_id=user.id,
        source_channel_key=source.source_channel_key,
        idempotency_key=uuid4(),
        capture_method="NOTIFICATION",
        occurred_at=occurred_at,
        sender_label="辅导员",
        normalized_text=text,
        content_fingerprint=event_fingerprint(text),
        adapter_version="wechat-notification-v1",
    )
    db_session.add(event)
    await db_session.flush()
    return event


async def workflow_states(
    db_session: AsyncSession, cluster_id: UUID, revision: int
) -> list[str]:
    rows = await db_session.scalars(
        select(WorkflowEvent)
        .where(
            WorkflowEvent.cluster_id == cluster_id,
            WorkflowEvent.cluster_revision == revision,
        )
        .order_by(WorkflowEvent.occurred_at, WorkflowEvent.id)
    )
    return [row.to_state for row in rows]


async def test_first_event_creates_revision_one_and_one_run(
    db_session: AsyncSession,
) -> None:
    user, source = await create_source(db_session)
    event = await create_event(
        db_session, user, source, "学籍登记", datetime.now(UTC)
    )

    assignment = await assign_canonical_event(db_session, user.id, event.id)
    run_count = await db_session.scalar(
        select(func.count()).select_from(AgentRun).where(AgentRun.cluster_id == assignment.cluster_id)
    )

    assert assignment.revision == 1
    assert run_count == 1
    assert await workflow_states(db_session, assignment.cluster_id, 1) == [
        "INGESTED",
        "FILTERED",
        "CONTEXT_COLLECTING",
    ]


async def test_supplement_creates_second_revision_and_unrelated_creates_new_cluster(
    db_session: AsyncSession,
) -> None:
    user, source = await create_source(db_session)
    now = datetime.now(UTC)
    first = await create_event(
        db_session,
        user,
        source,
        "学籍登记稍后发链接 https://x.example/a",
        now,
    )
    supplement = await create_event(
        db_session,
        user,
        source,
        "补充:学籍登记入口 https://x.example/a",
        now + timedelta(minutes=8),
    )
    unrelated = await create_event(
        db_session, user, source, "今晚停水", now + timedelta(minutes=9)
    )

    first_assignment = await assign_canonical_event(db_session, user.id, first.id)
    supplement_assignment = await assign_canonical_event(
        db_session, user.id, supplement.id
    )
    unrelated_assignment = await assign_canonical_event(db_session, user.id, unrelated.id)

    assert supplement_assignment.cluster_id == first_assignment.cluster_id
    assert supplement_assignment.revision == 2
    assert unrelated_assignment.cluster_id != first_assignment.cluster_id
    assert await workflow_states(db_session, supplement_assignment.cluster_id, 2) == [
        "INGESTED",
        "FILTERED",
        "CONTEXT_COLLECTING",
    ]


async def test_repeated_assignment_creates_one_cluster_event(
    db_session: AsyncSession,
) -> None:
    user, source = await create_source(db_session)
    event = await create_event(db_session, user, source, "奖学金申请", datetime.now(UTC))

    first = await assign_canonical_event(db_session, user.id, event.id)
    second = await assign_canonical_event(db_session, user.id, event.id)
    count = await db_session.scalar(
        select(func.count())
        .select_from(ClusterEvent)
        .where(ClusterEvent.event_id == event.id)
    )

    assert second == first
    assert count == 1
