"""Workbook delivery stays isolated from the generator, including on correction."""

from copy import deepcopy
from datetime import date
from unittest.mock import MagicMock
from uuid import UUID

import pytest
from fastapi import HTTPException

from simulator.business import Workbook, build, upload


def request():
    day = date(2026, 12, 17)
    return Workbook(
        scenario="DUAL_XLSX_OK",
        bizDay=day,
        version=0,
        parentRef=None,
        packets={f"{s}/{o}": rows for s, o, rows in build(day, "DUAL_OK")},
    )


def published(conn):
    return [
        deepcopy(call.args[1][-1].obj)
        for call in conn.execute.call_args_list
        if "insert into sealed_packet" in call.args[0]
    ]


def test_upload_uses_actual_edited_rows():
    data = request()
    conn = MagicMock()
    detail = data.packets["GL/SZ"]["acks"][0]
    detail["at"] += 480
    response = upload(conn, data)
    first = published(conn)
    assert len(first) == 6 and response["revision"] == 1
    assert (
        next(p for p in first if p["system"] == "GL" and p["org"] == "SZ")["rows"][
            "acks"
        ][0]["at"]
        == 36483
    )
    data.parentRef = UUID(response["id"])
    data.version = 1
    conn = MagicMock()
    conn.execute.return_value.fetchall.return_value = [(row,) for row in first]
    with pytest.raises(HTTPException) as unchanged:
        upload(conn, data)
    assert unchanged.value.status_code == 409
    detail["at"] -= 480
    fixed = upload(conn, data)
    assert fixed["id"] == response["id"] and fixed["revision"] == 2
    assert len(published(conn)) == 6
    conn.execute.return_value.fetchall.return_value = [
        (row,) for row in published(conn)
    ]
    with pytest.raises(HTTPException) as stale:
        upload(conn, data)
    assert stale.value.status_code == 409


def test_partial_upload_cannot_be_sealed():
    batch = request()
    del batch.packets["GL/GZ"]
    conn = MagicMock()
    with pytest.raises(HTTPException) as invalid:
        upload(conn, batch)
    assert invalid.value.status_code == 422 and not conn.execute.called
