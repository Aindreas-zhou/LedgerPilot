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
    "MONITOR",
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
    "LOAN_APPLICATIONS",
    "LOAN_CONTRACTS",
    *METRICS,
)
SINGLE_ACTION = {"LOAN_CONTRACTS", "LOAN_APPLICATIONS", "HELP", "CHAT", "EXPORT_CHAT", "CLARIFY", "PREFERENCE", "REMEMBER", "SHARE", "INVESTIGATE"}
CONTEXTS = {"NONE", "MONITOR", "DIFFERENCES", "TRANSACTIONS", "DETAIL", "KNOWLEDGE"}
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
    "查实际业务系统运行、故障、告警、日间和日终监测、批次交付、接收延迟、过账状态选 MONITOR。"
    "例如‘今天业务系统有异常吗’‘今天有异常吗’‘贷款系统运行怎么样’选 MONITOR，贷款系统运行与贷款申请无关。"
    "上一轮 MONITOR 后追问原因、分行、哪个系统、日间或日终时继续 MONITOR，重新读监测。"
    "仅问对账结果、账务是否对齐、核对差异、快照异常时选 DIFFERENCES。对账无差异不能证明系统运行正常。"
    "同时明确问运行和对账可一起选 MONITOR 和 DIFFERENCES。无监测权限不可改查对账来代替。"
    "描述一笔假设交易并问按照制度要怎么处理时选 KNOWLEDGE，即使问题包含差异或异常。"
    "不将用户给出的假设金额当成真实账务查询。"
    "看交易详情选 DETAIL，前提是用户明确指出交易或前轮业务查询结果。例如异常列表后发 A。对于聊天、工作记录等请求勿选 DETAIL。"
    "按第几笔追问选 ORDINAL。明确要求发起根因调查选 INVESTIGATE；"
    "仅提到异常、编号、问如何调查不构成发起请求。"
    "recent按时间从近到远。先识别本轮目标，再决定是否沿用前文。新条件明确且目标改变时不得继承上一笔。"
    "跨模块分析只选首步，后续可结合工具返回再查制度、运行监测及账务核对。"
    "指定 LC 或 AP 的信贷调查、合规判断、追问上述个案是否符合规定时先读对应合同或申请，不要只选 KNOWLEDGE。"
    "例如 LC000041 降额是否合规选 LOAN_CONTRACTS。运行告警的账务影响或制度处理要求先选 MONITOR；"
    "指定对账结果的处理依据先选 DIFFERENCES。单纯制度问答仍选 KNOWLEDGE。"
    "信贷个案优先于账务和制度。申请金额和审批金额不同、为什么降额、审批经过、查申请人、查贷款申请，首步 LOAN_APPLICATIONS。"
    "贷款合同、借据、合同金额、利率、期限或还款方式选 LOAN_CONTRACTS。金额或还款方式任一即可查询，无须姓名、编号或额外确认。"
    "若有LC编号先查合同。回答没有其他条件或要求直接执行时延续最近未完成的查询，不要反问。"
    '例如“找5.2万元先息后本的合同”返回 {"actions":["LOAN_CONTRACTS"],"loan_query":{"amount":"5.2万","method":"先息后本"}}。'
    "追问这笔、上一笔或第几笔时，按recent最近一次可引用结果的序号给loan_query.previous_index（从1开始）；"
    "多笔且未指明哪笔时不得任选。明确新增查询不填previous_index。"
    "只需选择第一步，工具结果返回后会继续选择工具。"
    "该只读动作直接查询已发布的 Excel 申请记录，默认所有状态、全部时间。不需要时间金额证件手机、产品或确认。"
    '例如“找一下王小明的贷款申请”输出 {"actions":["LOAN_APPLICATIONS"],"loan_query":{"name":"王小明"}}。'
    "loan_query 仅提取当前原文出现的 name、customer_id、apply_id、contract_id、amount、method 和可选 previous_index，不编造。"
    "申请记录仅有姓名或申请编号也可以查询。缺少姓名不是合同查询的阻碍。"
    "查询申请记录但未给标识时也用这个动作，让工具展示输入框。询问贷款制度或所需材料仍选 KNOWLEDGE。"
    "查询本人上传的工作簿或文件中的记录数、明细和求和，选 WORKBOOK_QUERY。"
    "该动作附带 workbook_query 对象，参数只填 file、sheet、operation、field、filter_field、equals。"
    "未明确文件名时省略 file。operation 只允许 COUNT、SUM、LIST，常用说法里的工作表后缀可去掉。"
    '例如“刚上传的贷款申请表有多少条？”用 {"actions":["WORKBOOK_QUERY"],"workbook_query":{"sheet":"贷款申请","operation":"COUNT"}}。'
    "查询企业政策、产品规定、内部业务办理流程、材料、准入、额度、贷后要求、知识或操作规范选 KNOWLEDGE。"
    "如有 KNOWLEDGE，增加 knowledge_query 字段，用原语言提取或改写最相关的检索词。"
    "省略表达在明确承接上一轮知识问答时，选 KNOWLEDGE，补全主题后检索。"
    "例如上一轮是逾期催收，‘核销以后呢’应检索贷款核销后的追索要求。"
    "不要把金额统计等其他任务拼入检索词。"
    "仅告知以后、日常习惯、回答详略、风格或展示单位等个人偏好选 PREFERENCE。"
    "若同一条还要求查数据、查制度、答具体问题，仅返回该业务动作，系统会独立提取偏好。"
    "‘用元显示转出本金’是本轮查询，选 OUT_PRINCIPAL。"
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
    response = request_completion(prompt, _INSTRUCTION, json_mode=True, max_tokens=1400)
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
    loan = result.get("loan_query")
    args = {}
    if isinstance(loan, dict) and actions[0] in {"LOAN_APPLICATIONS", "LOAN_CONTRACTS"}:
        for key in ("name", "customer_id", "apply_id", "contract_id", "amount", "method"):
            value = str(loan.get(key, "")).strip()
            if value and len(value) <= 64 and value in question:
                args[key] = value
        index = str(loan.get("previous_index", ""))
        if index.isascii() and index.isdigit() and 1 <= len(index) <= 3:
            args["previous_index"] = int(index)
    return {
        **response.trace(),
        "actions": actions,
        "loan_query": args,
        "workbook_query": {k: v[:200] for k, v in workbook.items()
                           if k in {"file","sheet","operation","field","filter_field","equals"}
                           and isinstance(v, str)} if isinstance(workbook, dict)
                           and "WORKBOOK_QUERY" in actions else {},
        "knowledge_query": query.strip()[:500] if isinstance(query, str) and "KNOWLEDGE" in actions else "",
    }
