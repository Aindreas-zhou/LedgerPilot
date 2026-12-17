"""SIM-R2 business day acceptance through the isolated simulator and authenticated API."""

from .test_integration import client, data, deliver, eventually


def read(u, scope, version=1):
    return data(u.get(f"monitor/business/{scope}/{version}"))


def wait_for(u, scope, version=1):
    eventually(
        lambda: any(
            x["id"] == scope and x["version"] == version
            for x in data(u.get("monitor/business"))
        )
    )
    return read(u, scope, version)


def test_dual_source_run_and_correction():
    with (
        client("SIM") as s,
        client("HQ-INV") as u,
        client("SZ") as branch,
        client("AUTH") as restricted,
    ):
        normal = wait_for(u, deliver(s, "DUAL_OK"))
        assert not normal["incidents"] and len(normal["frames"]) == 12
        trace = data(u.get("trace/event/SZ-X", params={"snapshotId": normal["run"]}))
        assert len(trace["entries"]) == 4 and len(trace["references"]) == 4
        assert (
            len(
                data(
                    u.post(
                        "queries",
                        json={"snapshotId": normal["run"], "objectCode": "LOAN"},
                    )
                )
            )
            == 6
        )
        run = data(u.get("reconciliation/runs/" + normal["run"]))
        assert run["verdict"] == "PASS" and run["fee"] == "0"
        assert (
            run["DISBURSE"] == "4000000"
            and run["REPAY"] == "240000"
            and run["INTEREST"] == "11600"
        )
        scope = deliver(s, "DUAL_MIX")
        mixed = wait_for(u, scope)
        issues = mixed["incidents"]
        assert {i["evidence"]["fault"]["code"] for i in issues} == {
            "PROCESS_FAILED",
            "DUP_SEND",
            "GL_DELAY",
            "POST_OVERDUE",
        }
        assert len(issues) == 4
        sz = read(branch, scope)
        assert len(sz["frames"]) == 6 and all(
            i["evidence"]["org"] == "SZ" for i in sz["incidents"]
        )
        gz = next(i for i in issues if i["evidence"]["org"] == "GZ")
        url = f"monitor/business/{scope}/1/{gz['id']}/ask"
        assert branch.post(url, json={"question": "为什么"}).status_code == 404
        assert restricted.get("monitor/business").status_code == 403
        assert (
            u.post(
                "simulations", json={"scenario": "DUAL_MIX", "bizDay": "2026-12-14"}
            ).status_code
            == 403
        )
        assert data(u.get("reconciliation/runs/" + mixed["run"]))["count"] == 1
        deliver(s, "DUAL_FIX", scope)
        fixed = wait_for(u, scope, 2)
        assert not fixed["incidents"]
        assert len(read(u, scope)["incidents"]) == 4
        after = data(u.get("reconciliation/runs/" + fixed["run"]))
        assert after["verdict"] == "PASS" and "CLEARED" in after["comparison"].values()
        assert (
            s.post(
                "simulations",
                json={
                    "scenario": "DUAL_FIX",
                    "bizDay": "2026-12-14",
                    "parentRef": scope,
                },
            ).status_code
            == 409
        )


def test_closing_gate_and_faults():
    cases = {
        "FAILURE": "PROCESS_FAILED",
        "REPEAT": "DUP_SEND",
        "UNSENT": "NO_SEND",
        "DELAY": "GL_DELAY",
        "REJECT": "GL_REJECT",
        "BATCH": "BATCH_FAILED",
        "MISSING": "MISSING_CLOSE",
        "UNBALANCED": "UNBALANCED",
        "RECEIPT": "GL_RECEIPT_MISSING",
        "POST": "POST_OVERDUE",
        "AMOUNT": "GL_AMOUNT",
    }
    with client("SIM") as s, client("HQ-INV") as u:
        ids = {case: deliver(s, "DUAL_" + case) for case in cases}
        for case, scope in ids.items():
            detail = wait_for(u, scope)
            assert cases[case] in {
                i["evidence"]["fault"]["code"] for i in detail["incidents"]
            }, case
            if case in ("BATCH", "MISSING"):
                assert not detail.get("run")
                deliver(s, "DUAL_FIX", scope)
                fixed = wait_for(u, scope, 2)
                assert fixed["run"] and not fixed["incidents"]
            else:
                run = data(u.get("reconciliation/runs/" + detail["run"]))
                assert run["verdict"] == (
                    "DIFFERENCE"
                    if case in ("UNBALANCED", "RECEIPT", "POST", "AMOUNT")
                    else "PASS"
                )
