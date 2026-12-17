"""Coverage for authorized filters, retired features and memory revisions."""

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


def test_retired_personal_features_are_not_registered():
    with client("SZ") as user:
        for path in ("reports", "schedules"):
            assert user.get(path).status_code == 404
            assert user.post(path, json={}).status_code == 404
        assert user.post("schedules/preview", json={}).status_code == 404


def test_today_matches_authorized_latest_monitor_versions():
    for role in ("HQ-INV", "SZ", "GZ"):
        with client(role) as user:
            today = data(user.get("monitor/business/today"))
            rows = data(user.get("monitor/business", params={"day": today["day"]}))
            assert today["org"] == ("ALL" if role == "HQ-INV" else role)
            if len(rows) < 100:
                assert sum(row["alerts"] for row in rows) == sum(
                    s["daytime"] + s["closing"] for s in today["systems"]
                )
    with client("AUTH") as user:
        assert user.get("monitor/business/today").status_code == 403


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
