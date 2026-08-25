import re
from dataclasses import dataclass
from datetime import datetime
from uuid import UUID


@dataclass(frozen=True)
class ClusterCandidate:
    cluster_id: UUID
    latest_text: str
    latest_url: str | None
    latest_at: datetime


CONTINUATION_MARKERS = ("补充", "更正", "取消", "见上文", "链接", "附件")


def tokens(text: str) -> set[str]:
    return set(re.findall(r"[\w\u4e00-\u9fff]{2,}", text.lower()))


def should_join_cluster(
    candidate: ClusterCandidate,
    text: str,
    url: str | None,
    occurred_at: datetime,
) -> bool:
    seconds = abs((occurred_at - candidate.latest_at).total_seconds())
    if seconds > 86_400:
        return False
    score = 0
    if url and candidate.latest_url and url == candidate.latest_url:
        score += 4
    overlap = tokens(text) & tokens(candidate.latest_text)
    score += min(len(overlap), 3)
    if any(marker in text for marker in CONTINUATION_MARKERS):
        score += 2
    if seconds <= 1_800:
        score += 1
    return score >= 4


def first_url(text: str) -> str | None:
    match = re.search(r"https?://[^\s<>]+", text)
    return match.group(0).rstrip(".,;:!?，。；：！？") if match else None
