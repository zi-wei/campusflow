import re
from datetime import datetime
from zoneinfo import ZoneInfo

import dateparser

SHANGHAI = ZoneInfo("Asia/Shanghai")


def resolve_deadline(original: str | None, source_time: datetime) -> datetime | None:
    if not original:
        return None
    local_source = source_time.astimezone(SHANGHAI)
    match = re.search(
        r"(?P<month>\d{1,2})月(?P<day>\d{1,2})日\s*"
        r"(?:(?P<hour>\d{1,2})(?::|点)(?P<minute>\d{2})?)?",
        original,
    )
    if match:
        candidate = datetime(
            local_source.year,
            int(match.group("month")),
            int(match.group("day")),
            int(match.group("hour") or 23),
            int(match.group("minute") or 59),
            tzinfo=SHANGHAI,
        )
        if candidate < local_source:
            candidate = candidate.replace(year=candidate.year + 1)
        return candidate
    parsed = dateparser.parse(
        original.replace("前", ""),
        languages=["zh"],
        settings={
            "RELATIVE_BASE": local_source.replace(tzinfo=None),
            "TIMEZONE": "Asia/Shanghai",
            "RETURN_AS_TIMEZONE_AWARE": True,
            "PREFER_DATES_FROM": "future",
        },
    )
    return parsed.astimezone(SHANGHAI) if parsed else None
