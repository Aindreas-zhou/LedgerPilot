"""§5.6. Chat context must not fall through to the ledger tools."""

import pytest

from .test_integration import client, data


def test_chat_export_request_does_not_trigger_ledger_trace():
    with client("HQ-INV") as u:
        url = "conversations/" + data(u.post("conversations", json={}))["id"]
        try:
            for prompt in ("我需要你导出一份刚才的对话记录", "就是刚才的记录"):
                body = data(u.post(url + "/messages", json={"text": prompt}))["body"]
                assert body["plannedActions"] == ["EXPORT_CHAT"]
                assert body["replyMode"] == "EXPORT_UNAVAILABLE"
                assert "runId" not in body and "dataLabel" not in body
                assert "toolSteps" not in body
                assert "对话" in body["answer"] or "聊天" in body["answer"] or "会话" in body["answer"]
                assert "复制" in body["answer"]
                assert body.get("replyModel") in {None, "deepseek-flash"}
        finally:
            u.delete(url)


def test_simple_question_is_answered_by_model_without_business_tools():
    with client("HQ-INV") as u:
        if not data(u.get("agent/health"))["configured"]:
            pytest.skip("需要真实模型验证一般对话")
        url = "conversations/" + data(u.post("conversations", json={}))["id"]
        try:
            body = data(u.post(url + "/messages", json={"text": "用一句话解释什么是 RAG。"}))["body"]
            assert body["plannedActions"] == ["CHAT"]
            assert body["replyModel"] == "deepseek-flash"
            assert "检索" in body["answer"] and "生成" in body["answer"]
            assert "toolSteps" not in body and "runId" not in body
        finally:
            u.delete(url)



def test_model_reply_retries_after_an_empty_result(monkeypatch):
    from agent.conversation import reply as composer

    calls = []
    answers = iter((None, '{"reply":"明白，当前无法下载会话。你可以复制内容。"}'))

    def provider(*args, **kwargs):
        calls.append(kwargs["timeout"])
        return next(answers)

    monkeypatch.setattr(composer, "request_model", provider)
    monkeypatch.setattr(composer, "sleep", lambda _: None)
    result = composer.reply(composer.ReplyRequest(
        question="就是刚才的记录", mode="EXPORT_UNAVAILABLE"
    ))
    assert calls == [8.0, 8.0]
    assert result["model"] == "deepseek-flash" and "复制" in result["reply"]


def test_help_never_displays_fact_placeholders():
    from agent.conversation import reply as composer

    request = composer.ReplyRequest(question="你能帮我做什么", mode="HELP")
    assert composer._validated('{"reply":"[[F1]]"}', request) is None
    assert composer._validated('{"reply":"我可以帮你查账。"}', request) == "我可以帮你查账。"
