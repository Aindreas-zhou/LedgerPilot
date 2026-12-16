"""Opt-in SIM outage check (T38). Starts the project API even if an assertion fails."""

import time
from pathlib import Path
from subprocess import run

import httpx

from .test_integration import client, data, deliver, eventually, find, runs


def service(action):
    for role in (("worker","server") if action=="stop" else ("server","worker")):
        run(["bash","tools/service.sh",role,action],check=True)


def check_pause():
    with client("OPS") as ops, client("SIM") as sim, client("HQ-INV") as reader:
        assert data(ops.get("monitor/signals"))["health"]["status"] == "OBSERVED"
        assert (
            reader.post("sources/SIM/pause", json={"reason": "no grant"}).status_code
            == 403
        )
        assert (
            ops.post(
                "sources/SIM/pause", json={"reason": "test", "day": "2026-12-14"}
            ).status_code
            == 400
        )
        data(ops.post("sources/SIM/pause", json={"reason": "T38 暂停读取测试"}))
        try:
            sid = deliver(sim, "B0")
            time.sleep(6)
            assert not find(reader, sid)
        finally:
            data(ops.post("sources/SIM/enable", json={"reason": "T38 恢复日常读取"}))
        old = eventually(lambda: find(reader, sid))
        assert old["verdict"] == "PASS"
        print("pause, upstream delivery and recovery passed")
        return old["id"]


def check_restart(historical):
    secrets = dict(
        line.split("=", 1) for line in Path(".secrets/local").read_text().splitlines()
    )
    try:
        service("stop")
        with httpx.Client(trust_env=False) as source:
            res = source.post(
                "http://127.0.0.1:18744/simulate",
                headers={"X-Internal": secrets["LP_SIM_TOKEN"]},
                json={"scenario": "B0", "bizDay": "2026-12-14"},
            )
            res.raise_for_status()
            scope = res.json()["id"]
    finally:
        service("start")

    def ready():
        try:
            with httpx.Client(trust_env=False) as local:
                return local.get("http://127.0.0.1:18740/").is_success
        except httpx.TransportError:
            return False

    eventually(ready)
    with client("HQ-INV") as u:
        assert eventually(lambda: find(u, scope))["verdict"] == "PASS"
        time.sleep(6)
        assert sum(r["scopeId"] == scope for r in runs(u)) == 1
        assert data(u.get("reconciliation/runs/" + historical))["id"] == historical
        print(
            "independent upstream during API outage, exactly one publication and historical reads passed"
        )


if __name__ == "__main__":
    check_restart(check_pause())
