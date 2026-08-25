from dataclasses import dataclass
from datetime import UTC, datetime
from uuid import UUID, uuid4

from sqlalchemy import select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from campusflow.agent.clustering import ClusterCandidate, first_url, should_join_cluster
from campusflow.agent.models import AgentRun, ClusterEvent, NoticeCluster
from campusflow.agent.states import TaskState, append_workflow_transition
from campusflow.ingestion.models import RawNotificationEvent


@dataclass(frozen=True)
class ClusterAssignment:
    cluster_id: UUID
    revision: int
    agent_run_id: UUID


async def _existing_assignment(
    session: AsyncSession, event_id: UUID
) -> ClusterAssignment | None:
    row = await session.execute(
        select(ClusterEvent, AgentRun)
        .join(
            AgentRun,
            (AgentRun.cluster_id == ClusterEvent.cluster_id)
            & (AgentRun.cluster_revision == ClusterEvent.cluster_revision),
        )
        .where(ClusterEvent.event_id == event_id)
    )
    result = row.first()
    if result is None:
        return None
    cluster_event, run = result
    return ClusterAssignment(cluster_event.cluster_id, cluster_event.cluster_revision, run.id)


async def _latest_event(
    session: AsyncSession, cluster_id: UUID
) -> RawNotificationEvent | None:
    return await session.scalar(
        select(RawNotificationEvent)
        .join(ClusterEvent, ClusterEvent.event_id == RawNotificationEvent.id)
        .where(ClusterEvent.cluster_id == cluster_id)
        .order_by(ClusterEvent.added_at.desc(), ClusterEvent.id.desc())
        .limit(1)
    )


async def _choose_cluster(
    session: AsyncSession, event: RawNotificationEvent
) -> NoticeCluster | None:
    candidates = list(
        await session.scalars(
            select(NoticeCluster)
            .where(
                NoticeCluster.user_id == event.user_id,
                NoticeCluster.source_channel_key == event.source_channel_key,
            )
            .order_by(NoticeCluster.latest_at.desc(), NoticeCluster.id)
            .with_for_update()
        )
    )
    url = first_url(event.normalized_text)
    for cluster in candidates:
        latest = await _latest_event(session, cluster.id)
        if latest is None:
            continue
        candidate = ClusterCandidate(
            cluster_id=cluster.id,
            latest_text=latest.normalized_text,
            latest_url=first_url(latest.normalized_text),
            latest_at=latest.occurred_at,
        )
        if should_join_cluster(candidate, event.normalized_text, url, event.occurred_at):
            return cluster
    return None


async def assign_canonical_event(
    session: AsyncSession, user_id: UUID, event_id: UUID
) -> ClusterAssignment:
    existing = await _existing_assignment(session, event_id)
    if existing is not None:
        return existing
    event = await session.scalar(
        select(RawNotificationEvent)
        .where(
            RawNotificationEvent.id == event_id,
            RawNotificationEvent.user_id == user_id,
            RawNotificationEvent.duplicate_of_event_id.is_(None),
        )
        .with_for_update()
    )
    if event is None:
        raise LookupError("CANONICAL_EVENT_NOT_FOUND")

    try:
        async with session.begin_nested():
            cluster = await _choose_cluster(session, event)
            now = datetime.now(UTC)
            if cluster is None:
                cluster = NoticeCluster(
                    user_id=user_id,
                    source_channel_key=event.source_channel_key,
                    revision=0,
                    latest_at=event.occurred_at,
                    created_at=now,
                )
                session.add(cluster)
                await session.flush()
            revision = cluster.revision + 1
            cluster.revision = revision
            cluster.latest_at = max(cluster.latest_at, event.occurred_at)
            session.add(
                ClusterEvent(
                    cluster_id=cluster.id,
                    event_id=event.id,
                    cluster_revision=revision,
                    added_at=now,
                )
            )
            run = AgentRun(
                cluster_id=cluster.id,
                cluster_revision=revision,
                state="PENDING",
                attempts=0,
            )
            session.add(run)
            await session.flush()
            correlation_id = uuid4()
            await append_workflow_transition(
                session,
                cluster_id=cluster.id,
                cluster_revision=revision,
                task_id=None,
                from_state=None,
                to_state=TaskState.INGESTED,
                correlation_id=correlation_id,
            )
            await append_workflow_transition(
                session,
                cluster_id=cluster.id,
                cluster_revision=revision,
                task_id=None,
                from_state=TaskState.INGESTED,
                to_state=TaskState.FILTERED,
                correlation_id=correlation_id,
            )
            await append_workflow_transition(
                session,
                cluster_id=cluster.id,
                cluster_revision=revision,
                task_id=None,
                from_state=TaskState.FILTERED,
                to_state=TaskState.CONTEXT_COLLECTING,
                correlation_id=correlation_id,
            )
            assignment = ClusterAssignment(cluster.id, revision, run.id)
    except IntegrityError:
        winner = await _existing_assignment(session, event_id)
        if winner is None:
            raise
        return winner
    return assignment
