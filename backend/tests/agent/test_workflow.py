from campusflow.agent.workflow import next_state


def test_low_confidence_requires_review() -> None:
    assert next_state(0.69, "RELEVANT", []) == "NEEDS_USER_REVIEW"


def test_missing_link_waits_for_context() -> None:
    assert next_state(0.95, "RELEVANT", ["submission.url"]) == "WAITING_CONTEXT"


def test_irrelevant_notice_stops() -> None:
    assert next_state(0.95, "IRRELEVANT", []) == "IRRELEVANT"


def test_cancellation_and_conflict_do_not_create_ready_task() -> None:
    assert next_state(0.95, "RELEVANT", [], relation="CANCELLATION") == "CANCELLED"
    assert next_state(0.95, "RELEVANT", [], conflicting=True) == "CONFLICTING"
