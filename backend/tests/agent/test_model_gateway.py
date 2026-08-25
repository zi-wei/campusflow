from datetime import datetime
from uuid import uuid4

from campusflow.agent.model_gateway import FakeModelGateway, NoticeContext
from campusflow.agent.schemas import NoticeAnalysis


async def test_fake_gateway_returns_queued_analysis() -> None:
    expected = NoticeAnalysis(
        title="学籍登记",
        category="registration",
        action="填写登记表",
        applicability="RELEVANT",
        applicability_reason="适用于2023级",
        deadline_original="8月28日18:00前",
        deadline_value=datetime.fromisoformat("2026-08-28T18:00:00+08:00"),
        required_material_names=["学生证"],
        submission_url="https://example.edu/form",
        missing_information=[],
        relation="NEW",
        evidence=[{"event_id": uuid4(), "quote": "请于8月28日18:00前填写"}],
        confidence=0.95,
    )
    gateway = FakeModelGateway([expected])
    actual = await gateway.analyze(NoticeContext(events=[], profile={"grade": "2023"}))
    assert actual.analysis == expected
    assert actual.calls[0].provider == "fake"
    assert len(gateway.calls) == 1
