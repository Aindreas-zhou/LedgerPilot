"""SIM-R2. Source ledgers seal their own journals before GL acknowledges them."""

from datetime import date
from uuid import UUID, uuid4

from fastapi import HTTPException
from psycopg.types.json import Jsonb
from pydantic import BaseModel, ConfigDict, Field

SCENARIOS = {
    "DUAL_OK",
    "DUAL_FAILURE",
    "DUAL_UNSENT",
    "DUAL_REPEAT",
    "DUAL_DELAY",
    "DUAL_REJECT",
    "DUAL_BATCH",
    "DUAL_MISSING",
    "DUAL_UNBALANCED",
    "DUAL_RECEIPT",
    "DUAL_POST",
    "DUAL_AMOUNT",
    "DUAL_MIX",
    "DUAL_FIX",
}
ORGS = ("SZ", "GZ")
# Role, debit account, credit account. Amounts in integer fen.
ACCOUNTS = {
    "TRANSFER": ("T", "DEP", "DEP"),
    "CHARGE": ("F", "DEP", "FEE"),
    "REVERSAL": ("T", "DEP", "DEP"),
    "REFUND": ("F", "FEE", "DEP"),
    "DISBURSE": ("L", "LOAN", "DEP"),
    "REPAY": ("L", "DEP", "LOAN"),
    "INTEREST": ("L", "DEP", "INTEREST"),
}


def events(day, org, system):
    if system == "LOAN":
        rows = [
            ("L1", "DISBURSE", 2000000),
            ("L2", "REPAY", 120000),
            ("L3", "INTEREST", 5800),
        ]
    else:
        rows = [
            ("T1", "TRANSFER", 120000),
            ("T2", "TRANSFER", 80000),
            ("F", "CHARGE", 200),
            ("R", "REVERSAL", 80000),
            ("RF", "REFUND", 200),
        ]
    if system == "CORE" and org == "SZ":
        rows.append(("X", "TRANSFER", 60000))
    for key, kind, amount in rows:
        event = {
            "id": org + "-" + key,
            "day": str(day),
            "from": org,
            "to": org,
            "kind": kind,
            "state": "SUCCESS",
            "amount": amount,
            "feeExpected": 200 if key == "T2" else 0,
        }
        if key == "X":
            event.update(to="GZ", pair="P-SZ-GZ")
        if key in ("F", "RF"):
            event["parent"] = org + ("-T2" if key == "F" else "-R")
        if key in ("R", "RF"):
            event["original"] = org + ("-T2" if key == "R" else "-F")
        yield event


def legs(event):
    if event["from"] != event["to"]:
        # Two independently balanced branch pairs tied to the same interbranch reference.
        for role, org, account, side, peer in [
            ("X1", "SZ", "DEP", "D", None),
            ("X2", "SZ", "DUE", "C", "GZ"),
            ("X3", "GZ", "DUE", "D", "SZ"),
            ("X4", "GZ", "DEP", "C", None),
        ]:
            yield {
                "id": event["id"] + "-" + role,
                "receiveId": "G-" + event["id"],
                "role": role,
                "pair": event["pair"],
                "fen": event["amount"],
                "bucket": {
                    "org": org,
                    "day": event["day"],
                    "account": account,
                    "side": side,
                    "peer": peer,
                },
            }
        return
    prefix, debit, credit = ACCOUNTS[event["kind"]]
    reversed_leg = event["kind"] in ("REVERSAL", "REFUND")
    for n, account in enumerate((debit, credit), 1):
        role = prefix + str(3 - n if reversed_leg else n)
        yield {
            "id": event["id"] + "-" + role,
            "receiveId": "G-" + event["id"],
            "role": role,
            "fen": event["amount"],
            "bucket": {
                "org": event["from"],
                "day": event["day"],
                "account": account,
                "side": "D" if n == 1 else "C",
            },
        }


def active(case, fault):
    return case == "DUAL_" + fault or (
        case == "DUAL_MIX" and fault in ("DELAY", "REPEAT", "POST", "FAILURE")
    )


def dispatch(src, gl, event, case, seq):
    key = event["id"]
    if key == "GZ-T1" and active(case, "FAILURE"):
        event["state"] = "FAILED"
        src["logs"].append(
            {"id": "ERR-" + key, "event": key, "at": 36000, "code": "BALANCE_LIMIT"}
        )
        return
    entries = list(legs(event))
    if key == "SZ-L2" and active(case, "UNBALANCED"):
        entries[1]["fen"] -= 1
    src["entries"].extend(entries)
    when = 36000 + seq * 60
    if key == "SZ-L1" and active(case, "UNSENT"):
        src["logs"].append(
            {"id": "ERR-" + key, "event": key, "at": when, "code": "OUTBOX_PENDING"}
        )
        when = 57600  # late replay, outside the 15:00 observation
    src["sends"].append(
        {"id": "S-" + key, "event": key, "at": when, "count": len(entries)}
    )
    if key == "SZ-T1" and active(case, "REPEAT"):
        src["sends"].append(
            {"id": "S2-" + key, "event": key, "at": when + 20, "count": len(entries)}
        )
        gl["logs"].append(
            {
                "id": "D-" + key,
                "event": key,
                "at": when + 22,
                "code": "DUPLICATE_SUPPRESSED",
            }
        )
    receipt = "G-" + key
    received = when + 3
    if key == "SZ-L1" and active(case, "DELAY"):
        received = when + 480
    if key == "GZ-L3" and active(case, "REJECT"):
        gl["acks"].append(
            {
                "id": "REJ-" + key,
                "event": key,
                "at": when + 2,
                "status": "REJECTED",
                "code": "ACCOUNT_MAPPING_MISSING",
            }
        )
        received = 57660
    missing = key == "SZ-L3" and active(case, "RECEIPT")
    if not missing:
        gl["acks"].append(
            {
                "id": receipt,
                "event": key,
                "at": received,
                "status": "ACCEPTED",
                "code": "OK",
            }
        )
        gl["receives"].append(
            {"id": receipt, "eventId": key, "org": event["from"], "status": "ACCEPTED"}
        )
    for leg in entries:
        token = "J-" + leg["id"]
        ref = {
            "id": "E-" + leg["id"],
            "entryId": leg["id"],
            "number": 1,
            "target": token,
            "fen": leg["fen"],
        }
        src["expected"].append(ref)
        if missing:
            continue
        gl["actual"].append({**ref, "id": "A-" + leg["id"]})
        amount = leg["fen"] + (1 if key == "GZ-L1" and active(case, "AMOUNT") else 0)
        status = "IMPORTED" if key == "GZ-L2" and active(case, "POST") else "POSTED"
        gl["lines"].append(
            {
                "id": "V-" + leg["id"],
                "journal": "V-" + key,
                "token": token,
                "bucket": leg["bucket"],
                "fen": amount,
                "status": status,
            }
        )


def build(day, case):
    # Dispatch is owned by the originating bank; the receiving branch owns its two entries.
    transfer = {}
    for org in ORGS:
        gl = {k: [] for k in ("lines", "actual", "receives", "acks", "logs", "close")}
        for system in ("CORE", "LOAN"):
            src = {
                k: []
                for k in ("events", "entries", "expected", "sends", "logs", "close")
            }
            for seq, event in enumerate(events(day, org, system)):
                src["events"].append(event)
                dispatch(src, gl, event, case, seq)
            if system == "CORE":
                for collection, name in [
                    (src, "entries"),
                    (src, "expected"),
                    (gl, "lines"),
                    (gl, "actual"),
                ]:
                    if org == "SZ":
                        transfer[name] = [
                            r
                            for r in collection[name]
                            if r["id"].endswith(("-X3", "-X4"))
                        ]
                        collection[name] = [
                            r for r in collection[name] if r not in transfer[name]
                        ]
                    else:
                        collection[name].extend(transfer[name])
            missing = system == "LOAN" and org == "GZ" and active(case, "MISSING")
            failed = system == "CORE" and org == "SZ" and active(case, "BATCH")
            if not missing:
                src["close"].append(
                    {
                        "id": system + "-" + org,
                        "at": 87000,
                        "status": "FAILED" if failed else "DONE",
                        "count": len(src["entries"]),
                        "code": "CHECKPOINT_TIMEOUT" if failed else "OK",
                    }
                )
            yield system, org, src
        gl["close"].append(
            {
                "id": "GL-" + org,
                "at": 88200,
                "status": "DONE",
                "count": len(gl["lines"]),
                "code": "OK",
            }
        )
        yield "GL", org, gl


def publish(conn, req):
    scope = req.parentRef or uuid4()
    fix = req.scenario == "DUAL_FIX"
    if bool(req.parentRef) != fix:
        raise HTTPException(422, "更正交付必须引用原演练")
    if fix:
        previous = conn.execute(
            "select packet from sealed_packet where scope=%s and revision=1 and system_code='LOAN' limit 1",
            (scope,),
        ).fetchone()
        if (
            not previous
            or previous[0]["day"] != str(req.bizDay)
            or previous[0]["scenario"].startswith("DUAL_XLSX_")
        ):
            raise HTTPException(409, "业务日或演练不匹配")
    revision = 2 if fix else 1
    return seal(conn, req, scope, revision, build(req.bizDay, req.scenario))


class Workbook(BaseModel):
    model_config = ConfigDict(extra="forbid")
    bizDay: date
    scenario: str
    parentRef: UUID | None
    version: int = Field(ge=0)
    packets: dict[str, dict[str, list[dict]]]


def upload(conn, req: Workbook):
    # Serialize compare-and-append at the source, not just the browser's version picker.
    expected = {f"{sys}/{org}" for sys in ("CORE", "LOAN", "GL") for org in ORGS}
    if (
        set(req.packets) != expected
        or not req.scenario.startswith("DUAL_XLSX_")
        or req.scenario.replace("DUAL_XLSX_", "DUAL_", 1)
        not in SCENARIOS - {"DUAL_FIX"}
        or bool(req.parentRef) != bool(req.version)
    ):
        raise HTTPException(422, "演练数据不完整")
    scope = req.parentRef or uuid4()
    conn.execute("select pg_advisory_xact_lock(18743)")
    if req.parentRef:
        prior = conn.execute(
            "select packet from sealed_packet where scope=%s order by revision desc limit 6",
            (scope,),
        ).fetchall()
        if len(prior) != 6 or any(
            p["revision"] != req.version
            or p["day"] != str(req.bizDay)
            or not p["scenario"].startswith("DUAL_XLSX_")
            for (p,) in prior
        ):
            raise HTTPException(409, "更正版本已过期")
        if all(
            p["rows"] == req.packets[p["system"] + "/" + p["org"]] for (p,) in prior
        ):
            raise HTTPException(409, "与前版没有差异")
    rows = ((*key.split("/"), values) for key, values in req.packets.items())
    return seal(conn, req, scope, req.version + 1, rows)


def seal(conn, req, scope, revision, packets):
    for system, org, rows in packets:
        packet = {
            "scope": str(scope),
            "day": str(req.bizDay),
            "scenario": req.scenario,
            "system": system,
            "org": org,
            "revision": revision,
            "depends": revision,
            "rows": rows,
            "count": sum(map(len, rows.values())),
            "complete": True,
        }
        conn.execute(
            "insert into sealed_packet values(%s,%s,%s,%s,%s)",
            (scope, revision, system, org, Jsonb(packet)),
        )
    conn.execute("select pg_advisory_xact_lock(18743)")
    conn.execute("insert into sealed_change(scope) values(%s)", (scope,))
    return {
        "id": str(scope),
        "revision": revision,
        "state": "DELIVERED",
        "scenario": req.scenario,
    }
