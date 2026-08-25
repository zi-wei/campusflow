from datetime import datetime
from types import SimpleNamespace
from uuid import uuid4

import pytest

from campusflow.agent.model_gateway import ContextEvent, NoticeContext
from campusflow.agent.openai_gateway import ModelOutputInvalid, OpenAIModelGateway
from campusflow.agent.schemas import NoticeAnalysis


def analysis(title: str = "学籍登记") -> NoticeAnalysis:
    return NoticeAnalysis(
        title=title,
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
        evidence=[{"event_id": uuid4(), "quote": "请登记"}],
        confidence=0.95,
    )


class FakeResponses:
    def __init__(self) -> None:
        self.requests: list[dict] = []
        self.queue: list[SimpleNamespace] = []

    async def parse(self, **request):
        self.requests.append(request)
        if not self.queue:
            self.queue_valid()
        return self.queue.pop(0)

    def queue_valid(
        self,
        *,
        response_id: str = "resp_default",
        input_tokens: int | None = 10,
        output_tokens: int | None = 5,
        total_tokens: int | None = 15,
    ) -> None:
        self.queue.append(
            SimpleNamespace(
                id=response_id,
                output_parsed=analysis(),
                usage=SimpleNamespace(
                    input_tokens=input_tokens,
                    output_tokens=output_tokens,
                    total_tokens=total_tokens,
                ),
            )
        )

    def queue_invalid_then_valid(self) -> None:
        self.queue.extend(
            [
                SimpleNamespace(id="invalid", output_parsed=None, usage=None),
                SimpleNamespace(id="valid", output_parsed=analysis(), usage=None),
            ]
        )

    def queue_invalid_then_invalid(self) -> None:
        self.queue.extend(
            [
                SimpleNamespace(id="invalid-1", output_parsed=None, usage=None),
                SimpleNamespace(id="invalid-2", output_parsed=None, usage=None),
            ]
        )


class FakeModels:
    async def retrieve(self, _model: str, timeout: float) -> object:
        return object()


class FakeOpenAIClient:
    def __init__(self) -> None:
        self.responses = FakeResponses()
        self.models = FakeModels()


@pytest.fixture
def fake_openai_client() -> FakeOpenAIClient:
    return FakeOpenAIClient()


@pytest.fixture
def notice_context() -> NoticeContext:
    return NoticeContext(
        events=[
            ContextEvent(
                event_id=uuid4(),
                occurred_at="2026-08-24T12:00:00+08:00",
                sender_label="辅导员",
                text="请完成学籍登记",
            )
        ],
        profile={
            "college": "计算机学院",
            "grade": "2023级",
            "major": "软件工程",
            "class_name": "1班",
            "student_number": "secret",
            "phone": "secret",
        },
    )


async def test_openai_gateway_disables_storage_and_redacts_profile(
    fake_openai_client, notice_context
) -> None:
    gateway = OpenAIModelGateway(fake_openai_client, model="gpt-5-mini")
    await gateway.analyze(notice_context)
    request = fake_openai_client.responses.requests[0]
    serialized = str(request)

    assert request["store"] is False
    assert request["model"] == "gpt-5-mini"
    assert "student_number" not in serialized
    assert "phone" not in serialized


async def test_openai_usage_is_returned_without_guessing_missing_values(
    fake_openai_client, notice_context
) -> None:
    fake_openai_client.responses.queue_valid(
        response_id="resp_123",
        input_tokens=321,
        output_tokens=45,
        total_tokens=366,
    )
    invocation = await OpenAIModelGateway(
        fake_openai_client, model="gpt-5-mini"
    ).analyze(notice_context)
    call = invocation.calls[0]
    assert (
        call.provider_request_id,
        call.input_tokens,
        call.output_tokens,
        call.total_tokens,
    ) == ("resp_123", 321, 45, 366)


async def test_invalid_structure_gets_one_repair_attempt(
    fake_openai_client, notice_context
) -> None:
    fake_openai_client.responses.queue_invalid_then_valid()
    gateway = OpenAIModelGateway(fake_openai_client, model="gpt-5-mini")
    await gateway.analyze(notice_context)
    assert len(fake_openai_client.responses.requests) == 2


async def test_second_invalid_structure_requires_review(
    fake_openai_client, notice_context
) -> None:
    fake_openai_client.responses.queue_invalid_then_invalid()
    gateway = OpenAIModelGateway(fake_openai_client, model="gpt-5-mini")
    with pytest.raises(ModelOutputInvalid) as caught:
        await gateway.analyze(notice_context)
    assert len(caught.value.calls) == 2
