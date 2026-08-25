from datetime import datetime

from campusflow.agent.deadlines import resolve_deadline


def test_resolve_chinese_deadline_in_shanghai_timezone() -> None:
    source = datetime.fromisoformat("2026-08-24T12:00:00+08:00")
    assert resolve_deadline("8月28日18:00前", source) == datetime.fromisoformat(
        "2026-08-28T18:00:00+08:00"
    )
