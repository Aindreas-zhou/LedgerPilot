package com.ledgerpilot.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ledgerpilot.agent.AgentClient;
import com.ledgerpilot.common.*;
import com.ledgerpilot.files.CreditTools;
import com.ledgerpilot.security.Access;
import java.util.*;
import org.springframework.stereotype.Service;

/**
 * §5.6. Each read creates evidence and a new set of legal next actions. The model sees
 * observations, never an arbitrary SQL tool, session credentials, or write operations.
 */
@Service
final class ReadOnlyAgent {
  private final AgentClient agent;
  private final CreditTools tools;
  private final Access access;
  private static final int MAX_READS = 4;
  private static final Map<String, String> LABELS =
      Map.of("applications", "查询贷款申请", "contracts", "查询贷款合同", "approvals", "读取审批节点与意见");

  ReadOnlyAgent(AgentClient agent, CreditTools tools, Access access) {
    this.agent = agent;
    this.tools = tools;
    this.access = access;
  }

  record Option(String action, String target) {}

  record Observation(String tool, String summary, int count, List<ObjectNode> rows) {}

  record Step(String label, int count, String requestId) {}

  private static final class Turn {
    final Map<String, ObjectNode> evidence = new LinkedHashMap<>();
    final List<Observation> observations = new ArrayList<>();
    final List<Step> steps = new ArrayList<>();
    final Set<String> visited = new HashSet<>();

    private String key(String action, JsonNode row) {
      return action + ":" + row.path("version").asText() + ":" + row.path("application").asText();
    }

    void accept(String action, CreditTools.Result result, String requestId) {
      List<ObjectNode> rows = new ArrayList<>();
      for (var row : result.rows()) {
        var ref = "E" + (evidence.size() + 1);
        row.put("ref", ref).put("tool", action);
        visited.add(key(action, row));
        evidence.put(ref, row);
        var data = row.deepCopy();
        data.remove(List.of("file", "version", "revision"));
        rows.add(data);
      }
      observations.add(new Observation(action, result.summary(), result.count(), rows));
      steps.add(new Step(LABELS.get(action), result.count(), requestId));
    }

    List<Option> available() {
      if (observations.size() >= MAX_READS) return List.of();
      var options = new ArrayList<Option>();
      Set<String> unique = new HashSet<>();
      for (var row : evidence.values()) {
        if (row.path("application").asText().isBlank()
            || row.path("tool").asText().equals("approvals")) continue;
        for (String tool : List.of("applications", "contracts", "approvals")) {
          if (tool.equals("approvals") && !row.path("tool").asText().equals("applications"))
            continue;
          String key = key(tool, row);
          if (!visited.contains(key) && unique.add(key))
            options.add(new Option(tool, row.path("ref").asText()));
        }
      }
      return options;
    }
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
    var turn = new Turn();
    turn.accept(
        contracts ? "contracts" : "applications",
        first,
        Objects.toString(body.get("intentRequestId"), ""));
    body.put("reactSteps", turn.steps);
    body.put("loanOrg", Access.org(access.user()));
    body.put("loanEvidence", turn.evidence.values());
    body.put("replyMode", "REACT");
    String feedback = "";
    for (int attempt = 0; attempt < MAX_READS + 1; attempt++) {
      if (!access.current(access.user(), access.epoch())) throw Problem.denied();
      var options = turn.available();
      JsonNode decision;
      try {
        decision =
            agent.request(
                "conversation/step",
                Map.of(
                    "question",
                    question,
                    "recent",
                    context.recent(),
                    "memories",
                    context.memories(),
                    "observations",
                    turn.observations,
                    "available",
                    options,
                    "feedback",
                    feedback));
      } catch (Problem failure) {
        if (failure.status != 503) throw failure;
        break;
      }
      String action = decision.path("action").asText();
      String requestId = decision.path("requestId").asText("");
      if (action.equals("finish")) {
        var refs = decision.path("refs").valueStream().map(JsonNode::asText).distinct().toList();
        String text = decision.path("answer").asText().strip();
        if (!text.isEmpty()
            && turn.evidence.keySet().containsAll(refs)
            && (!refs.isEmpty() || turn.evidence.isEmpty())) {
          body.put("loanRefs", refs);
          body.put("replyModel", decision.path("model").asText());
          body.put("replyRequestId", requestId);
          return text;
        }
      }
      var option = new Option(action, decision.path("target").asText());
      if (!options.contains(option)) {
        if (!feedback.isBlank()) break;
        feedback = "上轮未通过校验。询问原因时请先查审批意见。引用实际证据编号和原始数值。无记录时直接返回 summary。";
        continue;
      }
      var anchor = turn.evidence.get(option.target());
      turn.visited.add(turn.key(action, anchor));
      turn.accept(action, tools.follow(action, anchor), requestId);
    }
    if (turn.evidence.isEmpty()) return first.summary();
    return first.summary() + " 模型未能完成本轮分析，可查看下方已核实的记录。";
  }
}
