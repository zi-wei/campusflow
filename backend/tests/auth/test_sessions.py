from httpx import AsyncClient


async def test_refresh_token_is_rotated_and_reuse_revokes_family(
    api_client: AsyncClient, bootstrapped_user
) -> None:
    old = bootstrapped_user.refresh_token
    rotated = await api_client.post(
        "/v1/auth/refresh",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc06"},
        json={"refresh_token": old},
    )
    replay = await api_client.post(
        "/v1/auth/refresh",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc07"},
        json={"refresh_token": old},
    )
    new_token = rotated.json()["refresh_token"]
    after_replay = await api_client.post(
        "/v1/auth/refresh",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc08"},
        json={"refresh_token": new_token},
    )

    assert rotated.status_code == 200
    assert replay.status_code == 401
    assert after_replay.status_code == 401


async def test_recovery_codes_must_be_confirmed_before_protected_access(
    api_client: AsyncClient, bootstrapped_user
) -> None:
    headers = {"Authorization": f"Bearer {bootstrapped_user.access_token}"}

    blocked = await api_client.get("/v1/devices", headers=headers)
    invalid_confirmation = await api_client.post(
        "/v1/auth/recovery-codes/confirm",
        headers={
            **headers,
            "Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc09",
        },
        json={"confirmed": False},
    )
    confirmed = await api_client.post(
        "/v1/auth/recovery-codes/confirm",
        headers={
            **headers,
            "Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc0a",
        },
        json={"confirmed": True},
    )
    devices = await api_client.get("/v1/devices", headers=headers)

    assert blocked.status_code == 403
    assert invalid_confirmation.status_code == 422
    assert confirmed.status_code == 204
    assert devices.status_code == 200
    assert devices.json()[0]["name"] == "Pixel Test"


async def test_logout_revokes_presented_refresh_token(
    api_client: AsyncClient, bootstrapped_user
) -> None:
    headers = {"Authorization": f"Bearer {bootstrapped_user.access_token}"}

    logout = await api_client.post(
        "/v1/auth/logout",
        headers={
            **headers,
            "Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc0b",
        },
        json={"refresh_token": bootstrapped_user.refresh_token},
    )
    refresh = await api_client.post(
        "/v1/auth/refresh",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc0c"},
        json={"refresh_token": bootstrapped_user.refresh_token},
    )

    assert logout.status_code == 204
    assert refresh.status_code == 401


async def test_login_on_second_device_can_revoke_first_device(
    api_client: AsyncClient, bootstrapped_user
) -> None:
    first_headers = {"Authorization": f"Bearer {bootstrapped_user.access_token}"}
    await api_client.post(
        "/v1/auth/recovery-codes/confirm",
        headers={
            **first_headers,
            "Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc0d",
        },
        json={"confirmed": True},
    )
    login = await api_client.post(
        "/v1/auth/login",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc0e"},
        json={
            "password": "correct horse battery staple",
            "device_id": "018f78c8-7517-7a0d-8ab4-3b7749f8cc22",
            "device_name": "Second Android",
        },
    )
    second_headers = {"Authorization": f"Bearer {login.json()['access_token']}"}
    revoked = await api_client.delete(
        "/v1/devices/018f78c8-7517-7a0d-8ab4-3b7749f8cc11",
        headers={
            **second_headers,
            "Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc0f",
        },
    )
    first_refresh = await api_client.post(
        "/v1/auth/refresh",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc10"},
        json={"refresh_token": bootstrapped_user.refresh_token},
    )
    first_access = await api_client.get("/v1/devices", headers=first_headers)

    assert login.status_code == 200
    assert revoked.status_code == 204
    assert first_refresh.status_code == 401
    assert first_access.status_code == 401
