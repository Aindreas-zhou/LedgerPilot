"""Compare live flat and parent-child retrieval using labeled SIM cases and a reversible cutover."""

import argparse
import json
import math
import re
import statistics
import subprocess
import time
import unicodedata
from dataclasses import dataclass
from pathlib import Path

from .test_integration import client, data

CASE_TITLE = "对账规则联合引用验收·模拟"
CASE_TEXT = """第三章 差异金额处理办法

1. 差异金额小于100元时，
   系统自动核销。

2. 差异金额在100元至5000元之间时，
   由财务专员进行人工复核。

3. 差异金额超过5000元时，
   必须由财务主管审批。

第四章 特殊交易例外

4. 涉及跨境交易时，无论金额大小，
   均需额外进行合规审查。
"""


@dataclass(frozen=True)
class Gold:
    title: str
    terms: tuple[str, ...]


@dataclass(frozen=True)
class Case:
    name: str
    question: str
    evidence: tuple[Gold, ...]


def norm(text):
    return re.sub(r"\s+", "", unicodedata.normalize("NFKC", text)).lower()


def cases():
    fixture = CASE_TITLE
    manual = "个人消费信贷模拟业务说明"
    workbook = "零售信贷模拟数据集"
    return (
        Case("跨章金额审批与跨境例外", "按对账规则，一笔6000元的跨境交易出现差异该怎么处理？",
             (Gold(fixture, ("超过5000元", "财务主管审批")), Gold(fixture, ("跨境交易", "合规审查")))),
        Case("低额跨境仍需审查", "按对账规则，75元的跨境交易差异能自动核销吗，还要做合规审查吗？",
             (Gold(fixture, ("小于100元", "自动核销")), Gold(fixture, ("跨境交易", "合规审查")))),
        Case("金额区间和人工复核", "对账差异在100元至5000元之间，应由谁人工复核？",
             (Gold(fixture, ("100元至5000元", "财务专员", "人工复核")),)),
        Case("催收阶段与核销追索", "逾期 M3 阶段怎么催收？消费贷核销后追索权是否保留？",
             (Gold(manual, ("M3及以上", "上门催收", "委外")), Gold(manual, ("核销后", "保留追索权")))),
        Case("贷款年龄和公积金条件", "云溪银行消费贷的申请年龄和公积金缴存期限各是什么？",
             (Gold(manual, ("22周岁", "55周岁")), Gold(manual, ("公积金产品", "缴存12个月")))),
        Case("Excel 字段来源", "模拟数据字典里的 id_card 证件号码如何掩码？",
             (Gold(workbook, ("id_card", "中间8位掩码")),)),
    )


def matches(gold, title, text):
    normalized = norm(text)
    return gold.title in title and all(norm(t) in normalized for t in gold.terms)


def metrics(case, hits):
    # Expand returned parents in ranked parent order, preserving source order inside each parent.
    # A judged clause is counted once, even if a retrieval path surfaces duplicates.
    ranked = []
    for hit in hits:
        for unit in hit["units"] or [{"excerpt": hit["excerpt"]}]:
            ranked.append((hit["title"], unit["excerpt"]))
    seen = set()
    relevance = []
    for title, text in ranked:
        found = {i for i, gold in enumerate(case.evidence) if matches(gold, title, text)} - seen
        if found:
            seen.add(min(found))
        relevance.append(bool(found))
    # Coverage is measured on the final shortlist and can credit multiple clauses in one long unit.
    covered = {
        i for i, gold in enumerate(case.evidence) if any(matches(gold, title, text) for title, text in ranked)
    }
    dcg = sum(value / math.log2(rank + 2) for rank, value in enumerate(relevance))
    ideal = sum(1 / math.log2(rank + 2) for rank in range(len(case.evidence)))
    return {
        "recall_at_k": len(covered) / len(case.evidence),
        "mrr": next((1 / (i + 1) for i, value in enumerate(relevance) if value), 0),
        "ndcg": dcg / ideal,
        "all_required": len(covered) == len(case.evidence),
    }


def sql(statement):
    return subprocess.run(
        ["docker", "compose", "--env-file", ".secrets/local", "exec", "-T", "platform-db",
         "psql", "-U", "postgres", "-d", "ledgerpilot", "-v", "ON_ERROR_STOP=1", "-Atc", statement],
        stdin=subprocess.DEVNULL, capture_output=True, text=True, check=True,
    ).stdout.strip()


def wait_index():
    query = """
        select not exists (
          select 1 from app.resource r
          left join app.knowledge_parent_job j on r.id=j.version_id and r.rev=j.generation and j.state='READY'
          left join app.knowledge_index_job f on r.id=f.version_id and r.rev=f.generation and f.state='READY'
          where r.kind in ('KNOWLEDGE','EXPERIENCE') and r.state='PUBLISHED'
            and (r.expires_at is null or r.expires_at>now()) and (j.version_id is null or f.version_id is null)
        )
    """
    for _ in range(90):
        if sql(query) == "t":
            return
        time.sleep(2)
    raise AssertionError("published indexes are still pending")


def evaluate(user):
    report = {}
    for mode in ("FLAT", "PARENT_CHILD"):
        evaluated = []
        for case in cases():
            response = data(user.post("knowledge/retrieval-check", json={"question": case.question, "mode": mode}))
            scores = metrics(case, response["hits"])
            evaluated.append({
                "case": case.name, **scores, "elapsed_ms": response["elapsedMs"],
                "ranker": response["ranker"], "hit_count": len(response["hits"]),
            })
        report[mode] = {
            **{key: round(statistics.mean(r[key] for r in evaluated), 4)
               for key in ("recall_at_k", "mrr", "ndcg", "elapsed_ms")},
            "cases": evaluated,
        }
    return report


def chat(user, url, question):
    return data(user.post(url + "/messages", json={"text": question}))["body"]


def check_case_answer(body, expected_mode):
    assert body["rag"]["retrievalMode"] == expected_mode, body.get("rag")
    assert body["rag"]["status"] == "ANSWERED", body.get("answer")
    out = norm(body["answer"])
    assert "主管审批" in out and "合规审查" in out, body["answer"]
    if expected_mode == "PARENT_CHILD":
        sources = {s["ref"][1:]: s for s in body["knowledgeEvidence"]}
        cited = set(re.findall(r"\[(\d+)\]", body["answer"]))
        for term, clause in (("主管审批", "第 3 条"), ("合规审查", "第 4 条")):
            assert any(key in sources and term in sources[key].get("excerpt", "")
                       and clause in sources[key].get("locator", "") for key in cited), body["answer"]


def run(cutover):
    with client("KB") as author, client("KB-REVIEW") as reviewer, client("HQ-INV") as user:
        item = data(author.post("knowledge/versions", json={
            "title": CASE_TITLE, "content": CASE_TEXT, "scope": "ALL", "validFrom": "2026-01-01",
        }))
        review = "knowledge/versions/" + item["id"] + "/review"
        data(reviewer.post(review, json={"decision": "PUBLISHED", "reason": "仅用于父子索引模拟验收"},
                           headers={"If-Match": "1"}))
        last_mode = sql("select mode from app.knowledge_retrieval_config where singleton")
        url = "conversations/" + data(user.post("conversations", json={}))["id"]
        try:
            wait_index()
            report = evaluate(user)
            print(json.dumps(report, ensure_ascii=False, indent=2), flush=True)
            Path(".runtime/knowledge-parent-eval.json").write_text(
                json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8"
            )
            new = report["PARENT_CHILD"]
            assert all(row["all_required"] for row in new["cases"]), new
            assert new["recall_at_k"] >= report["FLAT"]["recall_at_k"]
            assert any(row["ranker"] == "bge-reranker-v2-m3-int8" for row in new["cases"])
            if cutover:
                question = cases()[0].question
                before = chat(user, url, question)
                assert before.get("knowledgeEvidence") and before["rag"]["retrievalMode"] == last_mode
                previous_refs = before["knowledgeEvidence"]
                try:
                    sql("update app.knowledge_retrieval_config set mode='PARENT_CHILD',changed_at=now() where singleton")
                    post = chat(user, url, question)
                    check_case_answer(post, "PARENT_CHILD")
                    assert data(user.get(url))[0]["body"]["knowledgeEvidence"] == previous_refs
                    print("Cutover verified. Both clause citations resolve and the earlier answer keeps its references.")
                except BaseException:
                    restore = "PARENT_CHILD" if last_mode == "PARENT_CHILD" else "FLAT"
                    sql("update app.knowledge_retrieval_config set mode='" + restore + "',changed_at=now() where singleton")
                    raise
        finally:
            user.delete(url)
            data(reviewer.post(review, json={"decision": "REVOKED", "reason": "模拟验收结束"},
                               headers={"If-Match": "2"}))


if __name__ == "__main__":
    args = argparse.ArgumentParser()
    args.add_argument("--cutover", action="store_true")
    run(args.parse_args().cutover)

