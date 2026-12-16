"""Acceptance tests for the SIM read boundary, re-delivery and evidence loop."""

import json
from uuid import uuid4

import pytest

from .client import deliver
from .test_integration import client, data, details, eventually, find


@pytest.fixture(scope="module")
def simulation():
    with client("SIM") as generator, client("HQ-INV") as u:
        cases = "F1_LATE F1_RETRY SWAP DIRECTION SPLIT SPLIT_BAD SAME_DAY PARTIAL_REFUND FAILED_FEE ZERO_FEE BAD_BOOKING MISSING_HISTORY PENDING_POST STALE_POST DUP_ROW"
        ids = {s: deliver(generator, s) for s in cases.split()}

        def observed():
            return set(ids.values()) <= {
                s["id"] for s in data(generator.get("simulations"))
            }

        eventually(observed)
        yield generator, u, ids


@pytest.mark.parametrize(
    "case,verdict",
    [
        ("SWAP", "PASS"),
        ("SPLIT", "PASS"),
        ("SPLIT_BAD", "DIFFERENCE"),
        ("DIRECTION", "DIFFERENCE"),
        ("SAME_DAY", "PASS"),
        ("PARTIAL_REFUND", "DIFFERENCE"),
        ("FAILED_FEE", "PASS"),
        ("ZERO_FEE", "PASS"),
        ("BAD_BOOKING", "DIFFERENCE"),
        ("MISSING_HISTORY", "UNVERIFIABLE"),
        ("PENDING_POST", "PENDING"),
        ("STALE_POST", "UNVERIFIABLE"),
    ],
)
def test_event_matrix(simulation, case, verdict):
    _, u, ids = simulation
    r = find(u, ids[case])
    assert r and r["verdict"] == verdict, r
    if case == "DIRECTION":
        assert len([f for f in details(u, r) if f["code"] == "DIRECTION"]) == 2
    if case == "SAME_DAY":
        assert (
            data(
                u.post(
                    "queries",
                    json={"snapshotId": r["id"], "metricCode": "NET_PRINCIPAL"},
                )
            )["value"]
            == "20000"
        )
    if case == "SWAP":
        assert r["principal"] == "120000" and r["fee"] == "200"
    if case == "SPLIT_BAD":
        assert sum(x["code"] == "REF_AMOUNT" for x in details(u, r)) >= 3


def test_physical_identifier(simulation):
    g, u, ids = simulation
    assert not find(u, ids["DUP_ROW"])
    assert any(
        s["state"] == "BLOCKED_INPUT" and s["id"] == ids["DUP_ROW"]
        for s in data(g.get("simulations"))
    )


def test_idempotency_and_session():
    with client("SZ") as u:
        h = {"Idempotency-Key": str(uuid4())}
        first = data(u.post("conversations", json={}, headers=h))
        replay = u.post("conversations", json={}, headers=h)
        assert data(replay)["id"] == first["id"] and replay.json()["meta"]["replayed"]
        assert u.post("conversations", json={"other": 1}, headers=h).status_code == 409
        assert (
            u.post(
                "conversations", json={}, headers={"X-CSRF-Token": "wrong"}
            ).status_code
            == 403
        )
        assert u.delete("conversations/" + first["id"]).is_success


def investigate(u, r, target):
    req = {
        "runId": r["id"],
        "target": target,
        "question": "请调查这项接口接收差异的原因",
    }
    with client("GZ") as other:
        assert other.post("investigation-intents", json=req).status_code == 404
        intent = data(u.post("investigation-intents", json=req))
        assert other.post("investigations", json=intent).status_code == 404
        task = data(u.post("investigations", json=intent))
        assert data(u.post("investigations", json=intent))["id"] == task["id"]
        path = "agent/tasks/" + task["id"]
        assert other.get(path).status_code == 404
        assert other.get(path + "/events").status_code == 404

    def finished():
        result = data(u.get(path))
        return result if result["state"] not in ("CREATED", "RUNNING") else None

    done = eventually(finished)
    assert done["state"] in ("PARTIAL", "COMPLETED"), done
    events = u.get(path + "/events").text.splitlines()
    ids = [int(e.split(":")[1]) for e in events if e.startswith("id:")]
    assert ids == sorted(set(ids)) and len(ids) >= 4
    replay = u.get(path + "/events", headers={"Last-Event-ID": str(ids[-1])})
    assert "tool.completed" not in replay.text
    return done


def test_investigation(simulation):
    g, u, ids = simulation
    if data(u.get("agent/health"))["configured"]:
        pytest.skip("真实模型调用与离线回归分开运行")
    r = find(u, ids["F1_RETRY"])
    confirmed = investigate(u, r, "R02|DUP_RECEIVE|SZ|A")
    assert (
        confirmed["state"] == "COMPLETED"
        and confirmed["result"]["analysis"]["grade"] == "已证实"
    )
    missing = investigate(u, r, "R01|MISSING_RECEIVE|SZ|B")
    assert (
        missing["state"] == "PARTIAL"
        and missing["result"]["analysis"]["grade"] == "无法判断"
    )
    with client("SZ") as branch:
        personal = investigate(branch, r, "R02|DUP_RECEIVE|SZ|A")
        assert "search_operation_logs" not in personal["result"]["analysis"]["tools"]
        assert personal["state"] == "PARTIAL"
    assert not find(u, ids["F1_LATE"])
    deliver(g, "LATE", ids["F1_LATE"])
    old = eventually(lambda: find(u, ids["F1_LATE"]))
    result = investigate(u, old, "R01|MISSING_RECEIVE|SZ|B")
    assert result["state"] == "COMPLETED"
    deliver(g, "F2", ids["F1_LATE"])
    assert eventually(lambda: find(u, ids["F1_LATE"], 2))["verdict"] == "PASS"
    assert data(u.get("agent/tasks/" + result["id"]))["run_id"] == old["id"]


def test_model_allowlist(monkeypatch):
    import httpx

    from agent.common import gateway

    sent = []

    def mock_post(self, url, **kwargs):
        assert url == gateway.ENDPOINT
        sent.append(json.loads(kwargs["json"]["messages"][1]["content"]))
        return httpx.Response(
            200,
            request=httpx.Request("POST", url),
            json={"choices": [{"message": {"content": "trace_event"}}]},
        )

    monkeypatch.setattr(gateway, "key_value", lambda: "test")
    monkeypatch.setattr(httpx.Client, "post", mock_post)
    assert (
        gateway.decide(
            "模拟转账 人名 TEST 99988877",
            "TEST",
            ["trace_event"],
            ["private"],
            "sk-private 规范",
        )
        == "trace_event"
    )
    assert sent == [
        dict(
            question="转账",
            issue_category="OTHER",
            observations=[],
            policy="规范",
            allowed=["trace_event"],
        )
    ]
    with pytest.raises(ValueError):
        gateway.decide("模拟", "OTHER", ["unapproved"], [])
    assert len(sent) == 1
