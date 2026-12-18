"""Run the two cross-module SIM examples through the authenticated chat API."""

import argparse
from contextlib import closing
from time import monotonic

from tests.client import client


QUESTIONS = {
    "loan": "帮我分析贷款合同 LC000041 为什么降额，哪个审批节点提出了建议？请检索企业知识库，结合终审当日有效制度判断是否合规，并说明降额金额是否有计算依据。",
    "monitor": "2026-12-18 贷款系统有哪些运行异常？请核对同一演练、同一版本的日终账务差异，并查企业知识库说明应当如何处理。",
}


def check(session, case):
    question = QUESTIONS[case]
    print(question, flush=True)
    created = session.post("conversations", json={})
    created.raise_for_status()
    url = "conversations/" + created.json()["data"]["id"]
    try:
        start = monotonic()
        response = session.post(url + "/messages", json={"text": question}, timeout=200)
        response.raise_for_status()
        body = response.json()["data"]["body"]
        steps = body.get("reactSteps", [])
        print(f"{monotonic() - start:.1f} 秒 · {body.get('replyModel', '本地回退')}")
        for step in steps:
            print(step["label"], step["count"], "条", step.get("requestId", ""))
        print(body["answer"])
        sources = body.get("knowledgeEvidence", [])
        for source in sources:
            print(source["title"], source["locator"], source["asOf"],
                  "现行参考" if source["referenceOnly"] else "当日有效")
        if not body.get("replyRequestId") or not any(
            step["label"].startswith("检索企业知识库") for step in steps
        ):
            raise RuntimeError("未完成模型决策或知识库检索")
        if case == "loan":
            tools = {row["tool"] for row in body.get("loanEvidence", [])}
            if not {"contracts", "applications", "approvals"} <= tools or not sources:
                raise RuntimeError("请检查合同、申请、审批记录和知识库中的信贷规范")
        elif len(body.get("operationEvidence", [])) != 2:
            raise RuntimeError("请检查演练当日监测与对账数据")
        history = session.get(url)
        history.raise_for_status()
        saved = history.json()["data"][-1]["body"]
        if saved["answer"] != body["answer"] or saved.get("knowledgeEvidence", []) != sources:
            raise RuntimeError("重新读取的回答或引用不一致")
        print("通过\n", flush=True)
    finally:
        session.delete(url).raise_for_status()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("case", choices=["loan", "monitor", "all"], nargs="?", default="all")
    args = parser.parse_args()
    with closing(client("HQ-INV")) as session:
        try:
            for name in QUESTIONS if args.case == "all" else [args.case]:
                check(session, name)
        finally:
            session.delete("session")
