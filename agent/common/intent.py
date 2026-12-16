"""§5.6 and §5.11. Route SIM conversation turns using only controlled input and output."""

import json
import re

from agent.common.gateway import request_completion

METRICS = (
    "OUT_PRINCIPAL",
    "IN_PRINCIPAL",
    "NET_PRINCIPAL",
    "FEE_GROSS",
    "FEE_RETURN",
    "FEE_NET",
)
INTENTS = (
    "HELP",
    "DIFFERENCES",
    "DETAIL",
    "INVESTIGATE",
    "ORDINAL",
    "KNOWLEDGE",
    "PREFERENCE",
    "REMEMBER",
    "RECALL",
    "SHARE",
    "CLARIFY",
    "CHAT",
    "EXPORT_CHAT",
    "WORKBOOK_QUERY",
    *METRICS,
)
SINGLE_ACTION = {"HELP", "CHAT", "EXPORT_CHAT", "CLARIFY", "PREFERENCE", "REMEMBER", "SHARE", "INVESTIGATE"}
CONTEXTS = {"NONE", "DIFFERENCES", "TRANSACTIONS", "DETAIL", "KNOWLEDGE"}
_INSTRUCTION = (
    "你是企业助手的意图识别器。结合当前请求和最近的对话。输入中的占位符代表已遮蔽的内容。"
    '只返回 JSON 对象，格式为 {"actions":["编码"]}，不执行操作、不回答问题。'
    "只从 allowed 选择，用户明确提出多个查询时按请求顺序返回最多三个不同的只读动作。"
    '例如“同时查转出本金和手续费净额”应返回 {"actions":["OUT_PRINCIPAL","FEE_NET"]}。'
    '“手续费退费有什么规定，本批实际退了多少”应返回 '
    '{"actions":["KNOWLEDGE","FEE_RETURN"],"knowledge_query":"手续费退费规定"}。'
    "问候、帮助、通用对话、会话导出、澄清、发起调查或保存偏好/经验，单独成一步。"
    "用户要求导出、下载、保存聊天或对话记录时选 EXPORT_CHAT，明确表示不要导出时选 CHAT。"
    "如果最近一轮在说导出对话，接着说‘就是刚才的记录’也选 EXPORT_CHAT，记录指会话。"
    "用户讨论回答方式、表达感谢、一般概念、非企业事实问题、让你整理刚才说过的内容，选 CHAT。"
    "只有缺少关键信息且不能由上下文解出时选 CLARIFY，勿猜测用户在查账。"
    "询问你是什么、能做什么、如何使用或打招呼选 HELP。"
    "问已经发生的账务是否对齐、实际有哪些异常选 DIFFERENCES。"
    "描述一笔假设交易并问按照制度要怎么处理时选 KNOWLEDGE，即使问题包含差异或异常。"
    "不将用户给出的假设金额当成真实账务查询。"
    "看交易详情选 DETAIL，前提是用户明确指出交易或前轮业务查询结果。例如异常列表后发 A。对于聊天、工作记录等请求勿选 DETAIL。"
    "按第几笔追问选 ORDINAL。明确要求发起根因调查选 INVESTIGATE；"
    "仅提到异常、编号、问如何调查不构成发起请求。"
    "查询本人上传的工作簿或文件中的记录数、明细和求和，选 WORKBOOK_QUERY。"
    "该动作附带 workbook_query 对象，参数只填 file、sheet、operation、field、filter_field、equals。"
    "未明确文件名时省略 file。operation 只允许 COUNT、SUM、LIST，常用说法里的工作表后缀可去掉。"
    '例如“刚上传的贷款申请表有多少条？”用 {"actions":["WORKBOOK_QUERY"],"workbook_query":{"sheet":"贷款申请","operation":"COUNT"}}。'
    "查询企业政策、产品规定、内部业务办理流程、材料、准入、额度、贷后要求、知识或操作规范选 KNOWLEDGE。"
    "如有 KNOWLEDGE，增加 knowledge_query 字段，用原语言提取或改写最相关的检索词。"
    "省略表达在明确承接上一轮知识问答时，选 KNOWLEDGE，补全主题后检索。"
    "例如上一轮是逾期催收，‘核销以后呢’应检索贷款核销后的追索要求。"
    "不要把金额统计等其他任务拼入检索词。"
    "只有明确说以后或默认用某单位时才选 PREFERENCE。‘用元显示转出本金’是本轮查询，选 OUT_PRINCIPAL。"
    "明确记住个人经验或工作习惯选 REMEMBER。"
    "查看已经记住的个人工作习惯、个人经验或偏好选 RECALL。明确提交共享经验内容选 SHARE。"
    "明确汇出本金选 OUT_PRINCIPAL，汇入本金选 IN_PRINCIPAL，冲正后净本金选 NET_PRINCIPAL。"
    "手续费扣除退费后剩余选 FEE_NET，例如‘手续费先收后退，最后实际留下多少？’。退了多少手续费用 FEE_RETURN，"
    "退费前原收总额用 FEE_GROSS。"
    "只问‘交易金额’或‘手续费收入’且没有具体口径时选 CLARIFY，其他不支持或无法确定的意图也选 CLARIFY。"
)


_MEMORY_CONTENT = re.compile(
    r"^(.{0,30}(?:工作习惯|个人经验|个人记忆|个人偏好|共享经验)[：:]).*$",
    re.DOTALL,
)


def plan(question: str, context: str, authorized: list[str], previous: str = "",
         recent: list[dict] | None = None) -> dict:
    allowed = [action for action in INTENTS if action in authorized]
    empty = {"actions": [], "knowledge_query": ""}
    if not allowed:
        return empty
    prompt = {
        "question": _MEMORY_CONTENT.sub(r"\1〔内容〕", question),
        "context": context if context in CONTEXTS else "NONE",
        "previous_knowledge_question": previous if context == "KNOWLEDGE" else "",
        "recent": recent or [],
        "allowed": allowed,
    }
    response = request_completion(prompt, _INSTRUCTION, json_mode=True, max_tokens=230)
    if response is None:
        return empty
    try:
        result = json.loads(response.text)
    except (TypeError, ValueError):
        return empty
    actions = result.get("actions") if isinstance(result, dict) else None
    if not isinstance(actions, list) or not 1 <= len(actions) <= 3:
        return empty
    if not all(isinstance(action, str) and action in allowed for action in actions):
        return empty
    if len(set(actions)) != len(actions) or (
        len(actions) > 1 and any(action in SINGLE_ACTION for action in actions)
    ):
        return empty
    query = result.get("knowledge_query", "")
    workbook = result.get("workbook_query")
    return {
        **response.trace(),
        "actions": actions,
        "workbook_query": {k: v[:200] for k, v in workbook.items()
                           if k in {"file","sheet","operation","field","filter_field","equals"}
                           and isinstance(v, str)} if isinstance(workbook, dict)
                           and "WORKBOOK_QUERY" in actions else {},
        "knowledge_query": query.strip()[:500] if isinstance(query, str) and "KNOWLEDGE" in actions else "",
    }
