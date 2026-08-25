async def test_worker_profile_excludes_sensitive_fields(authorized_client) -> None:
    response = await authorized_client.patch(
        "/v1/profile",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc12"},
        json={
            "college": "计算机学院",
            "grade": "2023级",
            "major": "软件工程",
            "class_name": "1班",
        },
    )

    assert response.status_code == 200
    assert set(response.json()) == {"college", "grade", "major", "class_name"}


async def test_model_work_requires_explicit_current_consent(authorized_client) -> None:
    missing = await authorized_client.get("/v1/system/model-status")
    accepted = await authorized_client.post(
        "/v1/consents/model-provider",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc13"},
        json={
            "provider": "openai",
            "policy_url": "https://platform.openai.com/docs/guides/your-data",
            "policy_version": "fetched-2026-08-24",
            "allowed_fields": [
                "message_text",
                "college",
                "grade",
                "major",
                "class_name",
            ],
        },
    )
    ready = await authorized_client.get("/v1/system/model-status")

    assert missing.json()["status"] == "CONSENT_REQUIRED"
    assert accepted.status_code == 201
    assert ready.json()["status"] in {"READY", "MODEL_UNAVAILABLE"}
