from datetime import datetime
from uuid import uuid4

from langgraph.checkpoint.memory import InMemorySaver
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from campusflow.agent.cluster_service import assign_canonical_event
from campusflow.agent.model_gateway import FakeModelGateway
from campusflow.agent.models import (
    AgentRun,
    ModelUsage,
    Task,
    TaskSource,
    TaskVersion,
    WorkflowEvent,
)
from campusflow.agent.schemas import NoticeAnalysis
from campusflow.auth.models import User
from campusflow.ingestion.fingerprint import event_fingerprint
from campusflow.ingestion.models import RawNotificationEvent
from campusflow.profile.models import ModelConsent, UserProfile
from campusflow.sources.models import Reliability, SourceChannel
from campusflow.worker import Worker


async def test_worker_persists_task_evidence_usage_and_states(
    db_session: AsyncSession,
) -> None:
    now = datetime.fromisoformat("2026-08-24T12:00:00+08:00")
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
    event = RawNotificationEvent(
        user_id=user.id,
        source_channel_key=source.source_channel_key,
        idempotency_key=uuid4(),
        capture_method="NOTIFICATION",
        occurred_at=now,
        sender_label="辅导员",
        normalized_text="2023级同学请于8月28日18:00前完成学籍登记",
        content_fingerprint=event_fingerprint("2023级同学请于8月28日18:00前完成学籍登记"),
        adapter_version="wechat-notification-v1",
    )
    db_session.add(event)
    await db_session.flush()
    assignment = await assign_canonical_event(db_session, user.id, event.id)
    db_session.add(
        UserProfile(
            user_id=user.id,
            college="计算机学院",
            grade="2023级",
            major="软件工程",
            class_name="1班",
        )
    )
    db_session.add(
        ModelConsent(
            user_id=user.id,
            provider="openai",
            policy_url="https://platform.openai.com/docs/guides/your-data",
            policy_version="fetched-2026-08-24",
            allowed_fields=[
                "message_text",
                "college",
                "grade",
                "major",
                "class_name",
            ],
            confirmed_at=now,
        )
    )
    await db_session.commit()
    analysis = NoticeAnalysis(
        title="学籍登记",
        category="registration",
        action="填写登记表",
        applicability="RELEVANT",
        applicability_reason="适用于2023级",
        deadline_original="8月28日18:00前",
        deadline_value=None,
        required_material_names=[],
        submission_url=None,
        missing_information=[],
        relation="NEW",
        evidence=[{"event_id": event.id, "quote": "完成学籍登记"}],
        confidence=0.95,
    )
    worker = Worker(FakeModelGateway([analysis]), InMemorySaver())
    run = await db_session.get(AgentRun, assignment.agent_run_id)
    assert run is not None

    await worker.process_run(db_session, run)

    task = await db_session.scalar(select(Task).where(Task.cluster_id == assignment.cluster_id))
    assert task is not None
    version = await db_session.scalar(select(TaskVersion).where(TaskVersion.task_id == task.id))
    evidence = await db_session.scalar(select(TaskSource).where(TaskSource.task_id == task.id))
    usage = await db_session.scalar(
        select(ModelUsage).where(ModelUsage.agent_run_id == assignment.agent_run_id)
    )
    states = list(
        await db_session.scalars(
            select(WorkflowEvent.to_state)
            .where(WorkflowEvent.task_id == task.id)
            .order_by(WorkflowEvent.occurred_at, WorkflowEvent.id)
        )
    )

    assert run.state == "COMPLETED"
    assert task.status == "APPLICABILITY_CHECKED"
    assert version is not None
    assert version.payload["deadline_value"] == "2026-08-28T18:00:00+08:00"
    assert evidence is not None and evidence.excerpt == "完成学籍登记"
    assert usage is not None and usage.provider == "fake"
    assert states == ["EXTRACTED", "APPLICABILITY_CHECKED"]
