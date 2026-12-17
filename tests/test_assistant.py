"""5.7.1, T19, T22, T41. The test never sends a request to a real model."""

from uuid import uuid4

import pytest

from .test_integration import active_role, client, data, deliver, eventually, find


@pytest.fixture(scope="module")
def example():
    with client("SIM") as sim, client("HQ-INV") as u:
        sid = deliver(sim, "F1_PROOF")
        run = eventually(lambda: find(u, sid))
        yield u, run


def test_chat_authorization(example):
    u, r = example
    if data(u.get("agent/health"))["configured"]:
        pytest.skip("真实模型单独验证")
    chat = data(u.post("conversations", json={}))
    url = "conversations/" + chat["id"]

    def ask(text, key=None):
        return data(
            u.post(
                url + "/messages",
                json={"text": text, "runId": r["id"]},
                headers={"Idempotency-Key": key or str(uuid4())},
            )
        )

    try:
        tasks = lambda: [
            i for i in data(u.get("agent/tasks")) if i["run_id"] == r["id"]
        ]
        assert len(ask("有什么异常")["body"]["issues"]) == 2
        for q in (
            "不要调查 A",
            "调查 A 和 B 的原因",
            "调查重复",
            "如何调查 A 为什么重复",
            "查找重跑原因",
        ):
            assert "taskId" not in ask(q)["body"]
        assert not tasks()
        key = str(uuid4())
        answer = ask("调查 A 为什么重复", key)
        task = answer["body"]["taskId"]
        assert ask("调查 A 为什么重复", key)["id"] == answer["id"]
        assert len(tasks()) == 1
        route = "agent/tasks/" + task
        eventually(lambda: data(u.get(route))["state"] == "COMPLETED")
        steps = data(u.get(route))["steps"]
        assert len(steps) == len(set(x["tool"] for x in steps))
        assert data(u.get(route))["steps"] == steps
    finally:
        u.delete(url)


def test_chat_management(example):
    u, _ = example
    c = data(u.post("conversations", json={}))
    url = "conversations/" + c["id"]
    p = data(
        u.patch(
            url, json={"title": "核对记录", "favorite": True}, headers={"If-Match": "1"}
        )
    )
    assert p["body"]["favorite"] and p["title"] == "核对记录"
    assert (
        u.patch(url, json={"title": "x"}, headers={"If-Match": "1"}).status_code == 412
    )
    assert u.delete(url).is_success


def test_readonly_summary():
    with client("HQ-SUM" if active_role("HQ-SUM") else "AUTH") as u:
        for path in [
            "knowledge/versions",
            "monitor/signals",
            "agent/tasks",
            "assets",
            "sources/SIM/metadata",
        ]:
            assert u.get(path).status_code == 403
    with client("REVIEW") as u:
        assert len(data(u.get("sources/SIM/metadata"))) == 3


def test_cancel(example):
    u, r = example
    if data(u.get("agent/health"))["configured"]:
        pytest.skip("真实模型单独验证")
    intent = data(
        u.post(
            "investigation-intents",
            json={
                "runId": r["id"],
                "target": "R01|MISSING_RECEIVE|SZ|B",
                "question": "调查 B 遗漏",
            },
        )
    )
    t = data(u.post("investigations", json=intent))
    path = "agent/tasks/" + t["id"]
    cancelled = data(u.post(path + "/cancel", json={}))
    assert cancelled["state"] == "CANCELLED" and cancelled["result"] is None
    assert data(u.get(path))["steps"] == cancelled["steps"]
