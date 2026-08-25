from uuid import UUID

from fastapi import APIRouter, HTTPException, Response, status
from fastapi.responses import JSONResponse

from campusflow.api.idempotency import IdempotencyExecutorDep, IdempotencyKeyDep
from campusflow.auth.routes import PrincipalDep, SessionDep
from campusflow.sources.schemas import (
    SourceChannelCreate,
    SourceChannelRead,
    SourceChannelUpdate,
)
from campusflow.sources.service import (
    SourceKeyReusedError,
    SourceNotFoundError,
    list_sources,
    register_source,
    soft_delete_source,
    update_source,
)

router = APIRouter(prefix="/v1/source-channels", tags=["sources"])


def _not_found() -> HTTPException:
    return HTTPException(status.HTTP_404_NOT_FOUND, detail={"code": "SOURCE_NOT_FOUND"})


@router.post("", response_model=SourceChannelRead, status_code=status.HTTP_201_CREATED)
async def create_source(
    body: SourceChannelCreate,
    principal: PrincipalDep,
    session: SessionDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> JSONResponse:
    async def operation() -> tuple[int, dict]:
        try:
            source = await register_source(session, principal.user_id, body)
        except SourceKeyReusedError as error:
            raise HTTPException(
                status.HTTP_409_CONFLICT, detail={"code": "SOURCE_KEY_REUSED"}
            ) from error
        response = SourceChannelRead.model_validate(source).model_dump(mode="json")
        return status.HTTP_201_CREATED, response

    status_code, response = await executor.execute(
        session,
        scope_key=f"user:{principal.user_id}",
        user_id=principal.user_id,
        route_name="source_channels.create",
        key=key,
        method="POST",
        path="/v1/source-channels",
        payload=body.model_dump(mode="json"),
        operation=operation,
    )
    return JSONResponse(status_code=status_code, content=response)


@router.get("", response_model=list[SourceChannelRead])
async def get_sources(principal: PrincipalDep, session: SessionDep) -> list[SourceChannelRead]:
    sources = await list_sources(session, principal.user_id)
    return [SourceChannelRead.model_validate(source) for source in sources]


@router.patch("/{source_channel_key}", response_model=SourceChannelRead)
async def patch_source(
    source_channel_key: UUID,
    body: SourceChannelUpdate,
    principal: PrincipalDep,
    session: SessionDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> JSONResponse:
    async def operation() -> tuple[int, dict]:
        try:
            source = await update_source(
                session, principal.user_id, source_channel_key, body
            )
        except SourceNotFoundError as error:
            raise _not_found() from error
        response = SourceChannelRead.model_validate(source).model_dump(mode="json")
        return status.HTTP_200_OK, response

    status_code, response = await executor.execute(
        session,
        scope_key=f"user:{principal.user_id}",
        user_id=principal.user_id,
        route_name="source_channels.update",
        key=key,
        method="PATCH",
        path=f"/v1/source-channels/{source_channel_key}",
        payload=body.model_dump(mode="json", exclude_unset=True),
        operation=operation,
    )
    return JSONResponse(status_code=status_code, content=response)


@router.delete("/{source_channel_key}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_source(
    source_channel_key: UUID,
    principal: PrincipalDep,
    session: SessionDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> Response:
    async def operation() -> tuple[int, dict]:
        try:
            await soft_delete_source(
                session, principal.user_id, source_channel_key, operation_id=key
            )
        except SourceNotFoundError as error:
            raise _not_found() from error
        return status.HTTP_204_NO_CONTENT, {}

    status_code, _ = await executor.execute(
        session,
        scope_key=f"user:{principal.user_id}",
        user_id=principal.user_id,
        route_name="source_channels.delete",
        key=key,
        method="DELETE",
        path=f"/v1/source-channels/{source_channel_key}",
        payload={},
        operation=operation,
    )
    return Response(status_code=status_code)
