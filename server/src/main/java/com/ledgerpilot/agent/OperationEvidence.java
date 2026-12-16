package com.ledgerpilot.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.common.Json;
import com.ledgerpilot.query.Published;
import com.ledgerpilot.reconciliation.model.Ledger.Finding;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** V1.1 5.7.3 / T20. Time proximity or an alert alone never establishes causation. */
@Service
class OperationEvidence {
  private final JdbcTemplate db;

  OperationEvidence(JdbcTemplate db) {
    this.db = db;
  }

  private static final Map<String, String> UNKNOWN = Map.of("status", "无可独立确认根因的关联记录");

  Map<String, String> lookup(Published run, Finding f) {
    if (!Set.of("DUP_RECEIVE", "MISSING_RECEIVE").contains(f.code())) return UNKNOWN;
    var sends = records(run, f, "CORE", 1);
    var operations = records(run, f, "ACC", run.revision());
    if (sends.size() != 1 || operations.size() != 1) return UNKNOWN;
    JsonNode send = sends.getFirst(), op = operations.getFirst();
    if (!"SINGLE_SUBMISSION".equals(send.path("kind").asText())
        || !send.path("id").asText().equals(op.path("source").asText())) return UNKNOWN;
    var receives =
        run.batch().receives().stream()
            .filter(x -> x.eventId().equals(f.key()) && x.accepted())
            .map(x -> x.id())
            .sorted()
            .toList();
    String refs = "核心提交 " + send.path("id").asText() + " · 接口记录 " + op.path("id").asText();
    if ("DUP_RECEIVE".equals(f.code())
        && "RETRY_ACCEPTED".equals(op.path("kind").asText())
        && receives.size() == 2
        && receives.equals(
            java.util.stream.Stream.of(op.path("first").asText(), op.path("retry").asText())
                .sorted()
                .toList())) {
      return Map.of("ref", refs, "proof", "RETRY_ACCEPTED");
    }
    if ("MISSING_RECEIVE".equals(f.code())
        && "SKIPPED".equals(op.path("kind").asText())
        && receives.isEmpty()) return Map.of("ref", refs, "proof", "SKIPPED");
    return UNKNOWN;
  }

  private List<JsonNode> records(Published run, Finding f, String system, int revision) {
    var records =
        db.queryForList(
            """
            select item::text from delivery d
            cross join lateral jsonb_array_elements(d.payload->'rows'->'operations') item
            where d.scope_id=? and d.org=? and d.source=? and d.revision=? and item->>'eventId'=?
            """,
            String.class,
            run.scopeId(),
            f.org(),
            system,
            revision,
            f.key());
    return records.stream().map(Json::parse).toList();
  }
}
