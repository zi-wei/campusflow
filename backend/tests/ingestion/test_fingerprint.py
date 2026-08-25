from campusflow.ingestion.fingerprint import event_fingerprint


def test_fingerprint_normalizes_space_and_unicode() -> None:
    first = event_fingerprint("报名\u3000截止\uff1a8月28日  ")
    second = event_fingerprint("报名 截止:8月28日")
    assert first == second
