import copy
from dataclasses import dataclass
from datetime import UTC, datetime
from uuid import UUID

from sqlalchemy import and_, or_, select
from sqlalchemy.ext.asyncio import AsyncSession

from campusflow.agent.models import Task, TaskSource, TaskVersion
from campusflow.agent.states import TaskState, transition_task
from campusflow.tasks.schemas import (
    EvidenceSnapshot,
    ReviewAction,
    TaskDetail,
    TaskReviewRequest,
    TaskSummary,
)


class TaskNotFoundError(Exception):
    pass


class TaskVersionConflictError(Exception):
    pass


@dataclass(frozen=True)
class TaskListResult:
    items: list[TaskSummary]
    next_position: tuple[datetime, UUID] | None


def _deadline(payload: dict) -> datetime | None:
    value = payload.get("deadline_value")
    if value is None and isinstance(payload.get("deadline"), dict):
        value = payload["deadline"].get("value")
    if isinstance(value, datetime):
        return value
    if isinstance(value, str):
        return datetime.fromisoformat(value)
    return None


def _summary(task: Task, version: TaskVersion) -> TaskSummary:
    return TaskSummary(
        id=task.id,
        title=str(version.payload.get("title", "待补充标题")),
        status=task.status,
        deadline=_deadline(version.payload),
        current_version=task.current_version,
    )


async def list_tasks(
    session: AsyncSession,
    user_id: UUID,
    cursor: tuple[datetime, UUID] | None,
    limit: int = 50,
) -> TaskListResult:
    query = (
        select(Task, TaskVersion)
        .join(
            TaskVersion,
            and_(
                TaskVersion.task_id == Task.id,
                TaskVersion.version_number == Task.current_version,
            ),
        )
        .where(Task.user_id == user_id, Task.deleted_at.is_(None))
    )
    if cursor is not None:
        updated_at, task_id = cursor
        query = query.where(
            or_(
                Task.updated_at < updated_at,
                and_(Task.updated_at == updated_at, Task.id < task_id),
            )
        )
    result = await session.execute(
        query.order_by(Task.updated_at.desc(), Task.id.desc()).limit(limit + 1)
    )
    rows = list(result.all())
    has_more = len(rows) > limit
    rows = rows[:limit]
    items = [_summary(task, version) for task, version in rows]
    next_position = (rows[-1][0].updated_at, rows[-1][0].id) if has_more and rows else None
    return TaskListResult(items, next_position)


async def get_task(session: AsyncSession, user_id: UUID, task_id: UUID) -> TaskDetail:
    task = await session.scalar(
        select(Task).where(
            Task.id == task_id,
            Task.user_id == user_id,
            Task.deleted_at.is_(None),
        )
    )
    if task is None:
        raise TaskNotFoundError
    versions = list(
        await session.scalars(
            select(TaskVersion)
            .where(TaskVersion.task_id == task.id)
            .order_by(TaskVersion.version_number)
        )
    )
    current = next(
        (item for item in versions if item.version_number == task.current_version), None
    )
    if current is None:
        raise TaskNotFoundError
    evidence = list(
        await session.scalars(
            select(TaskSource)
            .where(TaskSource.task_id == task.id)
            .order_by(TaskSource.occurred_at, TaskSource.id)
        )
    )
    summary = _summary(task, current)
    return TaskDetail(
        **summary.model_dump(),
        payload=current.payload,
        evidence=[
            EvidenceSnapshot(
                source_event_uuid=item.source_event_uuid,
                excerpt=item.excerpt,
                occurred_at=item.occurred_at,
                content_sha256=item.content_hash.hex(),
            )
            for item in evidence
        ],
        version_history=[item.version_number for item in versions],
    )


def _apply_correction(payload: dict, path: str, value) -> None:
    field = {
        "title": "title",
        "deadline.value": "deadline_value",
        "applicability": "applicability",
        "submission.url": "submission_url",
    }.get(path)
    if field is None:
        raise ValueError("UNSUPPORTED_CORRECTION_PATH")
    payload[field] = value


async def review_task(
    session: AsyncSession,
    user_id: UUID,
    task_id: UUID,
    body: TaskReviewRequest,
) -> TaskDetail:
    task = await session.scalar(
        select(Task)
        .where(
            Task.id == task_id,
            Task.user_id == user_id,
            Task.deleted_at.is_(None),
        )
        .with_for_update()
    )
    if task is None:
        raise TaskNotFoundError
    if task.current_version != body.expected_version:
        raise TaskVersionConflictError
    previous = await session.scalar(
        select(TaskVersion).where(
            TaskVersion.task_id == task.id,
            TaskVersion.version_number == task.current_version,
        )
    )
    if previous is None:
        raise TaskNotFoundError
    payload = copy.deepcopy(previous.payload)
    locked_paths = list(previous.user_locked_paths)
    for correction in body.corrections:
        _apply_correction(payload, correction.path, correction.value)
        if correction.path not in locked_paths:
            locked_paths.append(correction.path)
    if body.note:
        payload["review_note"] = body.note
    next_version = task.current_version + 1
    session.add(
        TaskVersion(
            task_id=task.id,
            version_number=next_version,
            payload=payload,
            user_locked_paths=locked_paths,
            created_at=datetime.now(UTC),
        )
    )
    target = (
        TaskState.IRRELEVANT
        if body.action == ReviewAction.MARK_IRRELEVANT
        else TaskState.APPLICABILITY_CHECKED
    )
    await transition_task(session, user_id, task.id, target)
    task.current_version = next_version
    task.updated_at = datetime.now(UTC)
    await session.flush()
    return await get_task(session, user_id, task.id)


async def delete_task(session: AsyncSession, user_id: UUID, task_id: UUID) -> None:
    task = await session.scalar(
        select(Task)
        .where(Task.id == task_id, Task.user_id == user_id)
        .with_for_update()
    )
    if task is None:
        raise TaskNotFoundError
    await session.delete(task)
    await session.flush()
