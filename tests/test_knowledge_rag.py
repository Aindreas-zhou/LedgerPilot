"""§5.8. Exercise an authorized RAG turn using the running SIM services."""

import pytest

from .test_integration import client, data, eventually


def test_original_file_and_grounded_mixed_answer():
    fixture = (
        "制度名称,内容\n"
        "蓝杉手续费退费规定,蓝杉手续费退费前必须核实原交易流水号和原收费金额。"
        "受理后由会计接口核对退费记录。\n"
    ).encode()
    name = "蓝杉手续费退费规定"
    with (
        client("KB") as kb,
        client("KB-REVIEW") as reviewer,
        client("SZ") as sz,
        client("GZ") as gz,
    ):
        upload = data(kb.post("knowledge/extract", files={"file": ("sim-policy.csv", fixture)}))
        item = data(kb.post("knowledge/versions", json={
            "title": name, "content": upload["content"], "scope": "SZ",
            "validFrom": "2026-01-01", "attachmentId": upload["attachmentId"],
        }))
        url = "knowledge/versions/" + item["id"]
        assert kb.get(url + "/attachment").content == fixture
        assert sz.get(url + "/attachment").status_code == 404
        assert gz.get(url + "/attachment").status_code == 404
        data(reviewer.post(url + "/review", json={"decision": "PUBLISHED", "reason": "模拟验收"},
                           headers={"If-Match": "1"}))
        chat = data(sz.post("conversations", json={}))
        chat_url = "conversations/" + chat["id"]

        def revoke():
            data(reviewer.post(url + "/review", json={"decision": "REVOKED", "reason": "验收结束"},
                               headers={"If-Match": "2"}))

        revoked = False
        try:
            def search(u):
                return data(u.post("knowledge/search", json={"question": name}))

            eventually(lambda: any(d["id"] == item["id"] for d in search(sz)))
            assert all(d["id"] != item["id"] for d in search(gz))
            assert sz.get(url + "/attachment").content == fixture
            assert gz.get(url + "/attachment").status_code == 404
            def ask_document(user, rev="2"):
                return user.post(url + "/ask", json={"question": "退费前核对什么？"},
                                 headers={"If-Match": rev}, timeout=60)
            assert ask_document(gz).status_code == 404
            assert ask_document(sz, "1").status_code == 409
            if not data(sz.get("agent/health"))["configured"]:
                pytest.skip("需要已授权的模型密钥验证生成答案")

            single = data(ask_document(sz))
            assert single["knowledgeEvidence"]
            assert all(e["title"] == name for e in single["knowledgeEvidence"])
            body = data(sz.post(chat_url + "/messages", json={
                "text": "按蓝杉手续费退费规定，退费前核对什么？顺便查询本批退费总额。"
            }))["body"]
            assert body["rag"]["status"] == "ANSWERED"
            assert body["rag"]["model"] == "deepseek-flash"
            assert "原交易流水号" in body["answer"] and "原收费金额" in body["answer"]
            assert "退费总额为" in body["answer"]
            assert "查询退费总额" in body["toolSteps"]
            assert body["dataLabel"].startswith("业务日期")
            assert any(ref["title"] == name and ref["version"] == 2
                       for ref in body["knowledgeEvidence"])
            assert "retrievalMs" in body["rag"]
            assert "claims" not in body["rag"]
            assert body["rag"]["evidenceCount"] == len(body["knowledgeEvidence"])
            assert body["rag"]["contextTurns"] == 0
            assert body["intentRequestId"] and body["rag"]["requestId"]
            assert body["intentRequestId"] != body["rag"]["requestId"]

            follow_up = data(sz.post(chat_url + "/messages", json={
                "text": "那在同一个退费流程里，受理后该做什么？"
            }))["body"]
            assert follow_up["rag"]["status"] == "ANSWERED"
            assert follow_up["rag"]["contextTurns"] == 1
            assert follow_up["rag"]["evidenceCount"] > 0
            assert follow_up["rag"]["requestId"] != follow_up["intentRequestId"]
            assert "会计接口" in follow_up["answer"] and "核对" in follow_up["answer"]

            revoke()
            revoked = True
            recalled = [item["body"] for item in data(sz.get(chat_url))]
            assert "原交易流水号" not in recalled[0]["answer"]
            assert "会计接口" not in recalled[-1]["answer"]
            for previous in recalled:
                assert "来源已失效或不可见" in [r["title"] for r in previous["knowledgeEvidence"]]
            assert sz.get(url + "/attachment").status_code == 404
        finally:
            if not revoked:
                revoke()
            sz.delete(chat_url)



def test_document_answer_rejects_foreign_citations_on_both_attempts(monkeypatch):
    from agent.common.gateway import Completion
    from agent.knowledge import answer as rag

    calls = []
    def provider(payload, instructions, **kwargs):
        calls.append(kwargs["disable_thinking"])
        return Completion(
            '{"claims":[{"text":"没有依据","sources":["K2"]}]}', "test", "test", 1
        )

    monkeypatch.setattr(rag, "request_completion", provider)
    request = rag.AnswerRequest(
        question="怎么审批？", document_only=True,
        sources=[rag.Source(ref="K1", title="制度", locator="第一条", excerpt="由主管审批。")],
    )
    assert rag.generate(request) is None
    assert calls == [False, True]


def test_generation_sends_history_and_retrieved_passages_together(monkeypatch):
    from agent.common.gateway import Completion
    from agent.knowledge import answer as rag

    requests = []

    def provider(payload, instructions, **kwargs):
        requests.append(payload)
        return Completion(
            '{"claims":[{"text":"核销后仍保留追索权。","sources":["K1"]}]}',
            "completion-test-id",
            "deepseek-flash",
            120,
        )

    monkeypatch.setattr(rag, "request_completion", provider)
    result = rag.generate(rag.AnswerRequest(
        question="那之后呢？",
        search_query="核销后追索权",
        recent=[rag.PreviousTurn(question="核销是什么？", answer="上一轮讨论了核销审批。")],
        sources=[rag.Source(ref="K1", title="演练制度", locator="第 1 段",
                            excerpt="核销后仍保留追索权。", parent="P1")],
        parents=[rag.ParentPassage(ref="P1", title="演练制度", locator="核销章节",
                                   excerpt="核销需要审批。核销后仍保留追索权。")],
    ))
    assert requests[0]["recent"][0]["answer"] == "上一轮讨论了核销审批。"
    assert requests[0]["sources"][0]["excerpt"] == "核销后仍保留追索权。"
    assert requests[0]["search_query"] == "核销后追索权"
    assert requests[0]["sources"][0]["parent"] == "P1"
    assert "核销需要审批" in requests[0]["parents"][0]["excerpt"]
    assert result["requestId"] == "completion-test-id"
    assert result["claims"][0]["sources"] == ["K1"]
