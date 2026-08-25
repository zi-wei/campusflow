from collections import deque
from dataclasses import dataclass
from typing import Protocol
from uuid import UUID

from campusflow.agent.schemas import NoticeAnalysis


@dataclass(frozen=True)
class ContextEvent:
    event_id: UUID
    occurred_at: str
    sender_label: str | None
    text: str


@dataclass(frozen=True)
class NoticeContext:
    events: list[ContextEvent]
    profile: dict[str, str]


@dataclass(frozen=True)
class ModelCallUsage:
    provider: str
    provider_request_id: str | None
    model: str
    input_tokens: int | None
    output_tokens: int | None
    total_tokens: int | None
    latency_ms: int
    error_code: str | None


@dataclass(frozen=True)
class ModelInvocation:
    analysis: NoticeAnalysis
    calls: tuple[ModelCallUsage, ...]


class ModelGateway(Protocol):
    async def healthcheck(self) -> bool: ...

    async def analyze(self, context: NoticeContext) -> ModelInvocation: ...


class FakeModelGateway:
    def __init__(self, responses: list[NoticeAnalysis]) -> None:
        self._responses = deque(responses)
        self.calls: list[NoticeContext] = []

    async def healthcheck(self) -> bool:
        return True

    async def analyze(self, context: NoticeContext) -> ModelInvocation:
        self.calls.append(context)
        if not self._responses:
            raise RuntimeError("FakeModelGateway response queue is empty")
        return ModelInvocation(
            analysis=self._responses.popleft(),
            calls=(ModelCallUsage("fake", None, "fake", 0, 0, 0, 0, None),),
        )
