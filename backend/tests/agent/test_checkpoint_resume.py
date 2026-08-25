from uuid import uuid4

import pytest
from langgraph.checkpoint.memory import InMemorySaver

from campusflow.agent.model_gateway import FakeModelGateway, NoticeContext
from campusflow.agent.schemas import NoticeAnalysis
from campusflow.agent.states import TaskState
from campusflow.agent.workflow import build_graph


async def test_checkpoint_resume_does_not_repeat_model_call() -> None:
    analysis = NoticeAnalysis(
        title="学籍登记",
        category="registration",
        action="填写登记表",
        applicability="RELEVANT",
        applicability_reason="适用于2023级",
        deadline_original=None,
        deadline_value=None,
        required_material_names=[],
        submission_url=None,
        missing_information=[],
        relation="NEW",
        evidence=[{"event_id": uuid4(), "quote": "请完成学籍登记"}],
        confidence=0.95,
    )
    gateway = FakeModelGateway([analysis])
    persistence_calls = []

    async def save_result(cluster_id, revision, invocation, path) -> None:
        persistence_calls.append((cluster_id, revision, invocation, path))
        if len(persistence_calls) == 1:
            raise RuntimeError("persistence failed after analysis")

    graph = build_graph(gateway, save_result, InMemorySaver())
    cluster_id = uuid4()
    config = {"configurable": {"thread_id": f"cluster:{cluster_id}:revision:1"}}
    initial = {
        "cluster_id": cluster_id,
        "cluster_revision": 1,
        "context": NoticeContext(events=[], profile={"grade": "2023级"}),
        "invocation": None,
        "workflow_state": TaskState.CONTEXT_COLLECTING,
        "error_code": None,
    }

    with pytest.raises(RuntimeError, match="persistence failed"):
        await graph.ainvoke(initial, config=config)
    result = await graph.ainvoke(None, config=config)

    assert len(gateway.calls) == 1
    assert len(persistence_calls) == 2
    assert persistence_calls[-1][3] == [
        TaskState.EXTRACTED,
        TaskState.APPLICABILITY_CHECKED,
    ]
    assert result["workflow_state"] == TaskState.APPLICABILITY_CHECKED
