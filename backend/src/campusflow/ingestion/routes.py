from fastapi import APIRouter, HTTPException, status
from fastapi.responses import JSONResponse

from campusflow.agent.cluster_service import assign_canonical_event
from campusflow.api.idempotency import IdempotencyExecutorDep, IdempotencyKeyDep
from campusflow.auth.routes import PrincipalDep, SessionDep
from campusflow.ingestion.schemas import (
    EventAccepted,
    NotificationBatchAccepted,
    NotificationBatchIn,
    NotificationEventIn,
)
from campusflow.ingestion.service import ingest_event
from campusflow.sources.service import SourceNotFoundError

router = APIRouter(prefix="/v1/device-events", tags=["ingestion"])


def _mark_event_replayed(response: dict) -> dict:
    return {**response, "duplicate": True}


@router.post(
    "/notifications",
    response_model=EventAccepted,
    status_code=status.HTTP_202_ACCEPTED,
)
async def ingest_notification(
    body: NotificationEventIn,
    principal: PrincipalDep,
    session: SessionDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> JSONResponse:
    async def operation() -> tuple[int, dict]:
        try:
            result = await ingest_event(session, principal, body, key)
        except SourceNotFoundError as error:
            raise HTTPException(
                status.HTTP_404_NOT_FOUND, detail={"code": "SOURCE_NOT_FOUND"}
            ) from error
        if not result.duplicate:
            await assign_canonical_event(session, principal.user_id, result.event_id)
        return 202, result.model_dump(mode="json")

    status_code, response = await executor.execute(
        session,
        scope_key=f"user:{principal.user_id}",
        user_id=principal.user_id,
        route_name="device_events.notifications.create",
        key=key,
        method="POST",
        path="/v1/device-events/notifications",
        payload=body.model_dump(mode="json"),
        operation=operation,
        replay_transform=_mark_event_replayed,
    )
    return JSONResponse(status_code=status_code, content=response)


@router.post(
    "/batch",
    response_model=NotificationBatchAccepted,
    status_code=status.HTTP_202_ACCEPTED,
)
async def ingest_notification_batch(
    body: NotificationBatchIn,
    principal: PrincipalDep,
    session: SessionDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> JSONResponse:
    async def operation() -> tuple[int, dict]:
        results: list[EventAccepted] = []
        for item in body.events:
            payload = NotificationEventIn.model_validate(
                item.model_dump(exclude={"client_event_key"})
            )
            try:
                result = await ingest_event(
                    session, principal, payload, item.client_event_key
                )
            except SourceNotFoundError as error:
                raise HTTPException(
                    status.HTTP_404_NOT_FOUND, detail={"code": "SOURCE_NOT_FOUND"}
                ) from error
            if not result.duplicate:
                await assign_canonical_event(session, principal.user_id, result.event_id)
            results.append(result)
        response = NotificationBatchAccepted(results=results)
        return 202, response.model_dump(mode="json")

    status_code, response = await executor.execute(
        session,
        scope_key=f"user:{principal.user_id}",
        user_id=principal.user_id,
        route_name="device_events.batch.create",
        key=key,
        method="POST",
        path="/v1/device-events/batch",
        payload=body.model_dump(mode="json"),
        operation=operation,
    )
    return JSONResponse(status_code=status_code, content=response)
