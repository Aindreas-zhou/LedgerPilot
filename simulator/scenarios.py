"""Independent test source fixtures. No dependency on Java's accounting evaluator."""

from collections import defaultdict
from datetime import date, timedelta

SCENARIOS = {
    "B0",
    "F1",
    "F2",
    "MISSING",
    "DAMAGED",
    "LATE",
    "OMISSION",
    "WRONG_ACCOUNT",
    "PEER",
    "UNBALANCED",
    "REF_DUP",
    "REF_TARGET",
    "NO_ANCHOR",
    "UNPOSTED",
    "REVERSAL",
    "NO_REFUND",
    "WAIT_GL",
    "LATE_GL",
    "GL_AMOUNT",
    "DUP_REVERSAL",
    "F1_LATE",
    "F1_PROOF",
    "F1_RETRY",
    "SWAP",
    "DIRECTION",
    "SPLIT",
    "SPLIT_BAD",
    "PARTIAL_REFUND",
    "SAME_DAY",
    "FAILED_FEE",
    "ZERO_FEE",
    "BAD_BOOKING",
    "MISSING_HISTORY",
    "PENDING_POST",
    "STALE_POST",
    "DUP_ROW",
    "VERIFY_OK",
    "VERIFY_BLOCK",
    "VERIFY_HINT",
    "PAIR_SWAP",
}


def event(key, kind, day, amount, *, to="SZ", parent=None, original=None, fee=0):
    return dict(
        id=key,
        kind=kind,
        original=original,
        parent=parent,
        day=str(day),
        to=to,
        pair="P-C" if to == "GZ" else None,
        amount=amount,
        feeExpected=fee,
        state="SUCCESS",
        **{"from": "SZ"},
    )


def transactions(day, case):
    reverse = case in {
        "REVERSAL",
        "NO_REFUND",
        "DUP_REVERSAL",
        "PARTIAL_REFUND",
        "SAME_DAY",
        "MISSING_HISTORY",
    }
    origin = day - timedelta(days=1) if reverse and case != "SAME_DAY" else day
    events = [
        event("A", "TRANSFER", origin, 10000),
        event("B", "TRANSFER", origin, 10000),
        event("C", "TRANSFER", origin, 100000, to="GZ", fee=200),
        event("F", "CHARGE", origin, 200, parent="C"),
    ]
    if reverse:
        events.append(event("RC", "REVERSAL", day, 100000, to="GZ", original="C"))
        if case != "NO_REFUND":
            events.append(event("RF", "REFUND", day, 200, parent="RC", original="F"))
        if case == "DUP_REVERSAL":
            events.append(event("RC2", "REVERSAL", day, 100000, to="GZ", original="C"))
    if case == "PARTIAL_REFUND":
        events[-1]["amount"] = 100
    if case == "MISSING_HISTORY":
        events = [e for e in events if e["day"] == str(day)]
    if case == "FAILED_FEE":
        events[3]["state"] = "FAILED"
    if case == "ZERO_FEE":
        events.pop()
        events[2]["feeExpected"] = 0
    if case == "BAD_BOOKING":
        events[0]["state"] = "FAILED"
    if case == "PAIR_SWAP":
        events.append({**event("D", "TRANSFER", day, 100000, to="GZ"), "pair": "P-D"})
    return events


# `7.1 Expected source legs are authored independently of the platform under test.
LEGS = {
    "local": [("T1", "SZ", "DEP", "D", None), ("T2", "SZ", "DEP", "C", None)],
    "cross": [
        ("X1", "SZ", "DEP", "D", None),
        ("X2", "SZ", "DUE", "C", "GZ"),
        ("X3", "GZ", "DUE", "D", "SZ"),
        ("X4", "GZ", "DEP", "C", None),
    ],
    "fee": [("F1", "SZ", "DEP", "D", None), ("F2", "SZ", "FEE", "C", None)],
}


def make_entries(item, physical, case):
    group = "cross" if item["pair"] else "fee" if item["parent"] else "local"
    for role, org, account, side, peer in LEGS[group]:
        if item["original"] or (case == "DIRECTION" and physical == "A"):
            side = "C" if side == "D" else "D"
        if case == "WRONG_ACCOUNT" and role == "F2":
            account = "DEP"
        if case == "PEER" and role == "X3":
            peer = "GZ"
        amount = item["amount"] - int(
            case == "UNBALANCED" and physical == "A" and role == "T1"
        )
        bucket = dict(org=org, account=account, side=side, peer=peer, day=item["day"])
        pair = item["pair"]
        if case == "PAIR_SWAP" and role == "X3":
            pair = "P-D" if pair == "P-C" else "P-C"
        yield dict(
            id=physical + "-" + role,
            receiveId="R" + physical,
            role=role,
            pair=pair,
            bucket=bucket,
            fen=amount,
        )


def account(events, day, case):
    receives, entries = [], []
    for item in events:
        if item["day"] != str(day) or (case == "FAILED_FEE" and item["id"] == "F"):
            continue
        key = item["id"]
        if key == "B" and case in {"OMISSION", "F1", "F1_LATE", "F1_PROOF", "F1_RETRY"}:
            if case == "OMISSION":
                continue
            key, item = "A2", events[0]
        receives.append(
            dict(id="R" + key, eventId=item["id"], org="SZ", status="ACCEPTED")
        )
        entries.extend(make_entries(item, key, case))
    if case == "DUP_ROW":
        receives.append(dict(receives[0]))
    return receives, entries


def journal(entries, case):
    groups = {}
    counts = defaultdict(int)
    expected, refs = [], []
    for item in entries:
        bucket = item["bucket"]
        key = tuple(sorted(bucket.items()))
        org = bucket["org"]
        if key not in groups:
            counts[org] += 1
            token = f"{org}-{counts[org]}"
            groups[key] = dict(
                id="L" + token,
                journal="J" + org,
                token=token,
                bucket=bucket,
                fen=0,
                status="IMPORTED"
                if case in {"UNPOSTED", "PENDING_POST", "STALE_POST"}
                else "POSTED",
            )
        line = groups[key]
        line["fen"] += item["fen"]
        alloc = dict(
            entryId=item["id"], number=1, target=line["token"], fen=item["fen"]
        )
        expected.append(dict(id="OUT-" + item["id"], **alloc))
        refs.append(dict(id="REF-" + item["id"], **alloc))
    if case in {"SPLIT", "SPLIT_BAD"}:
        for records in (expected, refs):
            records[0]["fen"] = 4000
            records.append(
                {**records[0], "id": records[0]["id"] + "-2", "number": 2, "fen": 6000}
            )
        if case == "SPLIT_BAD":
            refs[-1]["fen"] -= 1
    if case == "REF_DUP":
        refs[2]["entryId"] = "A-T1"
    if case == "REF_TARGET":
        refs[0]["target"], refs[1]["target"] = refs[1]["target"], refs[0]["target"]
    if case == "GL_AMOUNT":
        list(groups.values())[2]["fen"] += 1
    return list(groups.values()), expected, refs


def build(day: date, case: str):
    events = transactions(day, case)
    receives, entries = account(events, day, case)
    lines, expected, refs = journal(entries, case)
    for org in ("SZ", "GZ"):
        legs = [x for x in entries if x["bucket"]["org"] == org]
        ids = {x["id"] for x in legs}
        group = [x for x in lines if x["bucket"]["org"] == org]
        tokens = {x["token"] for x in group}
        core = dict(events=[x for x in events if x["from"] == org])
        acc = dict(
            receives=[x for x in receives if x["org"] == org],
            entries=legs,
            expected=[]
            if case == "NO_ANCHOR"
            else [x for x in expected if x["entryId"] in ids],
        )
        # T20. Operational observations are optional and never financial facts.
        if case in {"F1_PROOF", "F1_RETRY", "F1_LATE"} and org == "SZ":
            core["operations"] = [
                dict(id="SEND-A", eventId="A", kind="SINGLE_SUBMISSION")
            ]
            acc["operations"] = [
                dict(
                    id="RETRY-A",
                    eventId="A",
                    kind="RETRY_ACCEPTED",
                    first="RA",
                    retry="RA2",
                    source="SEND-A",
                )
            ]
            if case != "F1_RETRY":
                core["operations"].append(
                    dict(id="SEND-B", eventId="B", kind="SINGLE_SUBMISSION")
                )
                acc["operations"].append(
                    dict(id="SKIP-B", eventId="B", kind="SKIPPED", source="SEND-B")
                )
        yield "CORE", org, core
        yield "ACC", org, acc
        yield (
            "GL",
            org,
            dict(lines=group, actual=[x for x in refs if x["target"] in tokens]),
        )
