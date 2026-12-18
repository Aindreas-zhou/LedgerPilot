package com.ledgerpilot.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ledgerpilot.common.Json;
import com.ledgerpilot.files.CreditTools;
import com.ledgerpilot.security.Access;
import java.util.*;

/** §5.6 A bounded, per-request tool registry. Only the server can create usable evidence IDs. */
final class AgentTurn {
  static final int MAX_READS = 8;
  static final List<String> CREDIT = List.of("applications", "contracts", "approvals");
  static final Map<String, String> LABELS =
      Map.of(
          "applications",
          "查询贷款申请",
          "contracts",
          "查询贷款合同",
          "approvals",
          "读取审批节点与意见",
          "monitor",
          "查询业务系统运行监测",
          "reconcile",
          "读取同版账务核对结果",
          "knowledge",
          "检索企业知识库");

  record Option(String action, String target) {}

  record Observation(String tool, String summary, int count, List<ObjectNode> rows) {}

  record Step(String label, int count, String requestId) {}

  final List<Observation> observations = new ArrayList<>();
  final List<Step> steps = new ArrayList<>();
  final Map<String, ObjectNode> evidence = new LinkedHashMap<>();
  final Map<String, PolicyTool.Citation> citations = new LinkedHashMap<>();
  final Map<String, OperationalTools.Reading> operational = new LinkedHashMap<>();
  final Set<String> queries = new HashSet<>();
  private final Set<String> visited = new HashSet<>();
  private final Set<String> historicalTargets = new HashSet<>();
  final Map<String, String> notices = new LinkedHashMap<>();
  final Set<String> required = new LinkedHashSet<>();
  final Map<String, Object> body;
  final String question;

  AgentTurn(Map<String, Object> body, String question) {
    this.body = body;
    this.question = question;
    body.put("reactSteps", steps);
    body.put("replyMode", "REACT");
  }

  private String key(String action, JsonNode row) {
    return action + ":" + row.path("version").asText() + ":" + row.path("application").asText();
  }

  void mark(String action, ObjectNode row) {
    visited.add(key(action, row));
  }

  boolean has(String action) {
    return observations.stream().anyMatch(o -> o.tool.equals(action));
  }

  boolean credit() {
    return CREDIT.contains(observations.getFirst().tool);
  }

  String tool(String ref) {
    return evidence.get(ref).path("tool").asText();
  }

  private String add(String action, ObjectNode row) {
    String ref = "E" + (evidence.size() + 1);
    row.put("ref", ref).put("tool", action);
    evidence.put(ref, row);
    return ref;
  }

  void credit(String action, CreditTools.Result result, String requestId) {
    var rows = new ArrayList<ObjectNode>();
    for (var row : result.rows()) {
      add(action, row);
      mark(action, row);
      var data = row.deepCopy();
      data.remove(List.of("file", "version", "revision"));
      rows.add(data);
    }
    observations.add(new Observation(action, result.summary(), result.count(), rows));
    steps.add(new Step(LABELS.get(action), result.count(), requestId));
    body.put(
        "loanEvidence",
        evidence.values().stream().filter(r -> CREDIT.contains(r.path("tool").asText())).toList());
  }

  void operation(String action, OperationalTools.Reading reading, String requestId) {
    var row = Json.MAPPER.createObjectNode().put("text", reading.text());
    operational.put(add(action, row), reading);
    observations.add(new Observation(action, reading.text(), reading.count(), List.of(row)));
    String label = LABELS.get(action);
    if (action.equals("reconcile") && reading.text().contains("未发布")) label += " · 存在未发布批次";
    steps.add(new Step(label, reading.count(), requestId));
    body.put(
        "operationEvidence",
        operational.values().stream().map(OperationalTools.Reading::text).toList());
  }

  void policy(String target, PolicyTool.Search result, String requestId) {
    var rows = new ArrayList<ObjectNode>();
    for (var match : result.matches()) {
      var row = match.row();
      row.put("target", target);
      citations.put(add("knowledge", row), match.citation());
      rows.add(row);
    }
    if (!result.referenceOnly()) {
      historicalTargets.add(target);
      notices.remove(target);
    } else if (!historicalTargets.contains(target)) {
      notices.put(target, result.summary());
    }
    observations.add(new Observation("knowledge", result.summary(), rows.size(), rows));
    steps.add(new Step("检索企业知识库 · " + result.summary(), rows.size(), requestId));
  }

  List<ObjectNode> approvals(String ref) {
    return evidence.values().stream()
        .filter(
            row ->
                row.path("tool").asText().equals("approvals")
                    && key("approvals", row).equals(key("approvals", evidence.get(ref))))
        .toList();
  }

  // A second search may find the applicable version after a reference-only result.
  boolean citesPolicies(List<String> refs) {
    Set<String> pending = new HashSet<>();
    for (String id : citations.keySet()) pending.add(evidence.get(id).path("target").asText());
    for (String id : refs) {
      var citation = citations.get(id);
      if (citation == null) continue;
      String target = evidence.get(id).path("target").asText();
      if (!citation.referenceOnly() || !historicalTargets.contains(target)) pending.remove(target);
    }
    return pending.isEmpty();
  }

  boolean containsCustomerName(String query) {
    return evidence.values().stream()
        .filter(row -> row.path("tool").asText().equals("applications"))
        .map(row -> row.path("name").asText("").strip())
        .anyMatch(name -> !name.isBlank() && query.contains(name));
  }

  List<Option> available(Access access) {
    if (observations.size() >= MAX_READS || evidence.isEmpty()) return List.of();
    var options = new LinkedHashSet<Option>();
    Set<String> unique = new HashSet<>();
    for (var e : evidence.entrySet()) {
      var id = e.getKey();
      var row = e.getValue();
      var kind = tool(id);
      if (CREDIT.contains(kind)
          && access.canReadDetail()
          && !row.path("application").asText().isBlank()) {
        if (!kind.equals("approvals")) {
          for (String next : CREDIT) {
            if (next.equals("approvals") && !kind.equals("applications")) continue;
            var key = key(next, row);
            if (!visited.contains(key) && unique.add(key)) options.add(new Option(next, id));
          }
        }
        if (kind.equals("applications") && visited.contains(key("approvals", row)))
          offerPolicy(options, id);
      }
      var reading = operational.get(id);
      if (reading == null || reading.day() == null) continue;
      // A monitoring policy must not satisfy a request for the loan's approval policy.
      if (access.canReadDetail()
          && (!credit() || !required.contains("knowledge") || has("knowledge")))
        offerPolicy(options, id);
      if (reading.versions().isEmpty()) continue;
      if (kind.equals("monitor")
          && access.canReadData()
          && !has("reconcile")
          && !question.matches("(?s).*(?:不要|不用|无需|别).{0,6}(?:对账|账务核对).*"))
        options.add(new Option("reconcile", id));
      if (kind.equals("reconcile") && access.canMonitor() && !has("monitor"))
        options.add(new Option("monitor", id));
    }
    // A credit record has no foreign key into simulation runs. Permit independent checks
    // only for explicit requests and never infer a ledger match from a customer or amount.
    if (credit() && access.canMonitor() && !has("monitor") && required.contains("monitor"))
      options.add(new Option("monitor", evidence.keySet().iterator().next()));
    return List.copyOf(options);
  }

  private void offerPolicy(Set<Option> options, String id) {
    if (queries.size() < 2 && !question.matches("(?s).*(?:不要|不用|无需|别).{0,6}(?:制度|知识库|规定|合规).*"))
      options.add(new Option("knowledge", id));
  }

  String fallback() {
    var texts = new ArrayList<String>();
    if (credit()) texts.add(observations.getFirst().summary());
    for (var r : operational.values()) texts.add(r.text());
    texts.addAll(notices.values());
    if (credit() && required.contains("knowledge") && !has("knowledge"))
      texts.add("未取得审批当日的制度依据，无法判断历史合规性。");
    texts.add("模型未完成综合分析，以上仅列出已核实的查询结果。");
    return String.join("\n", texts);
  }
}
