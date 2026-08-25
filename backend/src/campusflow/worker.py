import asyncio
import hashlib
import json
from datetime import UTC, datetime, timedelta
from uuid import UUID, uuid4

from langgraph.checkpoint.postgres.aio import AsyncPostgresSaver
from openai import AsyncOpenAI
from sqlalchemy import or_, select
from sqlalchemy.ext.asyncio import AsyncSession

from campusflow.agent.model_gateway import (
    ContextEvent,
    ModelCallUsage,
    ModelGateway,
    ModelInvocation,
    NoticeContext,
)
from campusflow.agent.models import (
    AgentRun,
    ClusterEvent,
    ModelUsage,
    NoticeCluster,
    Task,
    TaskSource,
    TaskVersion,
)
from campusflow.agent.openai_gateway import ModelOutputInvalid, OpenAIModelGateway
from campusflow.agent.states import TaskState, append_workflow_transition
from campusflow.agent.token_budget import ContextBudgetExceeded
from campusflow.agent.workflow import build_graph
from campusflow.config import get_settings
from campusflow.db import SessionFactory
from campusflow.ingestion.models import RawNotificationEvent
from campusflow.profile.models import ModelConsent, UserProfile
from campusflow.profile.schemas import MODEL_ALLOWED_FIELDS


class Worker:
    def __init__(self, model: ModelGateway, checkpointer) -> None:
        self.model = model
        self.checkpointer = checkpointer

    async def claim_run(self, session: AsyncSession) -> AgentRun | None:
        now = datetime.now(UTC)
        run = await session.scalar(
            select(AgentRun)
            .where(
                AgentRun.state.in_(["PENDING", "FAILED_RETRYABLE"]),
                or_(AgentRun.lease_until.is_(None), AgentRun.lease_until < now),
            )
            .order_by(AgentRun.id)
            .with_for_update(skip_locked=True)
            .limit(1)
        )
        if run is None:
            return None
        run.state = "RUNNING"
        run.lease_until = now + timedelta(seconds=60)
        await session.commit()
        return run

    async def _ensure_task(
        self, session: AsyncSession, cluster: NoticeCluster
    ) -> Task:
        task = await session.scalar(
            select(Task).where(Task.cluster_id == cluster.id).with_for_update()
        )
        if task is None:
            task = Task(
                user_id=cluster.user_id,
                cluster_id=cluster.id,
                current_version=0,
                status=TaskState.CONTEXT_COLLECTING.value,
                updated_at=datetime.now(UTC),
            )
            session.add(task)
            await session.flush()
        return task

    async def _context(
        self, session: AsyncSession, cluster: NoticeCluster, revision: int
    ) -> NoticeContext:
        events = list(
            await session.scalars(
                select(RawNotificationEvent)
                .join(ClusterEvent, ClusterEvent.event_id == RawNotificationEvent.id)
                .where(
                    ClusterEvent.cluster_id == cluster.id,
                    ClusterEvent.cluster_revision <= revision,
                )
                .order_by(RawNotificationEvent.occurred_at, RawNotificationEvent.id)
            )
        )
        profile = await session.get(UserProfile, cluster.user_id)
        profile_data = {}
        if profile is not None:
            profile_data = {
                "college": profile.college,
                "grade": profile.grade,
                "major": profile.major,
                "class_name": profile.class_name,
            }
        return NoticeContext(
            events=[
                ContextEvent(
                    event_id=event.id,
                    occurred_at=event.occurred_at.isoformat(),
                    sender_label=event.sender_label,
                    text=event.normalized_text,
                )
                for event in events
            ],
            profile=profile_data,
        )

    async def _has_consent(self, session: AsyncSession, user_id: UUID) -> bool:
        consent = await session.scalar(
            select(ModelConsent)
            .where(ModelConsent.user_id == user_id, ModelConsent.provider == "openai")
            .order_by(ModelConsent.confirmed_at.desc())
            .limit(1)
        )
        return consent is not None and set(consent.allowed_fields) == MODEL_ALLOWED_FIELDS

    async def _persist_usage(
        self,
        session: AsyncSession,
        run: AgentRun,
        calls: tuple[ModelCallUsage, ...],
    ) -> None:
        now = datetime.now(UTC)
        session.add_all(
            [
                ModelUsage(
                    agent_run_id=run.id,
                    provider=call.provider,
                    provider_request_id=call.provider_request_id,
                    model=call.model,
                    input_tokens=call.input_tokens,
                    output_tokens=call.output_tokens,
                    total_tokens=call.total_tokens,
                    latency_ms=call.latency_ms,
                    error_code=call.error_code,
                    created_at=now,
                )
                for call in calls
            ]
        )
        await session.flush()

    async def _save_result(
        self,
        session: AsyncSession,
        run: AgentRun,
        cluster_id: UUID,
        revision: int,
        invocation: ModelInvocation,
        path: list[TaskState],
    ) -> None:
        cluster = await session.scalar(
            select(NoticeCluster)
            .where(NoticeCluster.id == cluster_id, NoticeCluster.revision >= revision)
            .with_for_update()
        )
        if cluster is None:
            raise LookupError("CLUSTER_REVISION_NOT_FOUND")
        task = await self._ensure_task(session, cluster)
        events = list(
            await session.scalars(
                select(RawNotificationEvent)
                .join(ClusterEvent, ClusterEvent.event_id == RawNotificationEvent.id)
                .where(
                    ClusterEvent.cluster_id == cluster.id,
                    ClusterEvent.cluster_revision <= revision,
                )
            )
        )
        events_by_id = {event.id: event for event in events}
        analysis = invocation.analysis.model_copy(deep=True)
        if events:
            from campusflow.agent.deadlines import resolve_deadline

            analysis.deadline_value = resolve_deadline(
                analysis.deadline_original, max(event.occurred_at for event in events)
            )
        next_version = task.current_version + 1
        session.add(
            TaskVersion(
                task_id=task.id,
                version_number=next_version,
                payload=analysis.model_dump(mode="json"),
                user_locked_paths=[],
                created_at=datetime.now(UTC),
            )
        )
        for evidence in analysis.evidence:
            event = events_by_id.get(evidence.event_id)
            if event is None:
                raise ValueError("EVIDENCE_EVENT_OUTSIDE_CLUSTER")
            if evidence.quote not in event.normalized_text:
                raise ValueError("EVIDENCE_QUOTE_NOT_FOUND")
            session.add(
                TaskSource(
                    task_id=task.id,
                    source_event_id=event.id,
                    source_event_uuid=event.id,
                    excerpt=evidence.quote,
                    occurred_at=event.occurred_at,
                    content_hash=hashlib.sha256(evidence.quote.encode("utf-8")).digest(),
                )
            )
        current = TaskState(task.status)
        correlation_id = uuid4()
        for target in path:
            await append_workflow_transition(
                session,
                cluster_id=cluster.id,
                cluster_revision=revision,
                task_id=task.id,
                from_state=current,
                to_state=target,
                correlation_id=correlation_id,
            )
            current = target
            task.status = target.value
        task.current_version = next_version
        task.updated_at = datetime.now(UTC)
        await self._persist_usage(session, run, invocation.calls)
        run.state = "COMPLETED"
        run.lease_until = None
        await session.commit()

    async def _route_failure(
        self,
        session: AsyncSession,
        run: AgentRun,
        cluster: NoticeCluster,
        target: TaskState,
        calls: tuple[ModelCallUsage, ...] = (),
        error_code: str | None = None,
    ) -> None:
        task = await self._ensure_task(session, cluster)
        current = TaskState(task.status)
        await append_workflow_transition(
            session,
            cluster_id=cluster.id,
            cluster_revision=run.cluster_revision,
            task_id=task.id,
            from_state=current,
            to_state=target,
            correlation_id=uuid4(),
            reason_code=error_code,
        )
        task.status = target.value
        task.updated_at = datetime.now(UTC)
        await self._persist_usage(session, run, calls)
        run.last_error_code = error_code
        run.lease_until = None
        run.state = target.value
        await session.commit()

    async def process_run(self, session: AsyncSession, run: AgentRun) -> None:
        cluster = await session.get(NoticeCluster, run.cluster_id)
        if cluster is None:
            raise LookupError("CLUSTER_NOT_FOUND")
        await self._ensure_task(session, cluster)
        if not await self._has_consent(session, cluster.user_id):
            run.state = "CONSENT_REQUIRED"
            run.lease_until = None
            await session.commit()
            return
        if not await self.model.healthcheck():
            run.state = "MODEL_UNAVAILABLE"
            run.lease_until = None
            await session.commit()
            return
        context = await self._context(session, cluster, run.cluster_revision)

        async def save_result(
            cluster_id: UUID,
            revision: int,
            invocation: ModelInvocation,
            path: list[TaskState],
        ) -> None:
            await self._save_result(
                session, run, cluster_id, revision, invocation, path
            )

        graph = build_graph(self.model, save_result, self.checkpointer)
        config = {
            "configurable": {
                "thread_id": f"cluster:{run.cluster_id}:revision:{run.cluster_revision}"
            }
        }
        initial = {
            "cluster_id": run.cluster_id,
            "cluster_revision": run.cluster_revision,
            "context": context,
            "invocation": None,
            "workflow_state": TaskState.CONTEXT_COLLECTING,
            "error_code": None,
        }
        try:
            await graph.ainvoke(initial, config=config)
        except ContextBudgetExceeded as error:
            await self._route_failure(
                session,
                run,
                cluster,
                TaskState.NEEDS_USER_REVIEW,
                error_code=type(error).__name__,
            )
        except ModelOutputInvalid as error:
            await self._route_failure(
                session,
                run,
                cluster,
                TaskState.NEEDS_USER_REVIEW,
                calls=error.calls,
                error_code=type(error).__name__,
            )
        except Exception as error:  # noqa: BLE001
            run.attempts += 1
            target = (
                TaskState.FAILED_RETRYABLE
                if run.attempts < 3
                else TaskState.FAILED_TERMINAL
            )
            await self._route_failure(
                session, run, cluster, target, error_code=type(error).__name__
            )

    async def run_once(self) -> bool:
        async with SessionFactory() as session:
            run = await self.claim_run(session)
            if run is None:
                return False
            await self.process_run(session, run)
            return True


async def run_worker() -> None:
    settings = get_settings()
    if settings.openai_api_key is None:
        print(
            json.dumps(
                {
                    "ok": False,
                    "error_code": "OPENAI_API_KEY_MISSING",
                    "context": {},
                }
            )
        )
        raise SystemExit(1)
    model = OpenAIModelGateway(
        AsyncOpenAI(api_key=settings.openai_api_key.get_secret_value()),
        settings.llm_model,
    )
    checkpoint_url = settings.database_url.replace("postgresql+asyncpg://", "postgresql://")
    async with AsyncPostgresSaver.from_conn_string(checkpoint_url) as checkpointer:
        await checkpointer.setup()
        worker = Worker(model, checkpointer)
        while True:
            worked = await worker.run_once()
            if not worked:
                await asyncio.sleep(1)


if __name__ == "__main__":
    asyncio.run(run_worker())
