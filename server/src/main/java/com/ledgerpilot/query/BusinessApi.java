package com.ledgerpilot.query;

import static com.ledgerpilot.query.Published.visible;

import com.ledgerpilot.common.*;
import com.ledgerpilot.ingestion.CollectionQueue;
import com.ledgerpilot.security.Access;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class BusinessApi {
  private final Access auth;
  private final RunStore runs;
  private final TraceService trace;
  private final CollectionQueue collector;
  private final JdbcTemplate db;

  public BusinessApi(
      Access auth, RunStore runs, TraceService trace, CollectionQueue collector, JdbcTemplate db) {
    this.auth = auth;
    this.runs = runs;
    this.trace = trace;
    this.collector = collector;
    this.db = db;
  }

  @GetMapping("/reconciliation/runs")
  public Object recent() {
    auth.data();
    return runs.recent(60).stream().map(r -> r.summary(auth.user())).toList();
  }

  @GetMapping("/reconciliation/runs/{id}")
  public Object run(@PathVariable UUID id) {
    auth.data();
    return runs.get(id).summary(auth.user());
  }

  @GetMapping("/differences")
  public Object differences(@RequestParam UUID runId) {
    auth.detail();
    return runs.get(runId).issues(Access.org(auth.user()));
  }

  @GetMapping("/trace/{kind}/{id}")
  public Object trace(
      @PathVariable String kind, @PathVariable String id, @RequestParam UUID snapshotId) {
    auth.detail();
    return trace.trace(runs.get(snapshotId), Access.org(auth.user()), kind, id);
  }

  @GetMapping("/monitor/signals")
  public Object monitor() {
    auth.require("SZ", "GZ", "HQ-INV", "OPS", "SOURCE");
    var rows =
        db.queryForList(
            "select id,day,state,reason,current_revision as revision,updated_at from scope order by"
                + " updated_at desc limit 60");
    var signals =
        db.queryForList(
            """
            select id,scope_id,signal,opened_at,observed_at,occurrences from signal_episode
            where closed_at is null order by opened_at desc limit 60
            """);
    return Map.of("health", collector.health(), "scopes", rows, "signals", signals);
  }

  @GetMapping("/deliveries")
  public Object deliveries(@RequestParam UUID scopeId) {
    auth.require("SZ", "GZ", "HQ-INV", "OPS");
    String org = auth.user().equals("U-OPS") ? "ALL" : Access.org(auth.user());
    return db.queryForList(
        """
        select source,org,revision,declared_n,digest,received_at
        from delivery where scope_id=? and (org=? or ?='ALL') order by source,org,revision desc
        """,
        scopeId,
        org,
        org);
  }

  @GetMapping("/metrics")
  public Object metrics() {
    auth.data();
    return List.of(
        "OUT_PRINCIPAL",
        "IN_PRINCIPAL",
        "NET_PRINCIPAL",
        "FEE_GROSS",
        "FEE_RETURN",
        "FEE_NET",
        "GL_POSTED_CREDIT",
        "TX_DIFF_RATE");
  }

  public record Query(
      UUID snapshotId,
      String org,
      String objectCode,
      String metricCode,
      String key,
      RowFilter filter) {
    public Query(UUID snapshotId, String org, String objectCode, String metricCode, String key) {
      this(snapshotId, org, objectCode, metricCode, key, null);
    }
  }

  public Object exportRows(Query q) {
    return execute(q, 10001);
  }

  public Object execute(Query q) {
    return execute(q, 100);
  }

  private Object execute(Query q, int limit) {
    auth.data();
    String org = Objects.requireNonNullElse(q.org(), Access.org(auth.user()));
    auth.orgScope(org);
    if (!Set.of("SZ", "GZ", "ALL").contains(org)
        || q.snapshotId() == null
        || (q.metricCode() == null) == (q.objectCode() == null))
      throw Problem.invalid("需要快照及明确的单个查询口径");
    var run = runs.get(q.snapshotId());
    if (q.metricCode() != null) {
      if (q.key() != null || q.filter() != null) throw Problem.invalid("指标不接受明细筛选");
      return aggregate(run, org, q.metricCode());
    }
    auth.detail();
    var b = run.batch();
    List<?> rows =
        switch (q.objectCode()) {
          case "CORE", "LOAN" ->
              b.events().stream()
                  .filter(e -> e.loan() == "LOAN".equals(q.objectCode()))
                  .filter(e -> visible(org, e.from()) || visible(org, e.to()))
                  .map(e -> TraceService.eventView(e, org))
                  .toList();
          case "ACC" -> b.entries().stream().filter(e -> visible(org, e.bucket().org())).toList();
          case "GL" -> b.lines().stream().filter(e -> visible(org, e.bucket().org())).toList();
          case "RECEIVE" -> b.receives().stream().filter(e -> visible(org, e.org())).toList();
          default -> throw Problem.invalid("业务对象未发布");
        };
    return rows.stream()
        .filter(x -> q.key() == null || q.key().isBlank() || match(x, q.key()))
        .filter(x -> q.filter() == null || q.filter().accepts(x))
        .limit(limit)
        .toList();
  }

  private boolean match(Object value, String key) {
    var row = Json.MAPPER.valueToTree(value);
    for (String field :
        List.of(
            "id",
            "eventId",
            "org",
            "from",
            "to",
            "kind",
            "state",
            "status",
            "journal",
            "token",
            "receiveId",
            "role")) if (key.equals(row.path(field).asText())) return true;
    for (String field : List.of("org", "account", "side", "day"))
      if (key.equals(row.path("bucket").path(field).asText())) return true;
    return false;
  }

  @PostMapping("/queries")
  public Object query(@RequestBody Query q) {
    return execute(q);
  }

  private Object aggregate(Published run, String org, String metric) {
    if (metric.equals("TX_DIFF_RATE")) {
      var ids =
          run.batch().events().stream()
              .filter(
                  e ->
                      e.kind().name().equals("TRANSFER")
                          && e.success()
                          && e.day().equals(run.batch().day())
                          && visible(org, e.from()))
              .map(e -> e.id())
              .toList();
      long n =
          run.issues(org).stream()
              .filter(f -> f.verdict().name().equals("DIFFERENCE"))
              .map(f -> f.root())
              .filter(Objects::nonNull)
              .filter(ids::contains)
              .distinct()
              .count();
      return Map.of(
          "numerator",
          n,
          "denominator",
          ids.size(),
          "unit",
          "比例",
          "value",
          ids.isEmpty() ? "不适用" : String.format(Locale.ROOT, "%.2f%%", n * 100.0 / ids.size()));
    }
    long value =
        metric.equals("GL_POSTED_CREDIT")
            ? run.batch().lines().stream()
                .filter(
                    l ->
                        l.status().name().equals("POSTED")
                            && l.bucket().side().name().equals("C")
                            && visible(org, l.bucket().org()))
                .mapToLong(l -> l.fen())
                .reduce(0, Math::addExact)
            : run.metric(metric, org);
    return Map.of("metric", metric, "org", org, "unit", "分", "value", Long.toString(value));
  }

  @GetMapping("/notifications")
  public Object notices() {
    return db.queryForList(
        "select id,message,read_at,created_at from notice where owner=? order by created_at desc"
            + " limit 80",
        auth.user());
  }

  @PostMapping("/notifications/{id}/read")
  public Object read(@PathVariable UUID id) {
    if (db.update("update notice set read_at=now() where id=? and owner=?", id, auth.user()) != 1)
      throw Problem.missing();
    return Map.of("id", id);
  }

  @GetMapping("/audit")
  public Object audits() {
    auth.require("AUDIT");
    return db.queryForList("select * from audit_event order by created_at desc limit 100");
  }
}
