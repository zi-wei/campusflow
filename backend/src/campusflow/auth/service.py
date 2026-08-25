import hashlib
import secrets
import uuid
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta

import jwt
from argon2 import PasswordHasher
from argon2.exceptions import InvalidHashError, VerifyMismatchError
from sqlalchemy import select, update
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.ext.asyncio import AsyncSession

from campusflow.auth.models import BootstrapState, Device, RecoveryCode, RefreshSession, User
from campusflow.config import Settings

hasher = PasswordHasher()


class InvalidCredentialsError(Exception):
    pass


class RefreshReplayDetectedError(InvalidCredentialsError):
    pass


class BootstrapConsumedError(Exception):
    pass


class DeviceNotFoundError(Exception):
    pass


@dataclass(frozen=True)
class IssuedTokens:
    access_token: str
    refresh_token: str


@dataclass(frozen=True)
class BootstrapResult:
    tokens: IssuedTokens
    recovery_codes: list[str]


def token_digest(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def _verify_secret(encoded_hash: str, candidate: str) -> bool:
    try:
        return bool(hasher.verify(encoded_hash, candidate))
    except (VerifyMismatchError, InvalidHashError):
        return False


async def initialize_bootstrap_state(session: AsyncSession, bootstrap_token: str) -> bool:
    result = await session.execute(
        insert(BootstrapState)
        .values(id=1, token_hash=hasher.hash(bootstrap_token), consumed_at=None)
        .on_conflict_do_nothing(index_elements=[BootstrapState.id])
    )
    await session.flush()
    return bool(result.rowcount)


async def issue_tokens(
    session: AsyncSession,
    settings: Settings,
    user: User,
    device: Device,
    family_id: uuid.UUID | None = None,
) -> IssuedTokens:
    now = datetime.now(UTC)
    access = jwt.encode(
        {
            "sub": str(user.id),
            "device_id": str(device.id),
            "auth_epoch": user.auth_epoch,
            "jti": secrets.token_urlsafe(16),
            "exp": now + timedelta(minutes=15),
        },
        settings.jwt_signing_key.get_secret_value(),
        algorithm="HS256",
    )
    refresh = secrets.token_urlsafe(48)
    session.add(
        RefreshSession(
            user_id=user.id,
            device_id=device.id,
            family_id=family_id or uuid.uuid4(),
            token_hash=token_digest(refresh),
            expires_at=now + timedelta(days=30),
        )
    )
    await session.flush()
    return IssuedTokens(access, refresh)


async def bootstrap_user(
    session: AsyncSession,
    settings: Settings,
    bootstrap_token: str,
    password: str,
    device_id: uuid.UUID,
    device_name: str,
) -> BootstrapResult:
    state = await session.scalar(
        select(BootstrapState).where(BootstrapState.id == 1).with_for_update()
    )
    if state is None or state.consumed_at is not None or state.token_hash is None:
        raise BootstrapConsumedError
    if not _verify_secret(state.token_hash, bootstrap_token):
        raise InvalidCredentialsError

    now = datetime.now(UTC)
    user = User(password_hash=hasher.hash(password), auth_epoch=0)
    session.add(user)
    await session.flush()
    device = Device(
        id=device_id,
        user_id=user.id,
        name=device_name,
        first_login_at=now,
        last_login_at=now,
    )
    session.add(device)
    recovery_codes = [secrets.token_urlsafe(9) for _ in range(8)]
    session.add_all(
        [RecoveryCode(user_id=user.id, code_hash=hasher.hash(code)) for code in recovery_codes]
    )
    state.token_hash = None
    state.consumed_at = now
    tokens = await issue_tokens(session, settings, user, device)
    await session.flush()
    return BootstrapResult(tokens=tokens, recovery_codes=recovery_codes)


async def login_user(
    session: AsyncSession,
    settings: Settings,
    password: str,
    device_id: uuid.UUID,
    device_name: str,
) -> IssuedTokens:
    user = await session.scalar(select(User).limit(1).with_for_update())
    if user is None or not _verify_secret(user.password_hash, password):
        raise InvalidCredentialsError
    if hasher.check_needs_rehash(user.password_hash):
        user.password_hash = hasher.hash(password)

    now = datetime.now(UTC)
    device = await session.scalar(select(Device).where(Device.id == device_id).with_for_update())
    if device is None:
        device = Device(
            id=device_id,
            user_id=user.id,
            name=device_name,
            first_login_at=now,
            last_login_at=now,
        )
        session.add(device)
    elif device.user_id != user.id or device.revoked_at is not None:
        raise InvalidCredentialsError
    else:
        device.name = device_name
        device.last_login_at = now

    tokens = await issue_tokens(session, settings, user, device)
    await session.flush()
    return tokens


async def rotate_refresh_token(
    session: AsyncSession, settings: Settings, refresh_token: str
) -> IssuedTokens:
    now = datetime.now(UTC)
    token_hash = token_digest(refresh_token)
    current = await session.scalar(
        select(RefreshSession)
        .where(RefreshSession.token_hash == token_hash)
        .with_for_update()
    )
    if current is None:
        raise InvalidCredentialsError
    if current.rotated_at is not None:
        await session.execute(
            update(RefreshSession)
            .where(
                RefreshSession.family_id == current.family_id,
                RefreshSession.revoked_at.is_(None),
            )
            .values(revoked_at=now)
        )
        await session.flush()
        raise RefreshReplayDetectedError
    if current.revoked_at is not None or current.expires_at <= now:
        raise InvalidCredentialsError

    user = await session.get(User, current.user_id, with_for_update=True)
    device = await session.get(Device, current.device_id, with_for_update=True)
    if user is None or device is None or device.revoked_at is not None:
        raise InvalidCredentialsError

    current.rotated_at = now
    tokens = await issue_tokens(session, settings, user, device, family_id=current.family_id)
    await session.flush()
    return tokens


async def logout_session(
    session: AsyncSession, user_id: uuid.UUID, device_id: uuid.UUID, refresh_token: str
) -> None:
    current = await session.scalar(
        select(RefreshSession)
        .where(RefreshSession.token_hash == token_digest(refresh_token))
        .with_for_update()
    )
    if current is None or current.user_id != user_id or current.device_id != device_id:
        raise InvalidCredentialsError
    if current.revoked_at is None:
        current.revoked_at = datetime.now(UTC)
    await session.flush()


async def recover_password(session: AsyncSession, recovery_code: str, new_password: str) -> bool:
    rows = (await session.scalars(select(RecoveryCode).with_for_update())).all()
    matched = next(
        (
            row
            for row in rows
            if row.used_at is None and _verify_secret(row.code_hash, recovery_code)
        ),
        None,
    )
    if matched is None:
        return False
    user = await session.get(User, matched.user_id, with_for_update=True)
    if user is None:
        return False
    now = datetime.now(UTC)
    matched.used_at = now
    user.password_hash = hasher.hash(new_password)
    user.auth_epoch += 1
    await session.execute(
        update(RefreshSession)
        .where(RefreshSession.user_id == user.id, RefreshSession.revoked_at.is_(None))
        .values(revoked_at=now)
    )
    await session.flush()
    return True


async def revoke_device(
    session: AsyncSession, user_id: uuid.UUID, device_id: uuid.UUID
) -> None:
    device = await session.scalar(select(Device).where(Device.id == device_id).with_for_update())
    if device is None or device.user_id != user_id:
        raise DeviceNotFoundError
    now = datetime.now(UTC)
    device.revoked_at = now
    await session.execute(
        update(RefreshSession)
        .where(
            RefreshSession.device_id == device.id,
            RefreshSession.revoked_at.is_(None),
        )
        .values(revoked_at=now)
    )
    await session.flush()
