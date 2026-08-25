import base64
import binascii
import json
from datetime import datetime
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, HTTPException, Query, Response, status
from fastapi.responses import JSONResponse

from campusflow.api.idempotency import IdempotencyExecutorDep, IdempotencyKeyDep
from campusflow.auth.routes import PrincipalDep, SessionDep
from campusflow.tasks.schemas import TaskDetail, TaskPage, TaskReviewRequest
from campusflow.tasks.service import (
    TaskNotFoundError,
    TaskVersionConflictError,
    delete_task,
    get_task,
    list_tasks,
    review_task,
)

router = APIRouter(prefix="/v1/tasks", tags=["tasks"])


def _not_found() -> HTTPException:
    return HTTPException(status.HTTP_404_NOT_FOUND, detail={"code": "TASK_NOT_FOUND"})


def _encode_cursor(position: tuple[datetime, UUID]) -> str:
    updated_at, task_id = position
    payload = json.dumps(
        {"updated_at": updated_at.isoformat(), "id": str(task_id)},
        separators=(",", ":"),
    ).encode("utf-8")
    return base64.urlsafe_b64encode(payload).decode("ascii").rstrip("=")


def _decode_cursor(cursor: str) -> tuple[datetime, UUID]:
    try:
        padding = "=" * (-len(cursor) % 4)
        payload = json.loads(base64.urlsafe_b64decode(cursor + padding))
        return datetime.fromisoformat(payload["updated_at"]), UUID(payload["id"])
    except (
        binascii.Error,
        json.JSONDecodeError,
        KeyError,
        TypeError,
        UnicodeDecodeError,
        ValueError,
    ) as error:
        raise HTTPException(
            status.HTTP_422_UNPROCESSABLE_ENTITY,
            detail={"code": "INVALID_TASK_CURSOR"},
        ) from error


@router.get("", response_model=TaskPage)
async def get_tasks(
    principal: PrincipalDep,
    session: SessionDep,
    cursor: str | None = None,
    limit: Annotated[int, Query(ge=1, le=100)] = 50,
) -> TaskPage:
    result = await list_tasks(
        session,
        principal.user_id,
        _decode_cursor(cursor) if cursor is not None else None,
        limit,
    )
    return TaskPage(
        items=result.items,
        next_cursor=(
            _encode_cursor(result.next_position) if result.next_position is not None else None
        ),
    )


@router.get("/{task_id}", response_model=TaskDetail)
async def get_task_detail(
    task_id: UUID,
    principal: PrincipalDep,
    session: SessionDep,
) -> TaskDetail:
    try:
        return await get_task(session, principal.user_id, task_id)
    except TaskNotFoundError as error:
        raise _not_found() from error


@router.post("/{task_id}/review", response_model=TaskDetail)
async def review_task_route(
    task_id: UUID,
    body: TaskReviewRequest,
    principal: PrincipalDep,
    session: SessionDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> JSONResponse:
    async def operation() -> tuple[int, dict]:
        try:
            task = await review_task(session, principal.user_id, task_id, body)
        except TaskNotFoundError as error:
            raise _not_found() from error
        except TaskVersionConflictError:
            return status.HTTP_409_CONFLICT, {"code": "TASK_VERSION_CONFLICT"}
        return status.HTTP_200_OK, task.model_dump(mode="json")

    status_code, response = await executor.execute(
        session,
        scope_key=f"user:{principal.user_id}",
        user_id=principal.user_id,
        route_name="tasks.review",
        key=key,
        method="POST",
        path=f"/v1/tasks/{task_id}/review",
        payload=body.model_dump(mode="json"),
        operation=operation,
    )
    return JSONResponse(status_code=status_code, content=response)


@router.delete("/{task_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_task_route(
    task_id: UUID,
    principal: PrincipalDep,
    session: SessionDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> Response:
    async def operation() -> tuple[int, dict]:
        try:
            await delete_task(session, principal.user_id, task_id)
        except TaskNotFoundError as error:
            raise _not_found() from error
        return status.HTTP_204_NO_CONTENT, {}

    status_code, _ = await executor.execute(
        session,
        scope_key=f"user:{principal.user_id}",
        user_id=principal.user_id,
        route_name="tasks.delete",
        key=key,
        method="DELETE",
        path=f"/v1/tasks/{task_id}",
        payload={},
        operation=operation,
    )
    return Response(status_code=status_code)
