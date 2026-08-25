from datetime import UTC, datetime
from uuid import uuid4

import pytest
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from campusflow.agent.models import NoticeCluster, Task, WorkflowEvent
from campusflow.agent.states import (
    ALLOWED_TRANSITIONS,
    InvalidWorkflowTransition,
    TaskState,
    append_workflow_transition,
    transition_task,
)
from campusflow.auth.models import User
from campusflow.sources.models import Reliability, SourceChannel

EXPECTED_STATES = {
    "INGESTED",
    "FILTERED",
    "CONTEXT_COLLECTING",
    "EXTRACTED",
    "APPLICABILITY_CHECKED",
    "MATERIALS_CHECKED",
    "READY",
    "FORM_DRAFTED",
    "APPROVAL_REQUIRED",
    "USER_SUBMITTED",
    "RECEIPT_VERIFIED",
    "DONE",
    "IRRELEVANT",
    "WAITING_CONTEXT",
    "NEEDS_USER_REVIEW",
    "CONFLICTING",
    "EXPIRED",
    "CANCELLED",
    "FAILED_RETRYABLE",
    "FAILED_TERMINAL",
}


async def create_cluster(db_session: AsyncSession) -> tuple[User, NoticeCluster]:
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
    cluster = NoticeCluster(
        user_id=user.id,
        source_channel_key=source.source_channel_key,
        revision=0,
        latest_at=now,
        created_at=now,
    )
    db_session.add(cluster)
    await db_session.flush()
    return user, cluster


def test_state_contract_is_exact() -> None:
    assert {state.value for state in TaskState} == EXPECTED_STATES


async def test_ordered_workflow_transitions_are_appended(db_session: AsyncSession) -> None:
    _, cluster = await create_cluster(db_session)
    correlation_id = uuid4()
    chain = [
        (None, TaskState.INGESTED),
        (TaskState.INGESTED, TaskState.FILTERED),
        (TaskState.FILTERED, TaskState.CONTEXT_COLLECTING),
    ]
    for from_state, to_state in chain:
        await append_workflow_transition(
            db_session,
            cluster_id=cluster.id,
            cluster_revision=cluster.revision,
            task_id=None,
            from_state=from_state,
            to_state=to_state,
            correlation_id=correlation_id,
        )

    events = list(
        await db_session.scalars(
            select(WorkflowEvent).order_by(WorkflowEvent.occurred_at, WorkflowEvent.id)
        )
    )
    assert [event.to_state for event in events] == [item[1].value for item in chain]


async def test_illegal_transition_is_rejected(db_session: AsyncSession) -> None:
    _, cluster = await create_cluster(db_session)
    with pytest.raises(InvalidWorkflowTransition):
        await append_workflow_transition(
            db_session,
            cluster_id=cluster.id,
            cluster_revision=cluster.revision,
            task_id=None,
            from_state=TaskState.INGESTED,
            to_state=TaskState.READY,
            correlation_id=uuid4(),
        )


@pytest.mark.parametrize(
    "terminal",
    [
        TaskState.DONE,
        TaskState.IRRELEVANT,
        TaskState.EXPIRED,
        TaskState.CANCELLED,
        TaskState.FAILED_TERMINAL,
    ],
)
def test_terminal_states_have_no_targets(terminal: TaskState) -> None:
    assert ALLOWED_TRANSITIONS[terminal] == frozenset()


async def test_transition_task_updates_owned_task_without_committing(
    db_session: AsyncSession,
) -> None:
    owner, cluster = await create_cluster(db_session)
    task = Task(
        user_id=owner.id,
        cluster_id=cluster.id,
        current_version=1,
        status=TaskState.INGESTED.value,
        updated_at=datetime.now(UTC),
    )
    db_session.add(task)
    await db_session.commit()

    transitioned = await transition_task(db_session, owner.id, task.id, TaskState.FILTERED)
    event_count = await db_session.scalar(
        select(func.count()).select_from(WorkflowEvent).where(WorkflowEvent.task_id == task.id)
    )

    assert transitioned.status == TaskState.FILTERED.value
    assert event_count == 1
    assert db_session.in_transaction()
    with pytest.raises(LookupError, match="TASK_NOT_FOUND"):
        await transition_task(db_session, uuid4(), task.id, TaskState.CONTEXT_COLLECTING)

    await db_session.rollback()
    await db_session.refresh(task)
    assert task.status == TaskState.INGESTED.value
