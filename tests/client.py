from pathlib import Path

import httpx


def client(actor):
    values = dict(
        line.split("=", 1) for line in Path(".secrets/users").read_text().splitlines()
    )
    c = httpx.Client(
        base_url="http://127.0.0.1:18745/api/v1/", timeout=30, trust_env=False
    )
    r = c.post("session", json={"user": "U-" + actor, "password": values["U-" + actor]})
    r.raise_for_status()
    c.headers["X-CSRF-Token"] = r.json()["data"]["csrf"]
    return c


def deliver(c, scenario, parent=None):
    payload = {"scenario": scenario, "bizDay": "2026-12-14", "parentRef": parent}
    r = c.post("simulations", json=payload)
    r.raise_for_status()
    return r.json()["data"]["id"]
