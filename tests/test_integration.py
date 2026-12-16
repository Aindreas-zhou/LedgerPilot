"""`7: independent assertions, not derived from the Java evaluator."""

import time
from contextlib import closing
from uuid import uuid4

import pytest

from .client import client as open_client
from .client import deliver


def client(actor):
    return closing(open_client(actor))


@pytest.fixture(scope="module")
def sim():
    with client("SIM") as session:
        yield session


@pytest.fixture(scope="module")
def user():
    with client("HQ-INV") as session:
        yield session


def data(r):
    assert r.is_success, (r.status_code, r.text[:190])
    return r.json()["data"]


def eventually(fn):
    for _ in range(30):
        result = fn()
        if result:
            return result
        time.sleep(0.5)
    raise AssertionError("状态未按预期到达")


def runs(u):
    return data(u.get("reconciliation/runs"))


def details(u, r):
    return data(u.get("differences", params={"runId": r["id"]}))


def find(u, id, rev=1):
    return next(
        (r for r in runs(u) if r["scopeId"] == id and r["revision"] == rev), None
    )


@pytest.fixture(scope="module")
def samples(sim, user):
    names = "F1 MISSING DAMAGED OMISSION WRONG_ACCOUNT PEER UNBALANCED REF_DUP REF_TARGET NO_ANCHOR UNPOSTED REVERSAL NO_REFUND DUP_REVERSAL GL_AMOUNT B0"
    ids = {name: deliver(sim, name) for name in names.split()}
    expected = set(ids.values())
    eventually(lambda: expected <= {s["id"] for s in data(sim.get("simulations"))})
    return ids


def test_normal(user, samples):
    r = find(user, samples["B0"])
    assert r["verdict"] == "PASS"
    assert [r[k] for k in ("principal", "incoming", "fee")] == [
        "120000",
        "120000",
        "200",
    ]
    for obj, n in [("CORE", 4), ("ACC", 10), ("GL", 6), ("RECEIVE", 4)]:
        rows = data(
            user.post("queries", json={"snapshotId": r["id"], "objectCode": obj})
        )
        assert len(rows) == n
        if obj == "GL":
            for side in ("D", "C"):
                assert (
                    sum(x["fen"] for x in rows if x["bucket"]["side"] == side) == 220200
                )


@pytest.mark.parametrize(
    "name,rule",
    [
        ("OMISSION", "R01"),
        ("WRONG_ACCOUNT", "R05"),
        ("PEER", "R09"),
        ("UNBALANCED", "R07"),
        ("REF_DUP", "R12"),
        ("REF_TARGET", "R12"),
        ("GL_AMOUNT", "R11"),
        ("NO_REFUND", "R10"),
        ("DUP_REVERSAL", "R10"),
        ("UNPOSTED", "R13"),
    ],
)
def test_rules(user, samples, name, rule):
    r = find(user, samples[name])
    assert any(i["rule"] == rule for i in details(user, r))


def test_unverified(user, samples):
    assert find(user, samples["NO_ANCHOR"])["verdict"] == "UNVERIFIABLE"


def test_reversal(user, samples):
    r = find(user, samples["REVERSAL"])
    assert r["verdict"] == "PASS" and r["fee"] == "-200"
    assert (
        data(
            user.post(
                "queries", json={"snapshotId": r["id"], "metricCode": "NET_PRINCIPAL"}
            )
        )["value"]
        == "-100000"
    )


def test_gate(sim, user, samples):
    states = {s["id"]: s["state"] for s in data(sim.get("simulations"))}
    assert states[samples["MISSING"]] == "WAITING_DATA"
    assert states[samples["DAMAGED"]] == "BLOCKED_INPUT"
    assert not find(user, samples["MISSING"]) and not find(user, samples["DAMAGED"])
    deliver(sim, "LATE", samples["MISSING"])
    assert eventually(lambda: find(user, samples["MISSING"]))["verdict"] == "PASS"


def test_revision(sim, user, samples):
    sid = samples["F1"]
    old = find(user, sid)
    assert old["affectedCount"] == 2 and old["affectedFen"] == "20000"
    assert {(x["code"], x["root"]) for x in details(user, old)} == {
        ("DUP_RECEIVE", "A"),
        ("MISSING_RECEIVE", "B"),
    }
    deliver(sim, "WAIT_GL", sid)
    eventually(lambda: find(user, sid)["state"] == "WAITING_DEPENDENCY")
    assert not find(user, sid, 2)
    deliver(sim, "LATE_GL", sid)
    new = eventually(lambda: find(user, sid, 2))
    assert new["verdict"] == "PASS" and list(new["comparison"].values()) == [
        "CLEARED",
        "CLEARED",
    ]
    assert len(details(user, old)) == 2


def test_permissions(user, samples):
    r = find(user, samples["B0"])["id"]
    for u in ("HQ-INV", "HQ-SUM", "SIM", "OPS", "SOURCE", "SZ"):
        with client(u) as c:
            assert c.post("reconciliation/runs", json={}).status_code in (404, 405)
    with client("HQ-SUM") as c:
        assert c.get("differences", params={"runId": r}).status_code == 403
        assert (
            c.post(
                "exports", json={"runId": r, "objectCode": "GL", "format": "CSV"}
            ).status_code
            == 403
        )
    with client("SZ") as c:
        assert (
            c.post(
                "queries", json={"snapshotId": r, "org": "GZ", "objectCode": "CORE"}
            ).status_code
            == 403
        )
        rows = data(c.post("queries", json={"snapshotId": r, "objectCode": "GL"}))
        assert len(rows) == 4 and all(x["bucket"]["org"] == "SZ" for x in rows)
        assert c.get("trace/line/GZ-1", params={"snapshotId": r}).status_code == 404
        offer = data(
            c.post("exports", json={"runId": r, "objectCode": "GL", "format": "CSV"})
        )
        url = "exports/" + offer["jobId"] + "/content"
        assert "SZ" in c.get(url).text and user.get(url).status_code == 404


def test_trace(user, samples):
    r = find(user, samples["B0"])["id"]
    trace = data(user.get("trace/event/C", params={"snapshotId": r}))
    assert len(trace["entries"]) == len(trace["lines"]) == 4
    assert (
        len(data(user.get("trace/line/SZ-1", params={"snapshotId": r}))["events"]) == 4
    )


def test_files(user):
    ids = []
    for lines in ("a,1\na,1\nb,2\nc,3", "a,1\na,1\nb,3\nd,4"):
        f = data(
            user.post(
                "assets",
                files={"file": ("data.csv", ("key,amount\n" + lines).encode())},
            )
        )
        ids.append(f["id"])
    r = data(
        user.post(
            "file-analyses",
            json={"left": ids[0], "right": ids[1], "key": "key", "confirmed": True},
        )
    )
    assert r["count"] == 4
    assert {x["outcome"] for x in r["items"]} == {
        "ONLY_LEFT",
        "ONLY_RIGHT",
        "DUPLICATE",
        "DIFFERENT",
    }
    for id in ids:
        assert user.delete("assets/" + id).is_success
        assert user.get("assets/" + id).status_code == 404


def test_tasks(user, samples):
    p = {
        "type": "CHECK",
        "title": "核对检查",
        "time": "08:30",
        "recurrence": "DAILY",
        "scopeId": samples["B0"],
    }
    assert (
        user.post("schedules/preview", json={**p, "type": "INVESTIGATE"}).status_code
        == 422
    )
    preview = data(user.post("schedules/preview", json=p))
    confirm = {k: preview[k] for k in ("previewId", "digest")}
    created = data(user.post("schedules", json=confirm))
    assert user.post("schedules", json=confirm).status_code == 409
    url = "schedules/" + created["id"]
    assert (
        user.patch(
            url, json={"action": "PAUSE"}, headers={"If-Match": "11"}
        ).status_code
        == 412
    )
    assert (
        data(user.patch(url, json={"action": "CANCEL"}, headers={"If-Match": "1"}))[
            "state"
        ]
        == "CANCELLED"
    )


def test_memory_and_chat(user, samples):
    c = data(user.post("conversations", json={}))
    url = f"conversations/{c['id']}"
    run = find(user, samples["B0"])

    def ask(text):
        return data(
            user.post(url + "/messages", json={"text": text, "runId": run["id"]})
        )["body"]["answer"]

    clarification = data(user.post(url + "/messages", json={"text":"交易金额"}))["body"]
    assert clarification["replyMode"] == "CLARIFY"
    assert "runId" not in clarification
    assert "1200.00" in ask("用元显示转出本金")
    m = data(user.post("memories", json={"title": "测试偏好", "content": "简短回答"}))
    assert m["state"] == "PENDING"
    mid = "memories/" + m["id"]
    assert (
        data(user.post(mid + "/confirm", json={}, headers={"If-Match": "1"}))["state"]
        == "ACTIVE"
    )
    with client("GZ") as other:
        assert other.delete(mid).status_code == 404
        assert other.get(url).status_code == 404
    assert user.delete(mid).is_success
    assert user.delete(url).is_success


def test_knowledge():
    k = str(uuid4())[:6]
    with (
        client("KB") as author,
        client("KB-REVIEW") as reviewer,
        client("SZ") as sz,
        client("GZ") as gz,
    ):
        draft = {
            "title": k,
            "content": "来源引用检查 " + k,
            "scope": "SZ",
            "validFrom": "2026-01-01",
        }
        doc = data(author.post("knowledge/versions", json=draft))
        path = "knowledge/versions/" + doc["id"] + "/review"

        def visible(person):
            return doc["id"] in [
                x["id"]
                for x in data(person.post("knowledge/search", json={"question": k}))
            ]

        assert not visible(sz)
        approval = {"decision": "PUBLISHED", "reason": "模拟审核"}
        assert (
            author.post(path, json=approval, headers={"If-Match": "1"}).status_code
            == 403
        )
        data(reviewer.post(path, json=approval, headers={"If-Match": "1"}))
        eventually(lambda: visible(sz))
        assert not visible(gz)
        data(
            reviewer.post(
                path,
                json={"decision": "REVOKED", "reason": "测试结束"},
                headers={"If-Match": "2"},
            )
        )
        assert not visible(sz)


def test_query_without_new_tables():
    with (
        client("DATA") as manager,
        client("REVIEW") as reviewer,
        client("SIM") as sim,
        client("SZ") as sz,
    ):
        d = {
            "systemCode": "LOAN",
            "objectCode": "RECEIVABLE",
            "title": "模拟应收利息",
            "fields": ["day", "org", "no", "interestFen"],
            "grain": ["no"],
            "metric": "interestFen",
        }
        draft = data(manager.post("configs", json=d))
        id = draft["id"]
        data(
            reviewer.post(
                f"configs/{id}/review",
                json={"decision": "PUBLISHED", "reason": "样例已核验"},
                headers={"If-Match": "1"},
            )
        )
        base = {"org": "SZ", "day": "2026-12-14"}
        data(
            sim.post(
                "simulations/objects/" + id,
                json={
                    **base,
                    "rows": [
                        {**base, "no": str(n), "interestFen": str(n)}
                        for n in [125, 375]
                    ],
                },
            )
        )
        result = data(sz.get(f"catalog/objects/{id}/metrics?org=SZ"))
        assert result[0]["fen"] == 500 and result[0]["reconciliation"] == "未配置"
