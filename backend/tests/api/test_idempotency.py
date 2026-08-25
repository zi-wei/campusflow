import pytest
from httpx import AsyncClient


@pytest.mark.parametrize(
    ("headers", "expected_code"),
    [
        ({}, None),
        ({"Idempotency-Key": "018f78c8-7517-4a0d-8ab4-3b7749f8cc31"}, "IDEMPOTENCY_KEY_MUST_BE_UUID7"),
        ({"Idempotency-Key": "not-a-uuid"}, "INVALID_IDEMPOTENCY_KEY"),
    ],
)
async def test_source_write_requires_uuid7_idempotency_key(
    authorized_client: AsyncClient,
    headers: dict[str, str],
    expected_code: str | None,
) -> None:
    response = await authorized_client.post(
        "/v1/source-channels",
        headers=headers,
        json={
            "source_channel_key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc30",
            "app_package": "com.tencent.mm",
            "display_name": "测试通知群",
            "reliability": "MEDIUM",
            "adapter_version": "wechat-notification-v1",
            "source_app_version": "8.0.60",
        },
    )

    assert response.status_code == 422
    if expected_code is not None:
        assert response.json()["detail"]["code"] == expected_code


async def test_same_key_with_changed_payload_is_rejected(authorized_client: AsyncClient) -> None:
    key = "018f78c8-7517-7a0d-8ab4-3b7749f8cc32"
    payload = {
        "source_channel_key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc33",
        "app_package": "com.tencent.mm",
        "display_name": "原群名",
        "reliability": "MEDIUM",
        "adapter_version": "wechat-notification-v1",
        "source_app_version": "8.0.60",
    }
    first = await authorized_client.post(
        "/v1/source-channels", headers={"Idempotency-Key": key}, json=payload
    )
    changed = await authorized_client.post(
        "/v1/source-channels",
        headers={"Idempotency-Key": key},
        json={**payload, "display_name": "被篡改的群名"},
    )

    assert first.status_code == 201
    assert changed.status_code == 409
    assert changed.json()["detail"]["code"] == "IDEMPOTENCY_KEY_REUSED"


async def test_refresh_replay_is_cached_but_new_key_triggers_family_revocation(
    api_client: AsyncClient, bootstrapped_user
) -> None:
    replay_key = "018f78c8-7517-7a0d-8ab4-3b7749f8cc34"
    payload = {"refresh_token": bootstrapped_user.refresh_token}
    first = await api_client.post(
        "/v1/auth/refresh", headers={"Idempotency-Key": replay_key}, json=payload
    )
    cached = await api_client.post(
        "/v1/auth/refresh", headers={"Idempotency-Key": replay_key}, json=payload
    )
    replay = await api_client.post(
        "/v1/auth/refresh",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc35"},
        json=payload,
    )
    family_token = first.json()["refresh_token"]
    after_replay = await api_client.post(
        "/v1/auth/refresh",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc36"},
        json={"refresh_token": family_token},
    )

    assert first.status_code == 200
    assert cached.status_code == 200
    assert cached.json() == first.json()
    assert replay.status_code == 401
    assert after_replay.status_code == 401
