from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Annotated
from uuid import UUID

import jwt
from fastapi import APIRouter, Depends, HTTPException, Request, Response, status
from fastapi.responses import JSONResponse
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from jwt import PyJWTError
from sqlalchemy.ext.asyncio import AsyncSession

from campusflow.api.idempotency import IdempotencyExecutorDep, IdempotencyKeyDep
from campusflow.auth.models import Device, User
from campusflow.auth.schemas import (
    BootstrapRequest,
    BootstrapResponse,
    LoginRequest,
    LogoutRequest,
    RecoverRequest,
    RecoverResponse,
    RecoveryCodesConfirmRequest,
    RefreshRequest,
    TokenPair,
)
from campusflow.auth.service import (
    BootstrapConsumedError,
    InvalidCredentialsError,
    RefreshReplayDetectedError,
    bootstrap_user,
    login_user,
    logout_session,
    recover_password,
    rotate_refresh_token,
    token_digest,
)
from campusflow.config import Settings, get_settings
from campusflow.db import get_session

router = APIRouter(prefix="/v1/auth", tags=["auth"])
bearer = HTTPBearer(auto_error=False)
SessionDep = Annotated[AsyncSession, Depends(get_session)]
SettingsDep = Annotated[Settings, Depends(get_settings)]
CredentialsDep = Annotated[HTTPAuthorizationCredentials | None, Depends(bearer)]


@dataclass(frozen=True)
class Principal:
    user_id: UUID
    device_id: UUID
    auth_epoch: int
    jti: str


def _invalid_credentials() -> HTTPException:
    return HTTPException(
        status_code=status.HTTP_401_UNAUTHORIZED,
        detail={"code": "INVALID_CREDENTIALS"},
        headers={"WWW-Authenticate": "Bearer"},
    )


async def get_current_principal(
    request: Request,
    credentials: CredentialsDep,
    session: SessionDep,
    settings: SettingsDep,
) -> Principal:
    if credentials is None or credentials.scheme.lower() != "bearer":
        raise _invalid_credentials()
    try:
        claims = jwt.decode(
            credentials.credentials,
            settings.jwt_signing_key.get_secret_value(),
            algorithms=["HS256"],
        )
        user_id = UUID(claims["sub"])
        device_id = UUID(claims["device_id"])
        auth_epoch = int(claims["auth_epoch"])
        jti = str(claims["jti"])
    except (PyJWTError, KeyError, TypeError, ValueError) as error:
        raise _invalid_credentials() from error

    user = await session.get(User, user_id)
    device = await session.get(Device, device_id)
    if (
        user is None
        or device is None
        or device.user_id != user.id
        or device.revoked_at is not None
        or user.auth_epoch != auth_epoch
    ):
        raise _invalid_credentials()
    allowed_before_confirmation = {
        "/v1/auth/recovery-codes/confirm",
        "/v1/auth/logout",
    }
    if user.recovery_codes_confirmed_at is None and request.url.path not in allowed_before_confirmation:
        raise HTTPException(
            status_code=status.HTTP_403_FORBIDDEN,
            detail={"code": "RECOVERY_CODES_NOT_CONFIRMED"},
        )
    return Principal(user.id, device.id, user.auth_epoch, jti)


PrincipalDep = Annotated[Principal, Depends(get_current_principal)]


def _credential_error_body() -> dict[str, dict[str, str]]:
    return {"detail": {"code": "INVALID_CREDENTIALS"}}


def _json_response(status_code: int, content: dict) -> JSONResponse:
    headers = {"WWW-Authenticate": "Bearer"} if status_code == 401 else None
    return JSONResponse(status_code=status_code, content=content, headers=headers)


@router.post("/bootstrap", status_code=status.HTTP_201_CREATED, response_model=BootstrapResponse)
async def bootstrap(
    body: BootstrapRequest,
    session: SessionDep,
    settings: SettingsDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> JSONResponse:
    async def operation() -> tuple[int, dict]:
        try:
            result = await bootstrap_user(
                session,
                settings,
                body.bootstrap_token,
                body.password,
                body.device_id,
                body.device_name,
            )
        except BootstrapConsumedError:
            return 409, {"detail": {"code": "BOOTSTRAP_ALREADY_CONSUMED"}}
        except InvalidCredentialsError:
            return 401, _credential_error_body()
        response = BootstrapResponse(
            access_token=result.tokens.access_token,
            refresh_token=result.tokens.refresh_token,
            recovery_codes=result.recovery_codes,
        )
        return 201, response.model_dump(mode="json")

    status_code, response = await executor.execute(
        session,
        scope_key="bootstrap:singleton",
        user_id=None,
        route_name="auth.bootstrap",
        key=key,
        method="POST",
        path="/v1/auth/bootstrap",
        payload=body.model_dump(mode="json"),
        operation=operation,
    )
    return _json_response(status_code, response)


@router.post("/recovery-codes/confirm", status_code=status.HTTP_204_NO_CONTENT)
async def confirm_recovery_codes(
    body: RecoveryCodesConfirmRequest,
    principal: PrincipalDep,
    session: SessionDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> Response:
    async def operation() -> tuple[int, dict]:
        user = await session.get(User, principal.user_id, with_for_update=True)
        if user is None:
            return 401, _credential_error_body()
        user.recovery_codes_confirmed_at = datetime.now(UTC)
        await session.flush()
        return 204, {}

    status_code, response = await executor.execute(
        session,
        scope_key=f"user:{principal.user_id}",
        user_id=principal.user_id,
        route_name="auth.recovery_codes.confirm",
        key=key,
        method="POST",
        path="/v1/auth/recovery-codes/confirm",
        payload=body.model_dump(mode="json"),
        operation=operation,
    )
    if status_code == 204:
        return Response(status_code=204)
    return _json_response(status_code, response)


@router.post("/login", response_model=TokenPair)
async def login(
    body: LoginRequest,
    session: SessionDep,
    settings: SettingsDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> JSONResponse:
    async def operation() -> tuple[int, dict]:
        try:
            tokens = await login_user(
                session, settings, body.password, body.device_id, body.device_name
            )
        except InvalidCredentialsError:
            return 401, _credential_error_body()
        response = TokenPair(
            access_token=tokens.access_token, refresh_token=tokens.refresh_token
        )
        return 200, response.model_dump(mode="json")

    status_code, response = await executor.execute(
        session,
        scope_key=f"login:{body.device_id}",
        user_id=None,
        route_name="auth.login",
        key=key,
        method="POST",
        path="/v1/auth/login",
        payload=body.model_dump(mode="json"),
        operation=operation,
    )
    return _json_response(status_code, response)


@router.post("/refresh", response_model=TokenPair)
async def refresh(
    body: RefreshRequest,
    session: SessionDep,
    settings: SettingsDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> JSONResponse:
    async def operation() -> tuple[int, dict]:
        try:
            tokens = await rotate_refresh_token(session, settings, body.refresh_token)
        except (InvalidCredentialsError, RefreshReplayDetectedError):
            return 401, _credential_error_body()
        response = TokenPair(
            access_token=tokens.access_token, refresh_token=tokens.refresh_token
        )
        return 200, response.model_dump(mode="json")

    status_code, response = await executor.execute(
        session,
        scope_key=f"refresh:{token_digest(body.refresh_token)}",
        user_id=None,
        route_name="auth.refresh",
        key=key,
        method="POST",
        path="/v1/auth/refresh",
        payload=body.model_dump(mode="json"),
        operation=operation,
    )
    return _json_response(status_code, response)


@router.post("/logout", status_code=status.HTTP_204_NO_CONTENT)
async def logout(
    body: LogoutRequest,
    principal: PrincipalDep,
    session: SessionDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> Response:
    async def operation() -> tuple[int, dict]:
        try:
            await logout_session(
                session, principal.user_id, principal.device_id, body.refresh_token
            )
        except InvalidCredentialsError:
            return 401, _credential_error_body()
        return 204, {}

    status_code, response = await executor.execute(
        session,
        scope_key=f"user:{principal.user_id}",
        user_id=principal.user_id,
        route_name="auth.logout",
        key=key,
        method="POST",
        path="/v1/auth/logout",
        payload=body.model_dump(mode="json"),
        operation=operation,
    )
    if status_code == 204:
        return Response(status_code=204)
    return _json_response(status_code, response)


@router.post("/recover", response_model=RecoverResponse)
async def recover(
    body: RecoverRequest,
    session: SessionDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> JSONResponse:
    async def operation() -> tuple[int, dict]:
        if not await recover_password(session, body.recovery_code, body.new_password):
            return 401, _credential_error_body()
        return 200, RecoverResponse().model_dump(mode="json")

    status_code, response = await executor.execute(
        session,
        scope_key=f"recover:{token_digest(body.recovery_code)}",
        user_id=None,
        route_name="auth.recover",
        key=key,
        method="POST",
        path="/v1/auth/recover",
        payload=body.model_dump(mode="json"),
        operation=operation,
    )
    return _json_response(status_code, response)
