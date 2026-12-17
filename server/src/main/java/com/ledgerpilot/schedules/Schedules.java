package com.ledgerpilot.schedules;

import com.ledgerpilot.common.*;
import com.ledgerpilot.query.RunStore;
import com.ledgerpilot.reports.ReportApi;
import com.ledgerpilot.security.Access;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

// Retired from the assistant workspace. Keep archived records intact.
@org.springframework.context.annotation.Profile("legacy-personal")
@RestController
@RequestMapping("/api/v1/schedules")
public class Schedules {
  private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
  private final JdbcTemplate db;
  private final Access auth;
  private final RunStore runs;
  private final Documents docs;
  private final ReportApi reports;

  public Schedules(JdbcTemplate db, Access auth, RunStore runs, Documents docs, ReportApi reports) {
    this.db = db;
    this.auth = auth;
    this.runs = runs;
    this.docs = docs;
    this.reports = reports;
  }

  record Plan(
      String title,
      String type,
      LocalTime time,
      String recurrence,
      UUID scopeId,
      String cronOrText) {}

  record Confirmation(UUID previewId, String digest) {}

  record Edit(String action) {}

  @PostMapping("/preview")
  Object preview(@RequestBody Plan input) {
    auth.data();
    var p = input.cronOrText == null ? input : ScheduleText.parse(input.cronOrText, input.scopeId);
    if (p.type == null
        || p.recurrence == null
        || p.time == null
        || p.scopeId == null
        || !Set.of("CHECK", "REPORT", "ALERT", "QUERY").contains(p.type)
        || !Set.of("ONCE", "DAILY", "WEEKLY", "BUSINESS_DAY").contains(p.recurrence))
      throw Problem.invalid("不允许创建此任务");
    if (!db.queryForObject(
        "select exists(select 1 from scope where id=?)", Boolean.class, p.scopeId))
      throw Problem.missing();
    var now = ZonedDateTime.now(ZONE);
    var next = now.with(p.time).withNano(0);
    if (!next.isAfter(now)) next = next.plusDays(1);
    if (p.recurrence.equals("BUSINESS_DAY"))
      while (next.getDayOfWeek().getValue() > 5) next = next.plusDays(1);
    var payload =
        Map.of(
            "plan", p, "nextAt", next.toInstant(), "epoch", auth.epoch(), "timezone", ZONE.getId());
    var item = docs.create("PREVIEW", auth.user(), "SELF", "PENDING", p.title, payload, 1);
    return Map.of(
        "previewId", item.id(), "digest", Json.hash(Json.write(item.body())), "summary", payload);
  }

  @PostMapping
  @Transactional
  public Object create(@RequestBody Confirmation confirm) {
    auth.data();
    var item = docs.own("PREVIEW", confirm.previewId, auth.user());
    if (item.body().path("epoch").asLong() != auth.epoch()) throw Problem.denied();
    if (item.updatedAt().plusSeconds(300).isBefore(Instant.now())
        || !item.state().equals("PENDING")
        || !Json.hash(Json.write(item.body())).equals(confirm.digest))
      throw Problem.conflict("预览已失效，请重新确认");
    docs.update(item, auth.user(), item.title(), "CONFIRMED", item.body());
    return docs.create("SCHEDULE", auth.user(), "SELF", "ACTIVE", item.title(), item.body(), 0);
  }

  @GetMapping
  Object list() {
    auth.data();
    return docs.list("SCHEDULE", auth.user());
  }

  @GetMapping("/{id}/fires")
  Object fires(@PathVariable UUID id) {
    auth.data();
    docs.own("SCHEDULE", id, auth.user());
    return db.queryForList(
        "select * from schedule_fire where schedule_id=? order by scheduled_at desc limit 100", id);
  }

  @PatchMapping("/{id}")
  Object edit(
      @PathVariable UUID id, @RequestBody Edit change, @RequestHeader("If-Match") int version) {
    auth.data();
    var item = docs.own("SCHEDULE", id, auth.user());
    if (item.rev() != version) throw new Problem(412, "VERSION_MISMATCH", "任务版本已变化");
    if (change.action == null || !Set.of("ACTIVE", "PAUSED").contains(item.state()))
      throw Problem.conflict("任务已结束或授权失效");
    String next =
        switch (change.action) {
          case "RESUME" -> "ACTIVE";
          case "PAUSE" -> "PAUSED";
          case "CANCEL" -> "CANCELLED";
          default -> throw Problem.invalid("不支持的状态");
        };
    var body = (com.fasterxml.jackson.databind.node.ObjectNode) item.body().deepCopy();
    if (next.equals("ACTIVE")) {
      var p = Json.read(body.path("plan").toString(), Plan.class);
      Instant at = Instant.parse(body.path("nextAt").asText());
      if (p.recurrence.equals("ONCE") && at.isBefore(Instant.now()))
        throw Problem.conflict("一次性计划已过期");
      while (at.isBefore(Instant.now())) at = advance(at, p);
      body.put("nextAt", at.toString());
    }
    return docs.update(item, auth.user(), item.title(), next, body);
  }

  private Instant advance(Instant prior, Plan p) {
    var next = prior.atZone(ZONE).plusDays(p.recurrence.equals("WEEKLY") ? 7 : 1);
    if (p.recurrence.equals("BUSINESS_DAY"))
      while (next.getDayOfWeek().getValue() > 5) next = next.plusDays(1);
    return next.toInstant();
  }

  @Scheduled(fixedDelay = 10000)
  @Transactional
  public void trigger() {
    var ids =
        db.queryForList(
            """
            select id from resource where kind='SCHEDULE' and state='ACTIVE'
            and (body->>'nextAt')::timestamptz<=now() limit 20 for update skip locked
            """,
            UUID.class);
    for (var id : ids) fire(docs.get("SCHEDULE", id));
  }

  private void fire(Documents.Item item) {
    var body = (com.fasterxml.jackson.databind.node.ObjectNode) item.body().deepCopy();
    long epoch = body.path("epoch").asLong();
    if (!auth.current(item.owner(), epoch)) {
      docs.update(item, "scheduler", item.title(), "PAUSED_AUTH", body);
      return;
    }
    var plan = Json.read(body.get("plan").toString(), Plan.class);
    Instant at = Instant.parse(body.path("nextAt").asText()), now = Instant.now();
    boolean once = "ONCE".equals(plan.recurrence);
    while (!once && !advance(at, plan).isAfter(now)) {
      db.update(
          "insert into schedule_fire values(?,?,'SKIPPED','仅保留最近一次计划') on conflict do nothing",
          item.id(),
          java.sql.Timestamp.from(at));
      at = advance(at, plan);
    }
    boolean missed = at.plusSeconds(86400).isBefore(now);
    var row =
        db.queryForMap(
            """
select s.state,r.id from scope s left join recon_run r on s.id=r.scope_id and s.current_revision=r.revision where s.id=?
""",
            plan.scopeId);
    boolean ready = "PUBLISHED".equals(row.get("state"));
    boolean waiting = !ready && plan.type.equals("REPORT");
    if (waiting && !missed) {
      db.update(
          "insert into schedule_fire values(?,?,'WAITING_DATA','等待完整快照') on conflict do nothing",
          item.id(),
          java.sql.Timestamp.from(at));
      return;
    }
    String summary = plan.title + " · " + row.get("state");
    int created =
        db.update(
            """
insert into schedule_fire values(?,?,?,?) on conflict(schedule_id,scheduled_at) do update set
state=excluded.state,summary=excluded.summary where schedule_fire.state='WAITING_DATA'
""",
            item.id(),
            java.sql.Timestamp.from(at),
            missed ? (waiting ? "EXPIRED" : "MISSED") : "SUCCEEDED",
            summary);
    if (created != 0 && !missed) deliver(plan, row, item, at, summary, epoch);
    body.put("nextAt", advance(at, plan).toString());
    docs.update(item, "scheduler", item.title(), once ? "FINISHED" : "ACTIVE", body);
  }

  private void deliver(
      Plan plan,
      Map<String, Object> row,
      Documents.Item item,
      Instant at,
      String summary,
      long epoch) {
    UUID id = (UUID) row.get("id");
    if (id != null) {
      var run = runs.get(id);
      if (plan.type.equals("REPORT")) reports.save(run, item.owner(), epoch, item.title());
      if (plan.type.equals("QUERY") && "PUBLISHED".equals(row.get("state")))
        summary += " · 转出本金 " + run.metric("OUT_PRINCIPAL", Access.org(item.owner())) + " 分";
      int count = run.issues(Access.org(item.owner())).size();
      if (plan.type.equals("ALERT") && count == 0 && "PUBLISHED".equals(row.get("state"))) return;
      summary += " · " + count + " 条待关注";
    }
    db.update(
        "insert into notice(owner,cause,message) values(?,?,?) on conflict do nothing",
        item.owner(),
        item.id() + "/" + at,
        summary);
  }
}
