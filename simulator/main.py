"""Isolated upstream publisher (`5.15). No connection to the platform database."""

import csv
import hashlib
import json
import os
import secrets
from copy import deepcopy
from datetime import date
from pathlib import Path
from uuid import UUID, uuid4

import psycopg
from fastapi import FastAPI, Header, HTTPException
from psycopg.types.json import Jsonb
from pydantic import BaseModel, ConfigDict

from . import business
from .scenarios import SCENARIOS, build

app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)
INBOX = Path(".runtime/inbox")


class Scenario(BaseModel):
    model_config = ConfigDict(extra="forbid")
    scenario: str
    bizDay: date = date(2026, 12, 14)
    parentRef: UUID | None = None


def deliver_file(folder, packet, rows, broken):
    folder.mkdir(parents=True, exist_ok=True)
    name = (
        packet["org"]
        if packet["system"] == "ACC"
        else packet["system"] + "-" + packet["org"]
    )
    file = folder / (name + ".csv")
    with file.open("x", encoding="utf8", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(["object", "key", "record"])
        for name, items in rows.items():
            for item in items:
                writer.writerow(
                    [name, item["id"], json.dumps(item, separators=(",", ":"))]
                )
    packet["digest"] = hashlib.sha256(file.read_bytes()).hexdigest()
    if broken:
        packet["count"] += 1
    ready = file.with_suffix(".pending")
    ready.write_text(json.dumps(packet), encoding="utf8")
    ready.rename(file.with_suffix(".json"))


def publish(conn, req):
    mode = req.scenario
    scope = req.parentRef or uuid4()
    if mode in {"F2", "LATE", "WAIT_GL", "LATE_GL"}:
        if not req.parentRef:
            raise HTTPException(422, "需要前版引用")
        previous = conn.execute(
            "select packet from sealed_packet where scope=%s and system_code='CORE' limit 1",
            (scope,),
        ).fetchone()
        family = ["F1", "F1_PROOF", "F1_RETRY", "F1_LATE"]
        allowed = {
            "F2": [*family, "DAMAGED"],
            "WAIT_GL": family,
            "LATE_GL": family,
            "LATE": ["MISSING", "F1_LATE"],
        }
        if (
            not previous
            or previous[0]["scenario"] not in allowed[mode]
            or previous[0]["day"] != str(req.bizDay)
        ):
            raise HTTPException(409, "前版业务日或场景不匹配")
    elif req.parentRef:
        raise HTTPException(422, "此场景需要新演练域")
    rev = 2 if mode in {"F2", "WAIT_GL", "LATE_GL"} else 1
    template = previous[0]["scenario"] if mode == "LATE" else mode
    for system, org, rows in build(req.bizDay, template):
        if mode in {"MISSING", "F1_LATE"} and system == "GL" and org == "GZ":
            continue
        if mode == "LATE" and (system != "GL" or org != "GZ"):
            continue
        if rev == 2 and (
            system == "CORE"
            or (mode == "WAIT_GL" and system == "GL")
            or (mode == "LATE_GL" and system != "GL")
        ):
            continue
        packet = dict(
            day=str(req.bizDay),
            scenario=mode,
            scope=str(scope),
            system=system,
            org=org,
            revision=rev,
            depends=rev if system == "GL" else 1,
            count=sum(map(len, rows.values())),
            complete=True,
        )
        if system == "CORE":
            packet["conditions"] = dict(
                independentProof=mode != "NO_ANCHOR",
                historyCovered=mode != "MISSING_HISTORY",
                pastDeadline=mode != "PENDING_POST",
                fresh=mode != "STALE_POST",
            )
        if mode.startswith("VERIFY_") and system == "CORE" and org == "SZ":
            packet["conditions"]["verification"] = (
                "OPTIONAL" if mode == "VERIFY_HINT" else "REQUIRED"
            )
            duplicate = deepcopy(rows)
            if mode != "VERIFY_OK":
                duplicate["events"][0]["amount"] += 1
            deliver_file(
                INBOX / str(scope) / str(rev), deepcopy(packet), duplicate, False
            )
        if (system == "ACC") != (mode == "SWAP"):
            deliver_file(
                INBOX / str(scope) / str(rev),
                packet,
                rows,
                mode == "DAMAGED" and org == "SZ",
            )
        else:
            packet["rows"] = rows
            conn.execute(
                "insert into sealed_packet values(%s,%s,%s,%s,%s)",
                (scope, rev, system, org, Jsonb(packet)),
            )
    # 5.1.3. Order the SIM announcements by commit, including file-only corrections.
    # The advisory lock is confined to the simulator and never held by platform readers.
    conn.execute("select pg_advisory_xact_lock(18743)")
    conn.execute("insert into sealed_change(scope) values(%s)", (scope,))
    return dict(id=str(scope), revision=rev, state="DELIVERED", scenario=mode)


@app.post("/simulate")
def simulate(req: Scenario, x_internal: str = Header()):
    if req.scenario not in SCENARIOS | business.SCENARIOS:
        raise HTTPException(422, "未知演练场景")
    return submit(req, x_internal)


@app.post("/workbook")
def workbook(req: business.Workbook, x_internal: str = Header()):
    return submit(req, x_internal)


def submit(req, x_internal):
    if not secrets.compare_digest(os.environ["LP_SIM_TOKEN"], x_internal):
        raise HTTPException(403)
    try:
        with psycopg.connect(
            host="127.0.0.1",
            port=18743,
            user="lp_writer",
            dbname="sim_source",
            password=os.environ["LP_WRITER"],
        ) as conn:
            if isinstance(req, business.Workbook):
                return business.upload(conn, req)
            if req.scenario in business.SCENARIOS:
                return business.publish(conn, req)
            return publish(conn, req)
    except (FileExistsError, psycopg.errors.UniqueViolation):
        raise HTTPException(409, "该版本已生成") from None
