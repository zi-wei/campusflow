import json
import re
import unicodedata
from dataclasses import asdict
from typing import Any

import tiktoken

from campusflow.agent.model_gateway import NoticeContext
from campusflow.agent.schemas import NoticeAnalysis

INSTRUCTION = (
    "Analyze campus notice events. Return only one NoticeAnalysis matching the response schema. "
    "Use evidence quotes verbatim and never invent missing facts."
)
PROTECTED_PARAGRAPH = re.compile(
    r"(?:截止|\d{1,2}月\d{1,2}日|\d{1,2}:\d{2}|材料|学生证|身份证|附件)"
)


class ContextBudgetExceeded(ValueError):
    pass


def _encoding(model: str):
    try:
        return tiktoken.encoding_for_model(model)
    except KeyError:
        return tiktoken.get_encoding("o200k_base")


def serialized_payload(value: Any) -> str:
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


def serialized_token_count(value: Any, model: str) -> int:
    return len(_encoding(model).encode(serialized_payload(value)))


def _base_segment(profile: dict[str, str]) -> dict[str, Any]:
    return {
        "instruction": INSTRUCTION,
        "profile": dict(sorted(profile.items())),
        "events": [],
        "response_schema": NoticeAnalysis.model_json_schema(),
    }


def _event_payload(event) -> dict[str, Any]:
    payload = asdict(event)
    payload["event_id"] = str(event.event_id)
    return payload


def segment_context(
    context: NoticeContext,
    safe_profile: dict[str, str],
    model: str,
    max_input_tokens: int = 20_000,
) -> list[dict[str, Any]]:
    base = _base_segment(safe_profile)
    if serialized_token_count(base, model) > max_input_tokens:
        raise ContextBudgetExceeded("fixed prompt envelope exceeds the input budget")
    segments: list[dict[str, Any]] = []
    current = _base_segment(safe_profile)

    def flush() -> None:
        nonlocal current
        if current["events"]:
            segments.append(current)
            current = _base_segment(safe_profile)

    for event in sorted(context.events, key=lambda item: (item.occurred_at, str(item.event_id))):
        payload = _event_payload(event)
        candidate = {**current, "events": [*current["events"], payload]}
        if serialized_token_count(candidate, model) <= max_input_tokens:
            current = candidate
            continue
        flush()
        empty_candidate = {**current, "events": [payload]}
        if serialized_token_count(empty_candidate, model) <= max_input_tokens:
            current = empty_candidate
            continue

        paragraphs = [part.strip() for part in re.split(r"\n\s*\n", event.text) if part.strip()]
        if not paragraphs:
            raise ContextBudgetExceeded("empty event cannot be segmented")
        for index, paragraph in enumerate(paragraphs):
            paragraph_payload = {
                **payload,
                "text": paragraph,
                "paragraph_index": index,
            }
            standalone = {**_base_segment(safe_profile), "events": [paragraph_payload]}
            if serialized_token_count(standalone, model) > max_input_tokens:
                kind = "protected" if PROTECTED_PARAGRAPH.search(paragraph) else "ordinary"
                raise ContextBudgetExceeded(f"{kind} paragraph exceeds the input budget")
            paragraph_candidate = {
                **current,
                "events": [*current["events"], paragraph_payload],
            }
            if serialized_token_count(paragraph_candidate, model) > max_input_tokens:
                flush()
                current = standalone
            else:
                current = paragraph_candidate
    flush()
    return segments or [_base_segment(safe_profile)]


def _normalized(value: str) -> str:
    return " ".join(unicodedata.normalize("NFKC", value).lower().split())


def merge_segment_analyses(analyses: list[NoticeAnalysis]) -> NoticeAnalysis:
    if not analyses:
        raise ValueError("at least one segment analysis is required")
    first = analyses[0]
    evidence = []
    seen_evidence: set[tuple[str, str]] = set()
    materials: list[str] = []
    seen_materials: set[str] = set()
    for analysis in analyses:
        for item in analysis.evidence:
            key = (str(item.event_id), item.quote)
            if key not in seen_evidence:
                seen_evidence.add(key)
                evidence.append(item)
        for material in analysis.required_material_names:
            if material not in seen_materials:
                seen_materials.add(material)
                materials.append(material)

    actions = {_normalized(item.action) for item in analyses}
    deadlines = {(item.deadline_original, item.deadline_value) for item in analyses}
    conflicting = len(actions) > 1 or len(deadlines) > 1
    missing = list(dict.fromkeys(value for item in analyses for value in item.missing_information))
    if conflicting and "CONFLICTING_SEGMENTS" not in missing:
        missing.append("CONFLICTING_SEGMENTS")
    return first.model_copy(
        update={
            "applicability": "UNKNOWN" if conflicting else first.applicability,
            "deadline_original": None if len(deadlines) > 1 else first.deadline_original,
            "deadline_value": None if len(deadlines) > 1 else first.deadline_value,
            "required_material_names": materials,
            "missing_information": missing,
            "evidence": evidence,
            "confidence": min(item.confidence for item in analyses),
        }
    )
