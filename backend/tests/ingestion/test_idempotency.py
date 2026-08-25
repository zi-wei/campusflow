async def test_replayed_idempotency_key_returns_original_event(
    authorized_client, bound_source
) -> None:
    headers = {"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc11"}
    payload = {
        "source_channel_key": str(bound_source.source_channel_key),
        "capture_method": "NOTIFICATION",
        "occurred_at": "2026-08-24T12:00:00+08:00",
        "sender_label": "辅导员",
        "normalized_text": "报名截止:8月28日",
        "adapter_version": "wechat-notification-v1",
    }
    first = await authorized_client.post(
        "/v1/device-events/notifications", headers=headers, json=payload
    )
    second = await authorized_client.post(
        "/v1/device-events/notifications", headers=headers, json=payload
    )

    assert first.status_code == 202
    assert second.status_code == 202
    assert second.json() == {
        "event_id": first.json()["event_id"],
        "duplicate": True,
        "canonical_event_id": first.json()["event_id"],
    }


async def test_cross_capture_duplicate_links_to_notification(
    authorized_client, bound_source
) -> None:
    first = event_payload(bound_source, method="NOTIFICATION", second=0)
    second = event_payload(bound_source, method="ACCESSIBILITY", second=59)
    accepted = await authorized_client.post(
        "/v1/device-events/notifications",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc15"},
        json=first,
    )
    duplicate = await authorized_client.post(
        "/v1/device-events/notifications",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc16"},
        json=second,
    )

    assert duplicate.status_code == 202
    assert duplicate.json()["duplicate"] is True
    assert duplicate.json()["canonical_event_id"] == accepted.json()["event_id"]


def event_payload(bound_source, method: str, second: int) -> dict:
    return {
        "source_channel_key": str(bound_source.source_channel_key),
        "capture_method": method,
        "occurred_at": f"2026-08-24T12:00:{second:02d}+08:00",
        "sender_label": "辅导员",
        "source_event_key": None,
        "normalized_text": "报名截止:8月28日",
        "adapter_version": "wechat-notification-v1",
    }
