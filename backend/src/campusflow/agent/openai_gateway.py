import asyncio
import json
from time import perf_counter

from openai import AsyncOpenAI, OpenAIError

from campusflow.agent.model_gateway import (
    ModelCallUsage,
    ModelInvocation,
    NoticeContext,
)
from campusflow.agent.schemas import NoticeAnalysis
from campusflow.agent.token_budget import merge_segment_analyses, segment_context


class ModelOutputInvalid(RuntimeError):
    def __init__(self, message: str, calls: tuple[ModelCallUsage, ...]) -> None:
        super().__init__(message)
        self.calls = calls


class ModelProviderError(RuntimeError):
    def __init__(self, message: str, calls: tuple[ModelCallUsage, ...]) -> None:
        super().__init__(message)
        self.calls = calls


class OpenAIModelGateway:
    def __init__(self, client: AsyncOpenAI, model: str) -> None:
        self.client = client
        self.model = model
        self._semaphore = asyncio.Semaphore(2)

    async def healthcheck(self) -> bool:
        try:
            await self.client.models.retrieve(self.model, timeout=10.0)
            return True
        except OpenAIError:
            return False

    async def analyze(self, context: NoticeContext) -> ModelInvocation:
        safe_profile = {
            key: value
            for key, value in context.profile.items()
            if key in {"college", "grade", "major", "class_name"}
        }
        analyses: list[NoticeAnalysis] = []
        calls: list[ModelCallUsage] = []
        for segment in segment_context(
            context, safe_profile, self.model, max_input_tokens=20_000
        ):
            parsed = None
            for attempt in range(2):
                request_input = segment
                if attempt == 1:
                    request_input = {
                        **segment,
                        "repair": (
                            "The previous response violated the JSON schema. "
                            "Return a valid schema instance."
                        ),
                    }
                started = perf_counter()
                try:
                    async with self._semaphore:
                        response = await self.client.responses.parse(
                            model=self.model,
                            input=[
                                {
                                    "role": "user",
                                    "content": json.dumps(
                                        request_input,
                                        ensure_ascii=False,
                                        sort_keys=True,
                                        separators=(",", ":"),
                                    ),
                                }
                            ],
                            text_format=NoticeAnalysis,
                            store=False,
                            timeout=45.0,
                        )
                except Exception as error:
                    calls.append(
                        ModelCallUsage(
                            "openai",
                            None,
                            self.model,
                            None,
                            None,
                            None,
                            round((perf_counter() - started) * 1000),
                            type(error).__name__,
                        )
                    )
                    raise ModelProviderError("OpenAI Responses API call failed", tuple(calls)) from error
                usage = getattr(response, "usage", None)
                calls.append(
                    ModelCallUsage(
                        provider="openai",
                        provider_request_id=getattr(response, "id", None),
                        model=self.model,
                        input_tokens=getattr(usage, "input_tokens", None),
                        output_tokens=getattr(usage, "output_tokens", None),
                        total_tokens=getattr(usage, "total_tokens", None),
                        latency_ms=round((perf_counter() - started) * 1000),
                        error_code=None,
                    )
                )
                parsed = response.output_parsed
                if parsed is not None:
                    analyses.append(parsed)
                    break
            if parsed is None:
                raise ModelOutputInvalid(
                    "model returned invalid structured output twice", tuple(calls)
                )
        return ModelInvocation(
            analysis=merge_segment_analyses(analyses), calls=tuple(calls)
        )
