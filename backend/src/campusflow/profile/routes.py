from datetime import UTC, datetime

from fastapi import APIRouter, HTTPException, status
from fastapi.responses import JSONResponse
from sqlalchemy import select

from campusflow.api.idempotency import IdempotencyExecutorDep, IdempotencyKeyDep
from campusflow.auth.routes import PrincipalDep, SessionDep, SettingsDep
from campusflow.profile.models import ModelConsent, UserProfile
from campusflow.profile.schemas import (
    MODEL_ALLOWED_FIELDS,
    ModelConsentIn,
    ModelConsentRead,
    ModelStatusRead,
    ProfileData,
)

router = APIRouter(tags=["profile"])


@router.get("/v1/profile", response_model=ProfileData)
async def get_profile(principal: PrincipalDep, session: SessionDep) -> UserProfile:
    profile = await session.get(UserProfile, principal.user_id)
    if profile is None:
        raise HTTPException(
            status_code=status.HTTP_404_NOT_FOUND,
            detail={"code": "PROFILE_NOT_FOUND"},
        )
    return profile


@router.patch("/v1/profile", response_model=ProfileData)
async def patch_profile(
    body: ProfileData,
    principal: PrincipalDep,
    session: SessionDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> JSONResponse:
    async def operation() -> tuple[int, dict]:
        profile = await session.get(UserProfile, principal.user_id, with_for_update=True)
        if profile is None:
            profile = UserProfile(user_id=principal.user_id, **body.model_dump())
            session.add(profile)
        else:
            for field, value in body.model_dump().items():
                setattr(profile, field, value)
        await session.flush()
        response = ProfileData.model_validate(profile).model_dump(mode="json")
        return 200, response

    status_code, response = await executor.execute(
        session,
        scope_key=f"user:{principal.user_id}",
        user_id=principal.user_id,
        route_name="profile.update",
        key=key,
        method="PATCH",
        path="/v1/profile",
        payload=body.model_dump(mode="json"),
        operation=operation,
    )
    return JSONResponse(status_code=status_code, content=response)


@router.post(
    "/v1/consents/model-provider",
    response_model=ModelConsentRead,
    status_code=status.HTTP_201_CREATED,
)
async def accept_model_consent(
    body: ModelConsentIn,
    principal: PrincipalDep,
    session: SessionDep,
    key: IdempotencyKeyDep,
    executor: IdempotencyExecutorDep,
) -> JSONResponse:
    async def operation() -> tuple[int, dict]:
        consent = await session.scalar(
            select(ModelConsent).where(
                ModelConsent.user_id == principal.user_id,
                ModelConsent.provider == body.provider,
                ModelConsent.policy_version == body.policy_version,
            )
        )
        if consent is None:
            consent = ModelConsent(
                user_id=principal.user_id,
                provider=body.provider,
                policy_url=str(body.policy_url),
                policy_version=body.policy_version,
                allowed_fields=body.allowed_fields,
                confirmed_at=datetime.now(UTC),
            )
            session.add(consent)
            await session.flush()
        response = ModelConsentRead.model_validate(consent).model_dump(mode="json")
        return 201, response

    status_code, response = await executor.execute(
        session,
        scope_key=f"user:{principal.user_id}",
        user_id=principal.user_id,
        route_name="consents.model_provider.create",
        key=key,
        method="POST",
        path="/v1/consents/model-provider",
        payload=body.model_dump(mode="json"),
        operation=operation,
    )
    return JSONResponse(status_code=status_code, content=response)


@router.get("/v1/system/model-status", response_model=ModelStatusRead)
async def model_status(
    principal: PrincipalDep, session: SessionDep, settings: SettingsDep
) -> ModelStatusRead:
    consent = await session.scalar(
        select(ModelConsent)
        .where(
            ModelConsent.user_id == principal.user_id,
            ModelConsent.provider == "openai",
        )
        .order_by(ModelConsent.confirmed_at.desc())
        .limit(1)
    )
    if consent is None or set(consent.allowed_fields) != MODEL_ALLOWED_FIELDS:
        return ModelStatusRead(status="CONSENT_REQUIRED", model=settings.llm_model)
    if settings.openai_api_key is None:
        return ModelStatusRead(
            status="MODEL_UNAVAILABLE",
            model=settings.llm_model,
            repair_action="CONFIGURE_OPENAI_API_KEY",
        )
    return ModelStatusRead(status="READY", model=settings.llm_model)
