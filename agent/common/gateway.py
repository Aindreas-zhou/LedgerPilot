"""§5.11. DeepSeek gateway for approved LedgerPilot simulation requests."""

import json
from dataclasses import dataclass
from pathlib import Path

import httpx
from dotenv import dotenv_values

MODEL = "deepseek-flash"
ENDPOINT = "https://api.deepseek.com/chat/completions"
# The investigation client uses this vocabulary for its restricted tool-selection inputs.
VOCAB = (
    "转账",
    "交易",
    "总账",
    "凭证",
    "对账",
    "调查",
    "分析",
    "业务",
    "手续费",
    "收费",
    "退费",
    "金额",
    "统计",
    "原因",
    "状态",
    "查询",
    "多少",
    "昨天",
    "今日",
    "转出",
    "转入",
    "本金",
    "收入",
    "净额",
    "冲正",
    "差异",
    "重复",
    "遗漏",
    "流程",
    "批次",
    "指标",
    "借方",
    "贷方",
    "往来",
    "处理",
    "接口",
    "记录",
    "异常",
    "状态",
    "制度",
    "规范",
    "如何",
    "为什么",
    "文件",
    "过账",
    "追溯",
    "分录",
    "核查",
    "确认",
    "建议",
    "科目",
    "一致",
    "汇总",
    "监控",
)
SIGNALS = {
    "MISSING_RECEIVE",
    "DUP_RECEIVE",
    "UNBALANCED",
    "ACCOUNT",
    "INTERBRANCH",
    "REF_DUP",
    "REF_MISSING",
    "REF_TARGET",
    "REF_AMOUNT",
    "GL_AMOUNT",
    "REFUND_MISSING",
    "POST_OVERDUE",
    "AMOUNT",
    "DIRECTION",
    "OTHER",
}
TOOLS = {
    "get_difference",
    "trace_event",
    "get_delivery",
    "search_policy",
    "search_operation_logs",
}


def redact_sim(text: str) -> str:
    return " ".join(w for w in VOCAB if w in text)


def key_value():
    env = Path(".env")
    if not env.is_file() or env.is_symlink():
        return None
    return dotenv_values(env, interpolate=False).get("DEEPSEEK_API_KEY")


def decide(
    question: str, category: str, choices: list[str], facts: list[str], policy: str = ""
) -> str | None:
    """Never accept any caller-supplied destination, tool name, raw log or file."""
    allowed = TOOLS | {
        "OUT_PRINCIPAL",
        "IN_PRINCIPAL",
        "NET_PRINCIPAL",
        "FEE_GROSS",
        "FEE_RETURN",
        "FEE_NET",
        "GL_POSTED_CREDIT",
        "TX_DIFF_RATE",
        "CLARIFY",
    }
    if not set(choices) <= allowed:
        raise ValueError("未授权的模型候选动作")
    safe = dict(
        question=redact_sim(question),
        issue_category=category if category in SIGNALS else "OTHER",
        observations=[x for x in facts if x in TOOLS],
        policy=redact_sim(policy),
        allowed=choices,
    )
    return choose(
        safe,
        choices,
        "你处理脱敏模拟业务。只返回 allowed 中最符合问句的一个动作编码。"
        "调查优先查事实和来源，然后制度。指标不明确选择 CLARIFY。不可添加说明。",
    )


def choose(prompt: dict, choices: list[str], instruction: str) -> str | None:
    """Validate the result against the caller's internal action allowlist."""
    if not choices:
        return None
    answer = request_model(prompt, instruction)
    return answer if answer in choices else None


@dataclass(frozen=True)
class Completion:
    text: str
    request_id: str | None
    model: str | None
    total_tokens: int | None

    def trace(self) -> dict:
        return {
            key: value for key, value in {
                "requestId": self.request_id,
                "providerModel": self.model,
                "totalTokens": self.total_tokens,
            }.items() if value is not None
        }


def request_model(
    prompt: dict, instruction: str, *, json_mode: bool = False, max_tokens: int = 128,
    timeout: float = 20, disable_thinking: bool = False
) -> str | None:
    completion = request_completion(
        prompt, instruction, json_mode=json_mode, max_tokens=max_tokens, timeout=timeout,
        disable_thinking=disable_thinking
    )
    return completion.text if completion is not None else None


def request_completion(
    prompt: dict, instruction: str, *, json_mode: bool = False, max_tokens: int = 128,
    timeout: float = 20, disable_thinking: bool = False
) -> Completion | None:
    key = key_value()
    if not key:
        return None
    body = {
        "model": MODEL,
        "max_tokens": max_tokens,
        "messages": [
            {
                "role": "system",
                "content": instruction,
            },
            {"role": "user", "content": json.dumps(prompt, ensure_ascii=False)},
        ],
    }
    if disable_thinking:
        body["thinking"] = {"type": "disabled"}
    if json_mode:
        body["response_format"] = {"type": "json_object"}
    try:
        # TCP connect timeouts apply per address. Leave room for IPv4 fallback
        # and generation within the caller's deadline on dual-stack hosts.
        with httpx.Client(
            timeout=httpx.Timeout(timeout, connect=min(2.0, timeout)),
            trust_env=False,
            follow_redirects=False,
        ) as session:
            response = session.post(
                ENDPOINT, json=body, headers={"Authorization": "Bearer " + key}
            )
            response.raise_for_status()
        data = response.json()
        content = data["choices"][0]["message"]["content"].strip()
        if not content:
            return None
        request_id = data.get("id")
        provider_model = data.get("model")
        tokens = (data.get("usage") or {}).get("total_tokens")
        return Completion(
            content,
            request_id[:120] if isinstance(request_id, str) and request_id.strip() else None,
            provider_model[:80] if isinstance(provider_model, str) and provider_model.strip() else None,
            tokens if isinstance(tokens, int) and not isinstance(tokens, bool) and tokens >= 0 else None,
        )
    except (
        httpx.HTTPError,
        ValueError,
        KeyError,
        IndexError,
        TypeError,
        AttributeError,
    ):
        return None
