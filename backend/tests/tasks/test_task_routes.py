async def test_list_and_detail_include_evidence(authorized_client, extracted_task) -> None:
    listed = await authorized_client.get("/v1/tasks")
    detail = await authorized_client.get(f"/v1/tasks/{extracted_task.id}")

    assert listed.status_code == 200
    assert listed.json()["items"][0]["id"] == str(extracted_task.id)
    assert detail.status_code == 200
    assert detail.json()["evidence"][0]["excerpt"] == "请完成学籍登记"


async def test_review_requires_current_version(authorized_client, extracted_task) -> None:
    payload = {
        "expected_version": 1,
        "action": "CONFIRM",
        "corrections": [],
        "note": None,
    }
    accepted = await authorized_client.post(
        f"/v1/tasks/{extracted_task.id}/review",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc31"},
        json=payload,
    )
    stale = await authorized_client.post(
        f"/v1/tasks/{extracted_task.id}/review",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc32"},
        json=payload,
    )

    assert accepted.status_code == 200
    assert accepted.json()["current_version"] == 2
    assert stale.status_code == 409
    assert stale.json()["code"] == "TASK_VERSION_CONFLICT"


async def test_correct_requires_at_least_one_field_correction(
    authorized_client, extracted_task
) -> None:
    response = await authorized_client.post(
        f"/v1/tasks/{extracted_task.id}/review",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc35"},
        json={
            "expected_version": 1,
            "action": "CORRECT",
            "corrections": [],
            "note": None,
        },
    )

    assert response.status_code == 422


async def test_delete_owned_task_is_idempotent(authorized_client, extracted_task) -> None:
    headers = {"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc33"}
    first = await authorized_client.delete(f"/v1/tasks/{extracted_task.id}", headers=headers)
    replay = await authorized_client.delete(f"/v1/tasks/{extracted_task.id}", headers=headers)
    assert first.status_code == replay.status_code == 204
