package com.ledgerpilot.monitor;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.agent.AgentClient;
import com.ledgerpilot.common.*;
import com.ledgerpilot.memory.MemoryGuard;
import com.ledgerpilot.query.Published;
import com.ledgerpilot.security.Access;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class MonitorStore {
  private final JdbcTemplate db;
  private final AgentClient model;

  public MonitorStore(JdbcTemplate db, AgentClient model) {
    this.db = db;
    this.model = model;
  }

  public List<Map<String, Object>> frames(UUID scope, int rev, String org) {
    return db.query(
        """
        select phase,system_code,org,observed_at,facts::text from monitor_frame
        where scope_id=? and revision=? and (?='ALL' or org=?) order by observed_at,org,system_code
        """,
        (r, n) ->
            Map.of(
                "phase",
                r.getString(1),
                "system",
                r.getString(2),
                "org",
                r.getString(3),
                "at",
                r.getTimestamp(4).toLocalDateTime(),
                "facts",
                Json.parse(r.getString(5))),
        scope,
        rev,
        org,
        org);
  }

  public List<Map<String, Object>> issues(UUID scope, int rev, String org) {
    return db.query(
        """
        select i.id,i.finding_key,i.evidence::text,i.state,i.analysis::text,i.analyzed_at
        from monitor_incident i where scope_id=? and revision=? and (?='ALL' or org=?)
        order by phase,org,system_code,finding_key
        """,
        (r, n) -> {
          Map<String, Object> issue = new LinkedHashMap<>();
          issue.put("id", r.getObject(1));
          issue.put("target", r.getString(2));
          issue.put("evidence", Json.parse(r.getString(3)));
          issue.put("state", r.getString(4));
          if (r.getString(5) != null) {
            issue.put("analysis", Json.parse(r.getString(5)));
            issue.put("analyzedAt", r.getTimestamp(6).toInstant());
          }
          return issue;
        },
        scope,
        rev,
        org,
        org);
  }

  public Map<String, Object> report(Published run, String user) {
    String org = Access.org(user);
    var alerts = issues(run.scopeId(), run.revision(), org);
    var result = new LinkedHashMap<String, Object>();
    result.put("frames", frames(run.scopeId(), run.revision(), org));
    result.put("incidentCount", alerts.size());
    if (!user.equals("U-HQ-SUM")) result.put("incidents", alerts);
    return result;
  }

  public JsonNode follow(Map<String, Object> item, String question) {
    if (question == null
        || question.isBlank()
        || question.length() > 500
        || MemoryGuard.sensitive(question)
        || MemoryGuard.unsafeInstruction(question))
      throw Problem.invalid("请填写 1 至 500 字的核查问题，不含凭据、个人识别号码或操作指令");
    JsonNode prev = (JsonNode) item.get("analysis");
    String context =
        prev == null
            ? ""
            : prev.path("cause").asText()
                + " "
                + prev.path("impact").asText()
                + " "
                + prev.path("nextCheck").asText();
    return model.request(
        "monitor/analyze",
        Map.of(
            "question", question.strip(), "evidence", item.get("evidence"), "previous", context));
  }

  public Object investigate(Published run, String owner, String target, String question) {
    var issue =
        issues(run.scopeId(), run.revision(), Access.org(owner)).stream()
            .filter(m -> target.equals(m.get("target")))
            .findFirst()
            .orElseThrow(Problem::missing);
    var result = follow(issue, question);
    var evidence = ((JsonNode) issue.get("evidence")).path("fault");
    return Map.of(
        "grade",
        "可能原因",
        "model",
        result.path("model").asText(),
        "requestId",
        result.path("requestId").asText(),
        "suggested",
        result.path("cause").asText() + " " + result.path("nextCheck").asText(),
        "limits",
        List.of(result.path("impact").asText()),
        "evidence",
        evidence.path("records"),
        "statement",
        evidence.path("code"),
        "tools",
        List.of("monitor_incident"));
  }
}
