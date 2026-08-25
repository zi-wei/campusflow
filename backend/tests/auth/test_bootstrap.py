from httpx import AsyncClient


async def test_bootstrap_is_single_use(api_client: AsyncClient) -> None:
    payload = {
        "bootstrap_token": "test-bootstrap-token",
        "password": "correct horse battery staple",
        "device_id": "018f78c8-7517-7a0d-8ab4-3b7749f8cc11",
        "device_name": "Pixel Test",
    }
    first = await api_client.post(
        "/v1/auth/bootstrap",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc03"},
        json=payload,
    )
    second = await api_client.post(
        "/v1/auth/bootstrap",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc04"},
        json=payload,
    )

    assert first.status_code == 201
    assert len(first.json()["recovery_codes"]) == 8
    assert second.status_code == 409


async def test_recovery_revokes_existing_tokens(api_client: AsyncClient, bootstrapped_user) -> None:
    access_token = bootstrapped_user.access_token
    response = await api_client.post(
        "/v1/auth/recover",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc05"},
        json={"recovery_code": bootstrapped_user.recovery_codes[0], "new_password": "a new long password"},
    )
    stale = await api_client.get("/v1/tasks", headers={"Authorization": f"Bearer {access_token}"})

    assert response.status_code == 200
    assert response.json() == {"reauth_required": True}
    assert stale.status_code == 401
