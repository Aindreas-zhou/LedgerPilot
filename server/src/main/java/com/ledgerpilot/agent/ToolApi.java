package com.ledgerpilot.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.common.*;
import com.ledgerpilot.query.RunStore;
import com.ledgerpilot.security.Access;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

/** §5.7 MCP stateless JSON-RPC profile. No free-form query or arbitrary resource ID. */
@RestController
class ToolApi {
  private final Delegations tickets;
  private final RunStore runs;
  private final JdbcTemplate db;
  private final OperationEvidence evidence;
  private final com.ledgerpilot.knowledge.KnowledgeIndex knowledge;

  ToolApi(
      Delegations tickets,
      RunStore runs,
      JdbcTemplate db,
      OperationEvidence evidence,
      com.ledgerpilot.knowledge.KnowledgeIndex knowledge) {
    this.knowledge = knowledge;
    this.evidence = evidence;
    this.tickets = tickets;
    this.runs = runs;
    this.db = db;
  }

  @org.springframework.transaction.annotation.Transactional
  @PostMapping("/internal/mcp")
  Object rpc(@RequestHeader("Authorization") String authorization, @RequestBody JsonNode input) {
    if (!authorization.startsWith("Bearer ")) throw Problem.denied();
    var g = tickets.authorize(authorization.substring(7));
    var allowed =
        new ArrayList<>(List.of("get_difference", "trace_event", "get_delivery", "search_policy"));
    if (g.owner().equals("U-HQ-INV")) allowed.add("search_operation_logs");
    Object result =
        switch (input.path("method").asText()) {
          case "initialize" ->
              Map.of(
                  "protocolVersion",
                  "2025-03-26",
                  "capabilities",
                  Map.of("tools", Map.of()),
                  "serverInfo",
                  Map.of("name", "ledgerpilot", "version", "1.1"));
          case "tools/list" ->
              Map.of(
                  "tools",
                  allowed.stream()
                      .map(
                          name ->
                              Map.of(
                                  "name",
                                  name,
                                  "inputSchema",
                                  Map.of(
                                      "type",
                                      "object",
                                      "properties",
                                      Map.of(),
                                      "additionalProperties",
                                      false)))
                      .toList());
          case "tools/call" -> call(input.path("params"), g, allowed);
          default -> throw Problem.denied();
        };
    return Map.of("jsonrpc", "2.0", "id", input.path("id"), "result", result);
  }

  private Object call(JsonNode params, Delegations.Grant g, List<String> allowed) {
    String name = params.path("name").asText();
    if (!allowed.contains(name)
        || !params.path("arguments").isObject()
        || !params.path("arguments").isEmpty()) throw Problem.denied();
    // Serialize against cancellation and replay an already committed tool observation after
    // restart.
    var active =
        db.queryForList(
            "select id from ai_task where id=? and state='RUNNING' and lease_until>now() for"
                + " update",
            UUID.class,
            g.taskId());
    if (active.isEmpty()) throw Problem.denied();
    var prior =
        db.queryForList(
            "select (payload->'result')::text from ai_event where task_id=? and payload->>'tool'=?"
                + " order by seq limit 1",
            String.class,
            g.taskId(),
            name);
    if (!prior.isEmpty()) return response(Json.parse(prior.getFirst()));
    var run = runs.get(g.runId());
    var f =
        run.issues(Access.org(g.owner())).stream()
            .filter(x -> x.identity().equals(g.target()))
            .findFirst()
            .orElseThrow(Problem::missing);
    Map<String, String> data =
        switch (name) {
          case "get_difference" -> Map.of("ref", "差异:" + f.code(), "category", f.code());
          case "trace_event" -> Map.of("ref", "来源记录:" + String.join(",", f.evidence()));
          case "get_delivery" -> Map.of("ref", "快照版本:" + run.revision(), "state", "SEALED");
          case "search_policy" -> {
            String topic =
                switch (f.rule()) {
                  case "R01", "R02" -> "接口接收 业务事件 重试 遗漏";
                  case "R10" -> "退费 手续费 冲正";
                  case "R09" -> "跨行 往来 机构 配对";
                  default -> "会计 核算 总账 凭证";
                };
            var hits = knowledge.search(topic, run.batch().day(), Access.org(g.owner()));
            String source =
                hits.stream()
                    .map(
                        x ->
                            x.id().toString().substring(0, 8)
                                + " v"
                                + x.rev()
                                + " "
                                + x.body().path("locator").asText())
                    .collect(java.util.stream.Collectors.joining("、"));
            yield Map.of(
                "ref",
                "SIM-R1:" + f.rule() + (source.isBlank() ? "" : " · " + source),
                "keywords",
                topic);
          }
          case "search_operation_logs" -> evidence.lookup(run, f);
          default -> throw Problem.denied();
        };
    db.update(
        "insert into ai_event(task_id,kind,payload) values(?,'tool.completed',?::jsonb)",
        g.taskId(),
        Json.write(Map.of("tool", name, "result", data)));
    db.update(
        "insert into audit_event(actor,action,target,decision,trace) values(?,? ,?,'ALLOW',?)",
        g.owner(),
        "MCP",
        name,
        g.taskId().toString());
    return response(data);
  }

  private Object response(Object data) {
    return Map.of(
        "content",
        List.of(Map.of("type", "text", "text", Json.write(data))),
        "structuredContent",
        data);
  }
}
