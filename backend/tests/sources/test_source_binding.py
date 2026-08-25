from httpx import AsyncClient


async def test_bound_source_uses_random_key_not_display_name(
    authorized_client: AsyncClient,
) -> None:
    source_key = "018f78c8-7517-7a0d-8ab4-3b7749f8cc20"
    payload = {
        "source_channel_key": source_key,
        "app_package": "com.tencent.mm",
        "display_name": "2023级通知群",
        "reliability": "MEDIUM",
        "adapter_version": "wechat-notification-v1",
        "source_app_version": "8.0.60",
    }
    headers = {"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc21"}
    first = await authorized_client.post("/v1/source-channels", headers=headers, json=payload)
    second = await authorized_client.post("/v1/source-channels", headers=headers, json=payload)

    assert first.status_code == 201
    assert second.status_code == 201
    assert first.json()["source_channel_key"] == source_key
    assert second.json() == first.json()


async def test_first_event_is_accepted_after_client_key_registration(
    authorized_client: AsyncClient,
) -> None:
    source_key = "018f78c8-7517-7a0d-8ab4-3b7749f8cc22"
    registered = await authorized_client.post(
        "/v1/source-channels",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc23"},
        json={
            "source_channel_key": source_key,
            "app_package": "com.tencent.mm",
            "display_name": "测试通知群",
            "reliability": "MEDIUM",
            "adapter_version": "wechat-notification-v1",
            "source_app_version": "8.0.60",
        },
    )
    accepted = await authorized_client.post(
        "/v1/device-events/notifications",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc24"},
        json={
            "source_channel_key": source_key,
            "capture_method": "NOTIFICATION",
            "occurred_at": "2026-08-24T12:00:00+08:00",
            "sender_label": "辅导员",
            "source_event_key": "notification-1",
            "normalized_text": "请完成学籍登记",
            "adapter_version": "wechat-notification-v1",
        },
    )

    assert registered.status_code == 201
    assert accepted.status_code == 202
