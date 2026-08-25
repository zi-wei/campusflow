from datetime import UTC, datetime, timedelta
from uuid import uuid4

from campusflow.agent.clustering import ClusterCandidate, should_join_cluster


def test_time_alone_never_merges_unrelated_messages() -> None:
    now = datetime.now(UTC)
    candidate = ClusterCandidate(uuid4(), "奖学金申请", None, now)
    assert not should_join_cluster(candidate, "今晚停水", None, now + timedelta(minutes=1))


def test_same_link_and_topic_merge_continuation() -> None:
    now = datetime.now(UTC)
    candidate = ClusterCandidate(
        uuid4(), "学籍登记稍后发链接", "https://x.example/a", now
    )
    assert should_join_cluster(
        candidate,
        "补充:学籍登记入口 https://x.example/a",
        "https://x.example/a",
        now + timedelta(minutes=8),
    )
