from campusflow.agent.models import (
    AgentRun,
    AuditEvent,
    ClusterEvent,
    ModelUsage,
    NoticeCluster,
    Task,
    TaskSource,
    TaskVersion,
    WorkflowEvent,
)


def test_gate_a_model_tables_are_unique_and_complete() -> None:
    models = [
        NoticeCluster,
        ClusterEvent,
        Task,
        TaskVersion,
        TaskSource,
        WorkflowEvent,
        AgentRun,
        AuditEvent,
        ModelUsage,
    ]
    names = [model.__tablename__ for model in models]
    assert len(names) == len(set(names))
    assert set(names) == {
        "notice_clusters",
        "cluster_events",
        "tasks",
        "task_versions",
        "task_sources",
        "workflow_events",
        "agent_runs",
        "audit_events",
        "model_usage",
    }
    assert "cluster_revision" in WorkflowEvent.__table__.c
    assert "provider_request_id" in ModelUsage.__table__.c
