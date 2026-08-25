from collections.abc import Awaitable, Callable
from typing import TypedDict
from uuid import UUID

from langgraph.graph import END, StateGraph

from campusflow.agent.model_gateway import ModelGateway, ModelInvocation, NoticeContext
from campusflow.agent.states import TaskState


class NoticeWorkflowState(TypedDict):
    cluster_id: UUID
    cluster_revision: int
    context: NoticeContext
    invocation: ModelInvocation | None
    workflow_state: TaskState
    error_code: str | None


SaveResult = Callable[
    [UUID, int, ModelInvocation, list[TaskState]], Awaitable[None]
]


def next_state(
    confidence: float,
    applicability: str,
    missing: list[str],
    relation: str = "NEW",
    conflicting: bool = False,
) -> TaskState:
    if relation == "CANCELLATION":
        return TaskState.CANCELLED
    if conflicting:
        return TaskState.CONFLICTING
    if confidence < 0.70:
        return TaskState.NEEDS_USER_REVIEW
    if applicability == "IRRELEVANT":
        return TaskState.IRRELEVANT
    if missing:
        return TaskState.WAITING_CONTEXT
    return TaskState.APPLICABILITY_CHECKED


def build_graph(model: ModelGateway, save_result: SaveResult, checkpointer):
    async def analyze(state: NoticeWorkflowState) -> NoticeWorkflowState:
        invocation = await model.analyze(state["context"])
        return {**state, "invocation": invocation}

    async def persist(state: NoticeWorkflowState) -> NoticeWorkflowState:
        invocation = state["invocation"]
        if invocation is None:
            raise RuntimeError("workflow invocation is missing")
        analysis = invocation.analysis
        target = next_state(
            analysis.confidence,
            analysis.applicability,
            analysis.missing_information,
            relation=analysis.relation,
            conflicting="CONFLICTING_SEGMENTS" in analysis.missing_information,
        )
        path = [TaskState.EXTRACTED]
        if target in {
            TaskState.APPLICABILITY_CHECKED,
            TaskState.IRRELEVANT,
            TaskState.WAITING_CONTEXT,
        }:
            path.append(TaskState.APPLICABILITY_CHECKED)
        if target != path[-1]:
            path.append(target)
        await save_result(
            state["cluster_id"], state["cluster_revision"], invocation, path
        )
        return {**state, "workflow_state": target}

    graph = StateGraph(NoticeWorkflowState)
    graph.add_node("analyze", analyze)
    graph.add_node("persist", persist)
    graph.set_entry_point("analyze")
    graph.add_edge("analyze", "persist")
    graph.add_edge("persist", END)
    return graph.compile(checkpointer=checkpointer)
