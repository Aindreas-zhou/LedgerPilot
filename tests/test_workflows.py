"""Coverage for authorized filters, scheduling and memory revisions."""

from uuid import uuid4

from .test_integration import client, data, deliver, eventually, find


def test_filters_and_export():
    with client("SIM") as gen, client("SZ") as user, client("GZ") as other:
        sid = deliver(gen, "B0")
        run = eventually(lambda: find(user, sid))
        assert [l["status"] for l in run["layers"]] == ["PASS"] * 4
        criteria = {
            "org": "SZ",
            "objectCode": "ACC",
            "filter": {
                "account": "DUE",
                "side": "C",
                "minFen": 100000,
                "maxFen": 100000,
            },
        }
        rows = data(user.post("queries", json={"snapshotId": run["id"], **criteria}))
        assert [row["id"] for row in rows] == ["C-X2"]
        assert (
            other.post(
                "queries", json={"snapshotId": run["id"], **criteria}
            ).status_code
            == 403
        )
        criteria_id = data(
            user.post("queries/favorites", json={"title": "往来贷方", **criteria})
        )["id"]
        assert criteria_id not in {
            r["id"] for r in data(other.get("queries/favorites"))
        }
        assert user.delete("queries/favorites/" + criteria_id).is_success
        job = data(
            user.post("exports", json={"runId": run["id"], "format": "CSV", **criteria})
        )
        content = user.get("exports/" + job["jobId"] + "/content").text
        assert "C-X2" in content and "C-X3" not in content and "A-T1" not in content
        assert (
            user.post(
                "exports",
                json={"runId": run["id"], "format": "CSV", **criteria, "org": "GZ"},
            ).status_code
            == 403
        )


def test_scheduled_text_needs_confirmation():
    with client("SZ") as user:
        scope = data(user.get("reconciliation/runs"))[0]["scopeId"]
        before = data(user.get("schedules"))

        def preview(text):
            return user.post(
                "schedules/preview", json={"scopeId": scope, "cronOrText": text}
            )

        p = data(preview("每个业务日 08:30 查询转出本金"))
        assert p["summary"]["plan"]["type"] == "QUERY"
        assert p["summary"]["plan"]["recurrence"] == "BUSINESS_DAY"
        for text in ("每天 08:30 调查异常", "每天 08:30 重跑", "每天 08:30 导出明细"):
            assert preview(text).status_code == 422
        assert data(user.get("schedules")) == before


def test_memory_revision():
    with client("SZ") as u, client("GZ") as other:
        m = {"title": "核查方法" + uuid4().hex[:5], "content": "查看来源版本"}
        item = data(u.post("memories", json=m))
        path = "memories/" + item["id"]
        assert other.get(path).status_code == 404
        assert "expires_at" in data(u.get(path))["retention"]
        data(u.post(path + "/confirm", json={}, headers={"If-Match": "1"}))
        change = {**m, "content": "只读核查交付版本"}
        assert (
            data(u.patch(path, json=change, headers={"If-Match": "2"}))["state"]
            == "PENDING"
        )
        assert (
            u.post(path + "/confirm", json={}, headers={"If-Match": "2"}).status_code
            == 412
        )
        assert u.delete(path).is_success
        assert u.get(path).status_code == 404
