from datetime import UTC, datetime, timedelta
from enum import StrEnum
from uuid import UUID, uuid4

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from campusflow.agent.models import NoticeCluster, Task, WorkflowEvent


class TaskState(StrEnum):
    INGESTED = "INGESTED"
    FILTERED = "FILTERED"
    CONTEXT_COLLECTING = "CONTEXT_COLLECTING"
    EXTRACTED = "EXTRACTED"
    APPLICABILITY_CHECKED = "APPLICABILITY_CHECKED"
    MATERIALS_CHECKED = "MATERIALS_CHECKED"
    READY = "READY"
    FORM_DRAFTED = "FORM_DRAFTED"
    APPROVAL_REQUIRED = "APPROVAL_REQUIRED"
    USER_SUBMITTED = "USER_SUBMITTED"
    RECEIPT_VERIFIED = "RECEIPT_VERIFIED"
    DONE = "DONE"
    IRRELEVANT = "IRRELEVANT"
    WAITING_CONTEXT = "WAITING_CONTEXT"
    NEEDS_USER_REVIEW = "NEEDS_USER_REVIEW"
    CONFLICTING = "CONFLICTING"
    EXPIRED = "EXPIRED"
    CANCELLED = "CANCELLED"
    FAILED_RETRYABLE = "FAILED_RETRYABLE"
    FAILED_TERMINAL = "FAILED_TERMINAL"


F = TaskState.FAILED_RETRYABLE
T = TaskState.FAILED_TERMINAL
ALLOWED_TRANSITIONS: dict[TaskState | None, frozenset[TaskState]] = {
    None: frozenset({TaskState.INGESTED}),
    TaskState.INGESTED: frozenset({TaskState.FILTERED, F, T}),
    TaskState.FILTERED: frozenset(
        {TaskState.CONTEXT_COLLECTING, TaskState.IRRELEVANT, TaskState.CANCELLED, F, T}
    ),
    TaskState.CONTEXT_COLLECTING: frozenset(
        {
            TaskState.EXTRACTED,
            TaskState.WAITING_CONTEXT,
            TaskState.NEEDS_USER_REVIEW,
            TaskState.CONFLICTING,
            TaskState.CANCELLED,
            F,
            T,
        }
    ),
    TaskState.EXTRACTED: frozenset(
        {
            TaskState.APPLICABILITY_CHECKED,
            TaskState.NEEDS_USER_REVIEW,
            TaskState.CONFLICTING,
            TaskState.CANCELLED,
            F,
            T,
        }
    ),
    TaskState.APPLICABILITY_CHECKED: frozenset(
        {
            TaskState.MATERIALS_CHECKED,
            TaskState.IRRELEVANT,
            TaskState.WAITING_CONTEXT,
            TaskState.NEEDS_USER_REVIEW,
            TaskState.EXPIRED,
            TaskState.CANCELLED,
            F,
            T,
        }
    ),
    TaskState.MATERIALS_CHECKED: frozenset(
        {TaskState.READY, TaskState.WAITING_CONTEXT, TaskState.EXPIRED, TaskState.CANCELLED, F, T}
    ),
    TaskState.READY: frozenset(
        {TaskState.FORM_DRAFTED, TaskState.EXPIRED, TaskState.CANCELLED, F, T}
    ),
    TaskState.FORM_DRAFTED: frozenset(
        {TaskState.APPROVAL_REQUIRED, TaskState.WAITING_CONTEXT, TaskState.CANCELLED, F, T}
    ),
    TaskState.APPROVAL_REQUIRED: frozenset(
        {TaskState.FORM_DRAFTED, TaskState.USER_SUBMITTED, TaskState.CANCELLED, F, T}
    ),
    TaskState.USER_SUBMITTED: frozenset(
        {TaskState.APPROVAL_REQUIRED, TaskState.RECEIPT_VERIFIED, F, T}
    ),
    TaskState.RECEIPT_VERIFIED: frozenset({TaskState.DONE, F, T}),
    TaskState.WAITING_CONTEXT: frozenset(
        {TaskState.CONTEXT_COLLECTING, TaskState.EXPIRED, TaskState.CANCELLED, F, T}
    ),
    TaskState.NEEDS_USER_REVIEW: frozenset(
        {
            TaskState.APPLICABILITY_CHECKED,
            TaskState.IRRELEVANT,
            TaskState.WAITING_CONTEXT,
            TaskState.CANCELLED,
            F,
            T,
        }
    ),
    TaskState.CONFLICTING: frozenset(
        {TaskState.NEEDS_USER_REVIEW, TaskState.CANCELLED, F, T}
    ),
    TaskState.FAILED_RETRYABLE: frozenset(
        {
            TaskState.CONTEXT_COLLECTING,
            TaskState.EXTRACTED,
            TaskState.MATERIALS_CHECKED,
            TaskState.FORM_DRAFTED,
            TaskState.APPROVAL_REQUIRED,
            T,
        }
    ),
    TaskState.DONE: frozenset(),
    TaskState.IRRELEVANT: frozenset(),
    TaskState.EXPIRED: frozenset(),
    TaskState.CANCELLED: frozenset(),
    TaskState.FAILED_TERMINAL: frozenset(),
}


class InvalidWorkflowTransition(ValueError):
    pass


async def append_workflow_transition(
    session: AsyncSession,
    *,
    cluster_id: UUID,
    cluster_revision: int,
    task_id: UUID | None,
    from_state: TaskState | None,
    to_state: TaskState,
    correlation_id: UUID,
    reason_code: str | None = None,
) -> None:
    if to_state not in ALLOWED_TRANSITIONS[from_state]:
        raise InvalidWorkflowTransition(f"illegal workflow transition: {from_state} -> {to_state}")
    cluster = await session.scalar(
        select(NoticeCluster)
        .where(NoticeCluster.id == cluster_id)
        .with_for_update()
    )
    if cluster is None:
        raise LookupError("CLUSTER_NOT_FOUND")
    latest_occurred_at = await session.scalar(
        select(func.max(WorkflowEvent.occurred_at)).where(
            WorkflowEvent.cluster_id == cluster_id,
            WorkflowEvent.cluster_revision == cluster_revision,
        )
    )
    occurred_at = datetime.now(UTC)
    if latest_occurred_at is not None and occurred_at <= latest_occurred_at:
        occurred_at = latest_occurred_at + timedelta(microseconds=1)
    session.add(
        WorkflowEvent(
            task_id=task_id,
            cluster_id=cluster_id,
            cluster_revision=cluster_revision,
            from_state=from_state.value if from_state else None,
            to_state=to_state.value,
            reason_code=reason_code,
            correlation_id=correlation_id,
            occurred_at=occurred_at,
        )
    )
    await session.flush()


async def transition_task(
    session: AsyncSession,
    user_id: UUID,
    task_id: UUID,
    to_state: TaskState,
    *,
    correlation_id: UUID | None = None,
    reason_code: str | None = None,
) -> Task:
    task = await session.scalar(
        select(Task)
        .where(Task.id == task_id, Task.user_id == user_id, Task.deleted_at.is_(None))
        .with_for_update()
    )
    if task is None:
        raise LookupError("TASK_NOT_FOUND")
    cluster_revision = await session.scalar(
        select(NoticeCluster.revision).where(NoticeCluster.id == task.cluster_id)
    )
    if cluster_revision is None:
        raise LookupError("CLUSTER_NOT_FOUND")
    from_state = TaskState(task.status)
    await append_workflow_transition(
        session,
        cluster_id=task.cluster_id,
        cluster_revision=cluster_revision,
        task_id=task.id,
        from_state=from_state,
        to_state=to_state,
        correlation_id=correlation_id or uuid4(),
        reason_code=reason_code,
    )
    task.status = to_state.value
    task.updated_at = datetime.now(UTC)
    await session.flush()
    return task
