"""Tests for the private memory boundary. No live gateway or database required."""

import json

from agent.common.gateway import Completion
from agent.conversation import memory


def finding(kind, sources):
    return {
        "type": kind,
        "title": "回答顺序",
        "content": "先说结论",
        "sources": sources,
    }


def run(monkeypatch, mode, items):
    def reply(prompt, instruction, **kwargs):
        assert prompt["questions"][1] == "先说结论再列依据"
        assert kwargs["json_mode"]
        return Completion(json.dumps({"items": items}), "r1", "mock", 10)

    monkeypatch.setattr(memory, "request_completion", reply)
    result = memory.extract(
        memory.Extraction(mode=mode, questions=["先说结论再列依据", "请先说结论"])
    )
    assert result["requestId"] == "r1"
    return result["items"]


def test_habit_requires_independent_observations(monkeypatch):
    valid = finding("habit", [1, 2])
    assert run(
        monkeypatch,
        "turn",
        [
            finding("habit", [1, 1]),
            finding("habit", [1, 3]),
            finding("habit", [0, 1]),
            valid,
        ],
    ) == [valid]


def test_only_current_request_can_change_preferences(monkeypatch):
    valid = finding("preference", [1])
    assert run(
        monkeypatch,
        "turn",
        [
            finding("preference", [2]),
            finding("summary", [1]),
            {},
            valid,
        ],
    ) == [valid]


def test_summary_cannot_change_personal_preferences(monkeypatch):
    summary = finding("summary", [1, 2])
    assert run(monkeypatch, "summary", [finding("habit", [1, 2]), summary]) == [summary]


def test_history_can_use_earlier_evidence(monkeypatch):
    older = finding("preference", [2])
    assert run(monkeypatch, "review", [older, finding("habit", [1])]) == [older]


def test_unavailable_gateway_does_not_create_memory(monkeypatch):
    monkeypatch.setattr(memory, "request_completion", lambda *a, **kw: None)
    assert memory.extract(memory.Extraction(mode="turn", questions=["你好"])) is None


def test_table_habit_is_grounded_in_multiple_requests():
    payload = memory.Extraction(
        mode="turn",
        questions=["请用表格列出手续费", "用表格展示转账流程", "这次用表格说明"],
    )
    items = memory.normalize_findings(payload, [])
    assert items[0]["sources"] == [1, 2]
    payload.questions[0] = "不要用表格回答"
    assert memory.normalize_findings(payload, []) == []


def test_normalize_model_wording():
    payload = memory.Extraction(
        mode="turn", questions=["今后请默认简洁回答，不需要展开"]
    )
    item = dict(
        finding("preference", [1]), title="回答详略", content="简洁回答，无需展开"
    )
    assert memory.normalize_findings(payload, [item])[0]["content"] == "简洁"


def test_summary_scope_is_supplied_by_server(monkeypatch):
    short = {"type": "summary", "content": "员工询问了如何核对交易。"}
    assert run(monkeypatch, "summary", [short]) == [
        dict(short, title="工作摘要", sources=[1, 2])
    ]


def test_conclusion_order_and_detail_are_independent():
    payload = memory.Extraction(
        mode="turn", questions=["以后回答我请简洁一些，先说结论，再列依据"]
    )
    brief = dict(finding("preference", [1]), title="回答详略", content="简洁")
    assert [item["title"] for item in memory.normalize_findings(payload, [brief])] == [
        "回答详略",
        "回答顺序",
    ]


def test_false_reference_to_current_turn_cannot_create_unrelated_habit():
    loan = {
        "title": "按姓名检索贷款申请",
        "content": "按已知线索查贷款申请",
        "type": "habit",
        "sources": [1, 2, 3],
    }
    assert not memory.supported_by_current_turn("用一句话解释什么是 RAG。", loan)
    assert memory.supported_by_current_turn("帮我找这笔贷款申请", loan)
