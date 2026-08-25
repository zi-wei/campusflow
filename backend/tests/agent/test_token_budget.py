from uuid import uuid4

import pytest

from campusflow.agent.model_gateway import ContextEvent, NoticeContext
from campusflow.agent.token_budget import (
    ContextBudgetExceeded,
    segment_context,
    serialized_token_count,
)


def test_large_context_is_deterministic_and_within_budget() -> None:
    event_id = uuid4()
    paragraphs = [f"第{i}段 " + ("普通通知内容 " * 120) for i in range(220)]
    context = NoticeContext(
        events=[
            ContextEvent(
                event_id=event_id,
                occurred_at="2026-08-24T12:00:00+08:00",
                sender_label="辅导员",
                text="\n\n".join(paragraphs),
            )
        ],
        profile={"grade": "2023级"},
    )

    first = segment_context(context, context.profile, "gpt-5-mini", 20_000)
    second = segment_context(context, context.profile, "gpt-5-mini", 20_000)

    assert first == second
    assert len(first) > 1
    assert all(serialized_token_count(item, "gpt-5-mini") <= 20_000 for item in first)
    paragraph_indexes = [
        event["paragraph_index"] for item in first for event in item["events"]
    ]
    assert paragraph_indexes == list(range(len(paragraphs)))
    assert {event["event_id"] for item in first for event in item["events"]} == {
        str(event_id)
    }


def test_oversized_protected_paragraph_raises_before_model_call() -> None:
    context = NoticeContext(
        events=[
            ContextEvent(
                event_id=uuid4(),
                occurred_at="2026-08-24T12:00:00+08:00",
                sender_label="辅导员",
                text="截止8月28日18:00, 需提交学生证材料 " + ("不可拆分 " * 1_000),
            )
        ],
        profile={"grade": "2023级"},
    )

    with pytest.raises(ContextBudgetExceeded):
        segment_context(context, context.profile, "gpt-5-mini", 300)
