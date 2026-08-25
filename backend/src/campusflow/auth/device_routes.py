from uuid import UUID

from fastapi import APIRouter, Response, status
from fastapi.responses import JSONResponse
from sqlalchemy import select

from campusflow.api.idempotency import IdempotencyExecutorDep, IdempotencyKeyDep
from campusflow.auth.models import Device
from campusflow.auth.routes import PrincipalDep, SessionDep
from campusflow.auth.schemas import DeviceRead
from campusflow.auth.service import DeviceNotFoundError, revoke_device

router = APIRouter(prefix="/v1/devices", tags=["devices"])


@router.get("", response_model=list[DeviceRead])
async def list_devices(
    principal: PrincipalDep,
    session: SessionDep,
) -> list[Device]:
    rows = await session.scalars(select(Device).where(Device.user_id == principal.user_id))
    return list(rows)


@router.delete("/{device_id}", status_code=status.HTTP_204_NO_CONTENT)
async def revoke_device_route(
    device_id: UUID,
    principal: PrincipalDep,
    session: SessionDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> Response:
    async def operation() -> tuple[int, dict]:
        try:
            await revoke_device(session, principal.user_id, device_id)
        except DeviceNotFoundError:
            return 404, {"detail": {"code": "DEVICE_NOT_FOUND"}}
        return 204, {}

    status_code, response = await executor.execute(
        session,
        scope_key=f"user:{principal.user_id}",
        user_id=principal.user_id,
        route_name="devices.revoke",
        key=key,
        method="DELETE",
        path=f"/v1/devices/{device_id}",
        payload={},
        operation=operation,
    )
    if status_code == 204:
        return Response(status_code=204)
    return JSONResponse(status_code=status_code, content=response)
