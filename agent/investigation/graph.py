import time
from typing import TypedDict

from langgraph.graph import END, START, StateGraph

from agent.common.gateway import MODEL, TOOLS, decide, redact_sim
from agent.common.models import Answer, Task

from .tools import ReadTools


class State(TypedDict):
    category: str
    keywords: str
    available: list[str]
    observed: dict[str, dict]
    action: str
    model_calls: int


def execute(task: Task, saver) -> Answer:
    """`5.7 The graph only sees redacted observations, with Java retaining the evidence."""
    tool = ReadTools(task.delegation)
    start = time.monotonic()
    available = [x for x in tool.available() if x in TOOLS]

    def plan(s):
        choices = [x for x in s["available"] if x not in s["observed"]]
        if not choices or len(s["observed"]) >= 5 or time.monotonic() - start > 110:
            return {"action": ""}
        if not s["observed"]:
            return {"action": "get_difference"}
        policy = s["observed"].get("search_policy", {}).get("keywords", "")
        action = decide(
            s["keywords"], s["category"], choices, list(s["observed"]), policy
        )
        return {
            "action": action or choices[0],
            "model_calls": s["model_calls"] + int(action is not None),
        }

    def observe(s):
        return {"observed": {**s["observed"], s["action"]: tool.call(s["action"])}}

    graph = StateGraph(State)
    graph.add_node("plan", plan)
    graph.add_node("observe", observe)
    graph.add_edge(START, "plan")
    graph.add_conditional_edges("plan", lambda x: "observe" if x["action"] else END)
    graph.add_edge("observe", "plan")
    initial = State(
        category=task.category,
        keywords=redact_sim(task.question),
        available=available,
        observed={},
        action="",
        model_calls=0,
    )
    runner = graph.compile(checkpointer=saver)
    config = {"configurable": {"thread_id": str(task.taskId)}, "recursion_limit": 14}
    last = runner.get_state(config)
    if last.values and not last.next:
        return answer(last.values)
    final = runner.invoke(None if last.values else initial, config)
    return answer(final)


def answer(s) -> Answer:
    labels = {
        "MISSING_RECEIVE": "完整交付范围内未找到有效接收。请检查接口输出与接收清单。",
        "DUP_RECEIVE": "同一来源事件存在多次有效接收。应核实重试记录及下游过账情况。",
        "INTERBRANCH": "检查双方核算机构、内部往来标识和配对方向。",
        "REFUND_MISSING": "核对原收费、全额冲正和退费事件的对应关系。",
    }
    evidence = [x["ref"] for x in s["observed"].values() if x.get("ref")]
    proof = s["observed"].get("search_operation_logs", {}).get("proof")
    conclusions = {
        (
            "DUP_RECEIVE",
            "RETRY_ACCEPTED",
        ): "核心仅发起一次，接口重试再次接收。请核查接收去重及后续凭证。",
        (
            "MISSING_RECEIVE",
            "SKIPPED",
        ): "核心已提交，接口处理记录显示跳过该事件。请由来源系统人员核查跳过原因。",
    }
    conclusion = (
        conclusions.get((s["category"], proof))
        if {"get_difference", "trace_event"} <= s["observed"].keys()
        else None
    )
    limit = (
        "证据仅限当前事件的接收过程，不能据此判断实际扣款或资金损失。"
        if conclusion
        else "当前证据可说明核对现象，不能证明技术根因或客户资金损失。"
    )
    return Answer(
        statement=s["category"],
        grade="已证实" if conclusion else "无法判断",
        evidence=evidence,
        model=MODEL if s["model_calls"] else "本地规则",
        suggested=conclusion
        or labels.get(s["category"], "对照独立核算模板和分摊清单检查原始记录。"),
        tools=list(s["observed"]),
        limits=[limit],
    )
