"""Read-only agent protocol tests. No credentials or model network required."""

from agent.common import intent
from agent.common.gateway import Completion
from agent.conversation.react import Decision, StepRequest, validate_step


def case():
    return StepRequest(
        question="为什么申请金额和核定金额不同？",
        recent=[],
        observations=[
            {
                "tool": "applications",
                "count": 1,
                "summary": "1 笔",
                "rows": [
                    {
                        "tool": "applications",
                        "ref": "E1",
                        "application": "AP123456",
                        "amount": "85,000.00",
                        "approved": "75,000.00",
                        "reduction": "10000",
                    }
                ],
            }
        ],
        available=[{"action": "approvals", "target": "E1"}],
    )


def test_loop_only_accepts_exposed_tools_and_targets():
    state = case()
    assert validate_step(Decision(action="approvals", target="E1"), state)
    assert not validate_step(Decision(action="contracts", target="E1"), state)
    assert not validate_step(Decision(action="approvals", target="E2"), state)
    assert not validate_step(
        Decision(action="finish", answer="降低 10000 元", refs=["E1"]), state
    )


def test_final_uses_verified_numbers_and_evidence():
    state = case()
    state.available = []
    state.observations.append(
        {
            "tool": "approvals",
            "count": 1,
            "rows": [{"ref": "E2", "tool": "approvals", "opinion": "建议调低额度"}],
        }
    )

    def final(text, refs):
        return validate_step(Decision(action="finish", answer=text, refs=refs), state)

    assert final("建议调低额度，差额为10,000元。", ["E1", "E2"])
    assert not final("建议调低额度，差额为10001元。", ["E1", "E2"])
    assert not final("审批通过", ["E99"])
    assert not final("建议调低额度", ["E1"])


def test_contract_intent_uses_literal_constraints_only(monkeypatch):
    output = '{"actions":["LOAN_CONTRACTS"],"loan_query":{"amount":55000,"method":"先息后本","customer_id":"C888888"}}'
    monkeypatch.setattr(
        intent,
        "request_completion",
        lambda *a, **kw: Completion(output, "r1", "mock", 10),
    )
    result = intent.plan("查55000元先息后本贷款合同", "NONE", ["LOAN_CONTRACTS"])
    assert result["loan_query"] == {"amount": "55000", "method": "先息后本"}
    assert not intent.plan("查贷款合同", "NONE", ["HELP"])["actions"]
