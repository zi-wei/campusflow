from langgraph.checkpoint.memory import InMemorySaver
from sqlalchemy import select

from campusflow.agent.model_gateway import FakeModelGateway
from campusflow.agent.models import AgentRun, ClusterEvent
from campusflow.agent.schemas import NoticeAnalysis
from campusflow.worker import Worker


async def test_notice_to_confirmed_task(
    authorized_client, bound_source, db_session
) -> None:
    profile = await authorized_client.patch(
        "/v1/profile",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc51"},
        json={
            "college": "计算机学院",
            "grade": "2023级",
            "major": "软件工程",
            "class_name": "1班",
        },
    )
    consent = await authorized_client.post(
        "/v1/consents/model-provider",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc52"},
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
    accepted = await authorized_client.post(
        "/v1/device-events/notifications",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc53"},
        json={
            "source_channel_key": str(bound_source.source_channel_key),
            "capture_method": "NOTIFICATION",
            "occurred_at": "2026-08-24T12:00:00+08:00",
            "sender_label": "辅导员",
            "normalized_text": "2023级同学请登记学籍",
            "adapter_version": "wechat-notification-v1",
        },
    )
    assert profile.status_code == 200
    assert consent.status_code == 201
    assert accepted.status_code == 202

    event_id = accepted.json()["event_id"]
    run = await db_session.scalar(
        select(AgentRun)
        .join(ClusterEvent, ClusterEvent.cluster_id == AgentRun.cluster_id)
        .where(ClusterEvent.event_id == event_id)
    )
    assert run is not None
    analysis = NoticeAnalysis(
        title="学籍登记",
        category="registration",
        action="登记学籍",
        applicability="RELEVANT",
        applicability_reason="适用于2023级",
        deadline_original=None,
        deadline_value=None,
        required_material_names=[],
        submission_url=None,
        missing_information=[],
        relation="NEW",
        evidence=[{"event_id": event_id, "quote": "2023级同学请登记学籍"}],
        confidence=0.69,
    )
    await Worker(FakeModelGateway([analysis]), InMemorySaver()).process_run(db_session, run)

    tasks = await authorized_client.get("/v1/tasks")
    task_id = tasks.json()["items"][0]["id"]
    detail = await authorized_client.get(f"/v1/tasks/{task_id}")
    review = await authorized_client.post(
        f"/v1/tasks/{task_id}/review",
        headers={"Idempotency-Key": "018f78c8-7517-7a0d-8ab4-3b7749f8cc54"},
        json={
            "expected_version": 1,
            "action": "CONFIRM",
            "corrections": [],
            "note": None,
        },
    )

    assert detail.json()["evidence"][0]["excerpt"] == "2023级同学请登记学籍"
    assert review.status_code == 200
    assert review.json()["status"] == "APPLICABILITY_CHECKED"
