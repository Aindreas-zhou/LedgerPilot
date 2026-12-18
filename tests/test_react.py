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


def test_policy_action_is_bound_to_authorized_evidence():
    state = case()
    state.available = [{"action": "knowledge", "target": "E1"}]
    state.required = ["knowledge"]
    lookup = Decision(action="knowledge", target="E1", query="人工复核 降额依据")
    assert validate_step(lookup, state)
    assert not validate_step(lookup.model_copy(update={"target": "E9"}), state)
    assert not validate_step(lookup.model_copy(update={"query": "AP123456 降额"}), state)
    assert not validate_step(Decision(action="finish", answer="符合制度", refs=["E1"]), state)


def test_retry_uses_domain_feedback_and_preserves_evidence_checks(monkeypatch):
    from agent.conversation import react

    state = case()
    state.feedback = "请重新核验"
    state.available = []
    state.observations.append(dict(tool="knowledge", count=0, summary="无历史制度", rows=[]))

    def complete(prompt, instruction, **options):
        assert "仅供参考" in prompt["feedback"]
        assert options["disable_thinking"]
        return Completion('{"action":"finish","refs":["E1"],"answer":"降额99999元"}', "request", "mock", 5)

    monkeypatch.setattr(react, "request_completion", complete)
    assert react.decide_step(state)["action"] == "retry"


def test_cross_module_counts_and_unpublished_batches():
    state = StepRequest(
        question="今天总账告警有账务影响吗，按制度如何处理？",
        recent=[], available=[],
        observations=[
            dict(tool="monitor", count=1, summary="日间延迟1条",
                 rows=[dict(tool="monitor", ref="E1", text="接收延迟")]),
            dict(tool="reconcile", count=1, summary="同版对账已发布1批，共0项差异",
                 rows=[dict(tool="reconcile", ref="E2", text="无差异")]),
            dict(tool="knowledge", count=1, summary="当日有效",
                 rows=[dict(tool="knowledge", ref="E3", target="E1", excerpt="通知运维")]),
        ],
    )
    answer = Decision(action="finish", answer="延迟1条，0项差异，应通知运维。", refs=["E1", "E2", "E3"])
    assert validate_step(answer, state)
    assert not validate_step(answer.model_copy(update={"refs": ["E1", "E2"]}), state)
    abstain = Decision(action="finish", policyMissing=True, refs=["E1", "E2"])
    assert validate_step(abstain, state)
    assert not validate_step(abstain.model_copy(update={"refs": ["E1"]}), state)
    assert not validate_step(abstain, case())
    assert not validate_step(answer.model_copy(update={"answer": "差异999元"}), state)
    state.observations[1]["summary"] = "同版对账已发布0批，1批未发布"
    assert not validate_step(answer, state)
    assert not validate_step(answer.model_copy(update={"answer": "有未发布批次，账务已对齐"}), state)
    assert not validate_step(answer.model_copy(update={"answer": "未发布，0项差异"}), state)
    assert validate_step(answer.model_copy(update={"answer": "同版对账未发布，无法判断。"}), state)
