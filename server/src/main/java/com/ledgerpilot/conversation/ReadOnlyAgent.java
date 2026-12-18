package com.ledgerpilot.conversation;

import static com.ledgerpilot.conversation.AgentTurn.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.agent.AgentClient;
import com.ledgerpilot.common.*;
import com.ledgerpilot.files.CreditTools;
import com.ledgerpilot.security.Access;
import java.util.*;
import org.springframework.stereotype.Service;

/** §5.6 One observation / decision loop for credit, policy, monitoring and reconciliation. */
@Service
final class ReadOnlyAgent {
  private final AgentClient agent;
  private final CreditTools tools;
  private final Access access;
  private final PolicyTool policies;
  private final OperationalTools operations;

  ReadOnlyAgent(
      AgentClient agent,
      CreditTools tools,
      Access access,
      PolicyTool policies,
      OperationalTools operations) {
    this.agent = agent;
    this.tools = tools;
    this.access = access;
    this.policies = policies;
    this.operations = operations;
  }

  Documents.Item project(Documents.Item item) {
    return policies.project(item);
  }

  private String intent(Map<String, Object> body) {
    return Objects.toString(body.get("intentRequestId"), "");
  }

  String answer(
      boolean contracts,
      String question,
      JsonNode args,
      List<Documents.Item> history,
      String selection,
      ConversationContext context,
      Map<String, Object> body) {
    access.detail();
    var first = tools.lookup(contracts, question, args, history, selection, body);
    if (first.rows().isEmpty() && body.containsKey("choice")) return first.summary();
    var turn = new AgentTurn(body, question);
    turn.credit(contracts ? "contracts" : "applications", first, intent(body));
    body.put("loanOrg", Access.org(access.user()));
    if (first.count() == 1) {
      if (needsPolicy(question))
        turn.required.addAll(List.of("applications", "approvals", "knowledge"));
      else if (question.matches("(?s).*(?:为什么|为何|降额原因|审批意见|审批过程|审批经过).*"))
        turn.required.addAll(List.of("applications", "approvals"));
    }
    if (access.canMonitor()
        && (asksReconciliation(question)
            || question.matches("(?s).*(?:运行监测|系统运行|业务系统|总账).*(?:告警|延迟|异常|状态|运行|情况|监测).*"))) {
      turn.required.add("monitor");
      if (access.canReadData() && asksReconciliation(question)) turn.required.add("reconcile");
    }
    return run(turn, history, context);
  }

  private static boolean asksReconciliation(String q) {
    return q.matches("(?s).*(?:对账|账务差异|账务核对|账务影响|影响.{0,4}账务|账务是否对齐).*")
        && !q.matches("(?s).*(?:不要|不用|无需|别).{0,6}(?:对账|账务核对).*");
  }

  private static boolean needsPolicy(String q) {
    return q.matches("(?s).*(?:合规|违规|制度|知识库|符合.*(?:规定|规范|要求|政策)|按.*(?:规定|规则|规范|政策)|政策依据|审批依据).*")
        && !q.matches("(?s).*(?:不要|不用|无需|别).{0,6}(?:制度|知识库|规定|合规).*");
  }

  String operations(
      List<BusinessIntent> actions,
      String q,
      List<Documents.Item> history,
      ConversationContext context,
      Map<String, Object> body,
      String accounting) {
    var turn = new AgentTurn(body, q);
    if (accounting == null) {
      var reading = operations.monitor(q, history, body, null);
      if (reading.day() == null) return reading.text();
      turn.operation("monitor", reading, intent(body));
    } else {
      if (!(body.get("runId") instanceof UUID id)) return accounting;
      turn.operation(
          "reconcile", operations.selected(id, (String) body.get("org"), accounting), intent(body));
    }
    if (access.canReadDetail() && (needsPolicy(q) || actions.contains(BusinessIntent.KNOWLEDGE)))
      turn.required.add("knowledge");
    if (access.canMonitor() && actions.contains(BusinessIntent.MONITOR))
      turn.required.add("monitor");
    if (access.canReadData()
        && (actions.contains(BusinessIntent.DIFFERENCES) || asksReconciliation(q)))
      turn.required.add("reconcile");
    return run(turn, history, context);
  }

  private String run(AgentTurn turn, List<Documents.Item> history, ConversationContext context) {
    String feedback = "";
    for (int attempt = 0; attempt < MAX_READS + 3; attempt++) {
      if (!access.current(access.user(), access.epoch())) throw Problem.denied();
      var options = turn.available(access);
      var missing = turn.required.stream().filter(t -> !turn.has(t)).toList();
      if (!missing.isEmpty() && options.isEmpty()) return turn.fallback();
      JsonNode decision;
      try {
        decision =
            agent.request(
                "conversation/step",
                Map.of(
                    "question",
                    turn.question,
                    "recent",
                    context.recent(),
                    "memories",
                    context.memories(),
                    "observations",
                    turn.observations,
                    "available",
                    options,
                    "required",
                    missing,
                    "feedback",
                    feedback));
      } catch (Problem failure) {
        if (failure.status != 503) throw failure;
        break;
      }
      if (!access.current(access.user(), access.epoch())) throw Problem.denied();
      String action = decision.path("action").asText();
      String requestId = decision.path("requestId").asText("");
      if (action.equals("finish") && missing.isEmpty()) {
        var answer = finish(turn, decision, requestId);
        if (answer != null) return answer;
      }
      var option = new Option(action, decision.path("target").asText());
      if (options.contains(option)
          && execute(turn, option, decision.path("query").asText("").strip(), requestId, history)) {
        feedback = "";
        continue;
      }
      if (!feedback.isEmpty()) break;
      feedback = "请按 available 补齐 required 的证据，先查关联申请和审批再查审批制度。只引用本轮真实编号、金额与原文。";
    }
    return turn.fallback();
  }

  private boolean execute(
      AgentTurn turn, Option option, String query, String request, List<Documents.Item> history) {
    var id = option.target();
    var action = option.action();
    var anchor = turn.evidence.get(id);
    switch (action) {
      case "knowledge" -> {
        access.detail();
        if (!PolicyTool.validQuery(query)
            || turn.containsCustomerName(query)
            || !turn.queries.add(id + ":" + query.replaceAll("\\s+", ""))) return false;
        var ops = turn.operational.get(id);
        var date = ops == null ? PolicyTool.approvalDay(turn.approvals(id)) : ops.day();
        try {
          turn.policy(id, policies.search(query, date, ops == null), request);
        } catch (Problem e) {
          if (e.status != 503) throw e;
          turn.policy(id, new PolicyTool.Search("制度检索暂不可用，无法据此判断是否合规。", List.of(), true), request);
        }
      }
      case "monitor" ->
          turn.operation(
              action,
              operations.monitor(turn.question, history, turn.body, turn.operational.get(id)),
              request);
      case "reconcile" ->
          turn.operation(action, operations.reconcile(turn.operational.get(id)), request);
      default -> {
        if (!CREDIT.contains(action)) return false;
        access.detail();
        turn.mark(action, anchor);
        turn.credit(action, tools.follow(action, anchor), request);
      }
    }
    return true;
  }

  private String finish(AgentTurn turn, JsonNode decision, String request) {
    var refs = decision.path("refs").valueStream().map(JsonNode::asText).distinct().toList();
    if (decision.path("policyMissing").asBoolean(false)) {
      if (turn.credit()
          || !turn.has("knowledge")
          || turn.operational.isEmpty()
          || !turn.operational.keySet().equals(new HashSet<>(refs))) return null;
      // A policy abstention can only display verified operational facts.
      var facts = turn.operational.values().stream().map(OperationalTools.Reading::text).toList();
      turn.body.put("replyModel", decision.path("model").asText());
      turn.body.put("replyRequestId", request);
      return String.join("\n", facts) + "\n本次知识库检索未找到直接适用的处置条款，无法据此给出制度要求的处理步骤。";
    }
    String text = decision.path("answer").asText().strip();
    if (text.isEmpty()
        || !turn.evidence.keySet().containsAll(refs)
        || refs.isEmpty() && !turn.evidence.isEmpty()) return null;
    var loanRefs = refs.stream().filter(id -> CREDIT.contains(turn.tool(id))).toList();
    if (turn.credit() && !turn.evidence.isEmpty() && loanRefs.isEmpty()) return null;
    if (!turn.operational.keySet().stream().allMatch(refs::contains)) return null;
    var cited = new LinkedHashMap<String, PolicyTool.Citation>();
    for (var id : refs) if (turn.citations.containsKey(id)) cited.put(id, turn.citations.get(id));
    if (!turn.citesPolicies(refs)) return null;
    if (turn.credit() && turn.required.contains("approvals")) {
      for (String tool : CREDIT) {
        if (turn.observations.stream().anyMatch(o -> o.tool().equals(tool) && !o.rows().isEmpty())
            && loanRefs.stream().noneMatch(id -> turn.tool(id).equals(tool))) return null;
      }
    }
    if (turn.notices.keySet().stream().anyMatch(id -> turn.tool(id).equals("applications"))
        && unsupportedVerdict(text)) return null;
    if (!cited.isEmpty()) turn.body.put("policyRefs", cited);
    if (turn.credit()) turn.body.put("loanRefs", loanRefs);
    turn.body.put("replyModel", decision.path("model").asText());
    turn.body.put("replyRequestId", request);
    if (turn.credit() && !turn.operational.isEmpty()) text += "\n运行监测与信贷来自独立数据源，无法据此认定该笔贷款已入账。";
    for (var notice : turn.notices.values()) {
      if (text.contains(notice)) continue;
      if (notice.contains("无法判断审批当日是否合规")
          && text.matches("(?s).*(?:无法|不能|不足以).{0,8}(?:判断|判定|确认|认定).{0,45}(?:合规|符合).*")
          && (turn.citations.isEmpty() || text.contains("仅供参考"))) continue;
      text += "\n" + notice;
    }
    return text;
  }

  private static boolean unsupportedVerdict(String text) {
    for (String clause : text.split("[。！；，,\\n]")) {
      if (clause.matches(".*(?:无法|不能|不足以|难以|尚不能|是否|未能|缺少|缺乏).*")) continue;
      if (clause.matches(".*(?:合规|违规|符合.{0,16}(?:规定|制度|要求|规范|政策)|违反.{0,16}(?:规定|制度|要求|规范|政策)).*"))
        return true;
    }
    return false;
  }
}
