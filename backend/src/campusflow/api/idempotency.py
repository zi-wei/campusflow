import base64
import hashlib
import json
import os
from collections.abc import Awaitable, Callable
from datetime import UTC, datetime
from typing import Annotated, Any
from uuid import UUID

from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from fastapi import Depends, Header, HTTPException
from sqlalchemy import select, text
from sqlalchemy.ext.asyncio import AsyncSession

from campusflow.config import Settings, get_settings
from campusflow.ingestion.models import IdempotencyRecord

Operation = Callable[[], Awaitable[tuple[int, dict[str, Any]]]]
ReplayTransform = Callable[[dict[str, Any]], dict[str, Any]]


def require_idempotency_key(
    value: Annotated[str, Header(alias="Idempotency-Key")],
) -> UUID:
    try:
        key = UUID(value)
    except ValueError as exc:
        raise HTTPException(422, detail={"code": "INVALID_IDEMPOTENCY_KEY"}) from exc
    if key.version != 7:
        raise HTTPException(422, detail={"code": "IDEMPOTENCY_KEY_MUST_BE_UUID7"})
    return key


def request_digest(method: str, path: str, payload: Any) -> bytes:
    canonical = json.dumps(
        {"method": method.upper(), "path": path, "payload": payload},
        ensure_ascii=False,
        sort_keys=True,
        separators=(",", ":"),
    ).encode("utf-8")
    return hashlib.sha256(canonical).digest()


class IdempotencyExecutor:
    def __init__(self, settings: Settings) -> None:
        self._key = base64.b64decode(settings.idempotency_response_key.get_secret_value())
        if len(self._key) != 32:
            raise ValueError("idempotency response key must decode to 32 bytes")

    async def execute(
        self,
        session: AsyncSession,
        *,
        scope_key: str,
        user_id: UUID | None,
        route_name: str,
        key: UUID,
        method: str,
        path: str,
        payload: Any,
        operation: Operation,
        replay_transform: ReplayTransform | None = None,
    ) -> tuple[int, dict[str, Any]]:
        digest = request_digest(method, path, payload)
        lock_key = f"{scope_key}:{route_name}:{key}"
        await session.execute(
            text("select pg_advisory_xact_lock(hashtextextended(:lock_key, 0))"),
            {"lock_key": lock_key},
        )
        record = await session.scalar(
            select(IdempotencyRecord).where(
                IdempotencyRecord.scope_key == scope_key,
                IdempotencyRecord.route_name == route_name,
                IdempotencyRecord.idempotency_key == key,
            )
        )
        if record is not None:
            if record.request_hash != digest:
                await session.rollback()
                raise HTTPException(409, detail={"code": "IDEMPOTENCY_KEY_REUSED"})
            aad = lock_key.encode("utf-8")
            cached_status_code = record.status_code
            plaintext = AESGCM(self._key).decrypt(
                record.response_nonce, record.response_ciphertext, aad
            )
            cached_response = json.loads(plaintext)
            if replay_transform is not None:
                cached_response = replay_transform(cached_response)
            await session.rollback()
            return cached_status_code, cached_response

        try:
            status_code, response_body = await operation()
            nonce = os.urandom(12)
            aad = lock_key.encode("utf-8")
            plaintext = json.dumps(
                response_body,
                ensure_ascii=False,
                sort_keys=True,
                separators=(",", ":"),
            ).encode("utf-8")
            session.add(
                IdempotencyRecord(
                    scope_key=scope_key,
                    user_id=user_id,
                    route_name=route_name,
                    idempotency_key=key,
                    request_hash=digest,
                    status_code=status_code,
                    response_nonce=nonce,
                    response_ciphertext=AESGCM(self._key).encrypt(nonce, plaintext, aad),
                    created_at=datetime.now(UTC),
                )
            )
            await session.commit()
        except Exception:
            await session.rollback()
            raise
        return status_code, response_body


def idempotency_executor(
    settings: Annotated[Settings, Depends(get_settings)],
) -> IdempotencyExecutor:
    return IdempotencyExecutor(settings)


IdempotencyKeyDep = Annotated[UUID, Depends(require_idempotency_key)]
IdempotencyExecutorDep = Annotated[IdempotencyExecutor, Depends(idempotency_executor)]
