package com.ledgerpilot.ingestion;

import static com.ledgerpilot.common.Json.*;

import com.ledgerpilot.reconciliation.Reconciler;
import com.ledgerpilot.reconciliation.model.Ledger.Report;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** All inputs, immutable result, alerts and publication pointer commit together (§4.3). */
@Service
public class Publisher {
  private final JdbcTemplate db;
  private final com.ledgerpilot.monitor.BusinessMonitor monitor;
  private final Reconciler engine = new Reconciler();
  private final com.ledgerpilot.monitor.SignalEpisodes signals;

  Publisher(
      JdbcTemplate db,
      com.ledgerpilot.monitor.SignalEpisodes signals,
      com.ledgerpilot.monitor.BusinessMonitor monitor) {
    this.monitor = monitor;
    this.db = db;
    this.signals = signals;
  }

  @Transactional
  public void accept(Packet head, Map<String, Packet> packets, String verification) {
    UUID id = head.scope();
    int revision = packets.values().stream().mapToInt(Packet::revision).max().orElse(1);
    db.update(
        "insert into scope(id,day,scenario,state) values(?,?,?,'PLANNED') on conflict do nothing",
        id,
        head.day(),
        head.scenario());
    int old =
        db.queryForObject(
            "select current_revision from scope where id=? for update", Integer.class, id);
    if (old > revision) return;
    for (var p : packets.values())
      if (!save(p)) {
        blocked(id, "BLOCKED_INPUT", List.of(p.key() + " 同版内容冲突"));
        return;
      }
    if (Set.of("WAITING_DATA", "BLOCKED_INPUT").contains(verification)) {
      blocked(id, verification, List.of("CORE/SZ 必需核查源缺失或不一致"));
      return;
    }
    if ("WARNING".equals(verification))
      db.update(
          "insert into notice(owner,cause,message) values('U-OPS',?,?) on conflict do nothing",
          id + ":verify:" + revision,
          id.toString().substring(0, 8) + " · 可选核查源不一致，仅使用权威源");
    var gate = Gate.assess(packets);
    if (!"READY".equals(gate.state())) {
      blocked(id, gate.state(), gate.gaps());
      return;
    }
    if (head.dual()) {
      var missing = monitor.observe(packets);
      if (!missing.isEmpty()) {
        blocked(id, "WAITING_DATA", missing);
        return;
      }
    }
    signals.observe(id, "PUBLISHED", "");
    if (old == revision) {
      db.update(
          "update scope set state='PUBLISHED',reason='',missing='[]' where id=? and"
              + " state<>'PUBLISHED'",
          id);
      return;
    }
    var snapshot = Gate.assemble(packets);
    var result = engine.run(snapshot);
    if (head.dual()) monitor.accounting(packets, result);
    String content = write(snapshot);
    Map<String, String> comparison = Map.of();
    if (old > 0) {
      var last =
          db.queryForObject(
              "select report::text from recon_run where scope_id=? and revision=?",
              String.class,
              id,
              old);
      comparison = engine.compare(read(last, Report.class), result, true, true);
    }
    UUID run = UUID.randomUUID();
    int inserted =
        db.update(
            """
            insert into recon_run(id,scope_id,revision,snapshot,report,comparison,digest)
            values(?,?,?,?::jsonb,?::jsonb,?::jsonb,?) on conflict do nothing
            """,
            run,
            id,
            revision,
            content,
            write(result),
            write(comparison),
            // Day-only corrections can preserve accounting rows. Include delivery facts and
            // version in the upload digest so a restored prior state can also be published.
            head.scenario().startsWith("DUAL_XLSX_") ? hash(write(packets)) : hash(content));
    if (inserted == 0) return;
    db.update(
        "update scope set"
            + " current_revision=?,state='PUBLISHED',reason='',missing='[]',updated_at=now() where"
            + " id=?",
        revision,
        id);
    String message = head.day() + " · P-ALL " + (old > 0 ? "自动复对" : "日终核对") + "已发布";
    signals.publish(id, revision, message);
  }

  private boolean save(Packet p) {
    String body = write(p), digest = hash(body);
    db.update(
        """
        insert into delivery(scope_id,revision,source,org,declared_n,digest,payload)
        values(?,?,?,?,?,?,?::jsonb) on conflict do nothing
        """,
        p.scope(),
        p.revision(),
        p.system(),
        p.org(),
        p.count(),
        digest,
        body);
    return digest.equals(
        db.queryForObject(
            """
            select digest from delivery where scope_id=? and revision=? and source=? and org=?
            """,
            String.class,
            p.scope(),
            p.revision(),
            p.system(),
            p.org()));
  }

  @Transactional
  public void blocked(UUID id, String state, List<String> gaps) {
    String reason =
        switch (state) {
          case "WAITING_DATA" -> "方案仍有数据未交付";
          case "WAITING_DEPENDENCY" -> "下游未覆盖最新来源版本";
          default -> "来源载体未通过校验";
        };
    db.update(
        "update scope set state=?,reason=?,missing=?::jsonb,updated_at=now() where id=? and"
            + " (state<>? or missing<>?::jsonb)",
        state,
        reason,
        write(gaps),
        id,
        state,
        write(gaps));
    signals.observe(id, state, reason);
  }
}
