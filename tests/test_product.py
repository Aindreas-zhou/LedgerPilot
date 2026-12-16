"""Cross-module SIM checks against live project services."""

import io
import zipfile
from uuid import uuid4

import pytest

from .client import deliver
from .test_integration import client, data, details, eventually, find


@pytest.fixture(scope="module")
def matrix():
    with client("SIM") as g, client("HQ-INV") as u:
        ids = {
            s: deliver(g, s)
            for s in [
                "VERIFY_BLOCK",
                "VERIFY_OK",
                "VERIFY_HINT",
                "PAIR_SWAP",
                "MISSING",
                "B0",
            ]
        }
        ids["OLD"] = data(
            g.post("simulations", json={"scenario": "ZERO_FEE", "bizDay": "2026-12-13"})
        )["id"]
        eventually(
            lambda: set(ids.values()) <= {s["id"] for s in data(g.get("simulations"))}
        )
        yield g, u, ids


def test_dual_source(matrix):
    g, u, ids = matrix
    for name in ["VERIFY_OK", "VERIFY_HINT"]:
        assert find(u, ids[name])["principal"] == "120000"
    assert not find(u, ids["VERIFY_BLOCK"])
    assert (
        next(s for s in data(g.get("simulations")) if s["id"] == ids["VERIFY_BLOCK"])[
            "state"
        ]
        == "BLOCKED_INPUT"
    )
    with client("OPS") as ops:
        assert any(
            ids["VERIFY_HINT"][:8] in n["message"]
            for n in data(ops.get("notifications"))
        )


def test_pair_swap(matrix):
    _, u, ids = matrix
    rows = details(u, find(u, ids["PAIR_SWAP"]))
    assert {f["root"] for f in rows if f["rule"] == "R09"} == {"C", "D"}


def test_alert_recovery(matrix):
    g, u, ids = matrix

    def active():
        return [
            x
            for x in data(u.get("monitor/signals"))["signals"]
            if x["scope_id"] == ids["MISSING"]
        ]

    assert len(active()) == 1
    deliver(g, "LATE", ids["MISSING"])
    eventually(lambda: find(u, ids["MISSING"]))
    assert not active()
    messages = [
        r for r in data(u.get("notifications")) if ids["MISSING"][:8] in r["message"]
    ]
    assert sum("解除" in x["message"] for x in messages) == 1


def test_numeric_comparison(matrix):
    _, u, ids = matrix
    query = {
        "snapshotId": find(u, ids["B0"])["id"],
        "org": "ALL",
        "metricCode": "FEE_NET",
        "period": "DAY",
    }

    def compare(**fields):
        return data(u.post("queries/comparison", json={**query, **fields}))

    assert "growth" not in compare()
    base = find(u, ids["OLD"])["id"]
    result = compare(baseId=base)
    assert result["base"] == "0" and result["delta"] == "200" and "growth" not in result
    assert compare(baseId=base, metricCode="OUT_PRINCIPAL")["growth"] == "0.00%"


def test_pdf_and_export(matrix):
    _, u, ids = matrix
    run = find(u, ids["B0"])["id"]
    req = data(u.post("reports", json={"runId": run, "title": "核对报告"}))
    path = "reports/" + req["id"] + "/pdf"
    pdf = u.get(path)
    assert pdf.status_code == 200 and pdf.content.startswith(b"%PDF")
    with client("SZ") as other:
        assert other.get(path).status_code == 404
    job = data(
        u.post(
            "exports", json={"runId": run, "objectCode": "SUMMARY", "format": "XLSX"}
        )
    )
    xlsx = u.get("exports/" + job["jobId"] + "/content")
    assert zipfile.is_zipfile(io.BytesIO(xlsx.content))


def test_follow_up(matrix):
    _, u, ids = matrix
    path = "conversations/" + data(u.post("conversations", json={}))["id"]

    def ask(q, case="B0"):
        return data(
            u.post(
                path + "/messages", json={"text": q, "runId": find(u, ids[case])["id"]}
            )
        )["body"]["answer"]

    assert "1200.00" in ask("用元显示转出本金")
    assert "· B ·" in ask("第二笔")
    assert "切换" in ask("第二笔", "OLD")
    assert u.delete(path).is_success


def test_compare_authorized_snapshot(matrix):
    _, u, ids = matrix
    upload = data(
        u.post(
            "assets",
            files={"file": ("a.csv", b"id,amount\nA,10000\nB,10001\nC,100000\nF,200")},
        )
    )
    req = {
        "left": upload["id"],
        "key": "id",
        "confirmed": True,
        "objectCode": "CORE",
        "snapshotId": find(u, ids["B0"])["id"],
    }
    assert u.post("file-analyses", json={**req, "confirmed": False}).status_code == 422
    result = data(u.post("file-analyses", json=req))
    assert result["count"] == 1 and result["items"][0]["key"] == "B"
    with client("SZ") as branch:
        assert branch.post("file-analyses", json=req).status_code == 404
    assert u.delete("assets/" + upload["id"]).is_success


def test_document_boundaries():
    with client("KB") as kb:
        doc = data(
            kb.post(
                "knowledge/extract",
                files={"file": ("rules.csv", "场景,制度\n收费,退费".encode())},
            )
        )
        assert "退费" in doc["content"]
        assert (
            kb.post(
                "assets", files={"file": ("rules.exe", b"not a document")}
            ).status_code
            == 415
        )
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, "w") as f:
            f.writestr("xl/vbaProject.bin", b"placeholder")
        assert (
            kb.post("assets", files={"file": ("bad.xlsx", buf.getvalue())}).status_code
            == 422
        )


def test_experience_authorization():
    token = uuid4().hex[:6]
    with client("SZ") as a, client("GZ") as other, client("KB-REVIEW") as reviewer:
        material = {
            "title": token,
            "content": "查验冲正或退费时核对编号",
            "scope": "SZ",
            "validFrom": "2026-09-01",
        }
        draft = data(a.post("experiences", json=material))
        path = "experiences/" + draft["id"] + "/review"

        def visible(u, day="2026-12-14"):
            return any(
                x["id"] == draft["id"]
                for x in data(
                    u.post("knowledge/search", json={"question": token, "asOf": day})
                )
            )

        assert not visible(a)
        body = {"decision": "PUBLISHED", "reason": "双人审核通过"}
        assert a.post(path, json=body, headers={"If-Match": "1"}).status_code == 403
        data(reviewer.post(path, json=body, headers={"If-Match": "1"}))
        eventually(lambda: visible(a))
        assert not visible(other) and not visible(a, "2026-08-01")
        data(
            reviewer.post(
                path,
                json={"decision": "REVOKED", "reason": "测试结束"},
                headers={"If-Match": "2"},
            )
        )
        assert not visible(a)
