package com.ledgerpilot.monitor;

import com.ledgerpilot.common.Json;
import com.ledgerpilot.ingestion.Packet;
import com.ledgerpilot.monitor.BusinessChecks.*;
import com.ledgerpilot.reconciliation.model.Ledger.Report;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** §4.3, §5.9. Persist facts and queue analysis in the same transaction as publication. */
@Service
public class BusinessMonitor {
  private final JdbcTemplate db;
  private final BusinessChecks checks;

  public BusinessMonitor(JdbcTemplate db, @Value("${LP_RECEIPT_SECONDS:300}") int threshold) {
    this.db = db;
    checks = new BusinessChecks(threshold);
  }

  public List<String> observe(Map<String, Packet> packets) {
    var gaps = new ArrayList<String>();
    for (var org : List.of("SZ", "GZ")) {
      var gl = packets.get("GL/" + org);
      if (gl.revision() == 1 || gl.scenario().startsWith("DUAL_XLSX_"))
        for (var frame :
            checks.intraday(packets.get("CORE/" + org), packets.get("LOAN/" + org), gl))
          store(gl, frame);
      for (var system : List.of("CORE", "LOAN", "GL")) {
        var p = packets.get(system + "/" + org);
        var end = checks.closing(p);
        store(p, end);
        if (!end.faults().isEmpty()) gaps.add(system + "/" + org);
      }
    }
    return gaps;
  }

  private void store(Packet p, Frame f) {
    int inserted =
        db.update(
            """
            insert into monitor_frame(scope_id,revision,org,phase,system_code,observed_at,facts)
            values(?,?,?,?,?,?,?::jsonb) on conflict do nothing
            """,
            p.scope(),
            p.revision(),
            f.org(),
            f.phase(),
            f.system(),
            p.day().atStartOfDay().plusSeconds(f.second()),
            Json.write(f.facts()));
    if (inserted != 0)
      for (var fault : f.faults())
        record(p, f.system(), f.phase(), fault.code() + "|" + fault.key(), fault);
  }

  public void accounting(Map<String, Packet> packets, Report report) {
    for (var f : report.findings()) {
      String system = BusinessChecks.locate(f, packets);
      Packet p = packets.get(system + "/" + f.org());
      if (p == null) continue;
      var refs = new ArrayList<>(f.evidence());
      if (f.root() != null && !refs.contains(f.root())) refs.add(f.root());
      if (system.equals("GL")) {
        var gl = p.rows();
        for (var line : gl.path("lines"))
          if (line.path("journal").asText().equals(f.key())
              || refs.contains(line.path("id").asText()))
            refs.add(
                line.path("id").asText()
                    + " · "
                    + line.path("status").asText()
                    + " · "
                    + line.path("fen").asText()
                    + "分");
        if (f.code().equals("GL_AMOUNT") || f.code().equals("GL_BUCKET_MISSING")) {
          for (String upstream : List.of("CORE", "LOAN")) {
            var source = packets.get(upstream + "/" + f.org());
            long expected = 0, actual = 0;
            for (var entry : source.rows().path("entries")) {
              var bucket =
                  Json.read(
                      entry.path("bucket").toString(),
                      com.ledgerpilot.reconciliation.model.Ledger.Bucket.class);
              if (!bucket.key().equals(f.key())) continue;
              expected += entry.path("fen").asLong();
              for (var ref : gl.path("actual")) {
                if (!ref.path("entryId").equals(entry.path("id"))) continue;
                for (var line : gl.path("lines"))
                  if (ref.path("target").equals(line.path("token"))) {
                    actual += line.path("fen").asLong();
                    if (entry.path("fen").asLong() != line.path("fen").asLong())
                      refs.add(
                          upstream
                              + " "
                              + entry.path("id").asText()
                              + " "
                              + entry.path("fen").asLong()
                              + "分 → GL "
                              + line.path("id").asText()
                              + " "
                              + line.path("fen").asLong()
                              + "分");
                  }
              }
            }
            if (expected != 0) refs.add(upstream + " 来源 " + expected + " 分，对应总账 " + actual + " 分");
          }
        }
        if (f.code().equals("GL_RECEIPT_MISSING"))
          for (var src : List.of("CORE", "LOAN"))
            for (var s : packets.get(src + "/" + f.org()).rows().path("sends"))
              if (f.key().equals(s.path("event").asText()))
                refs.add(src + " 已发送 " + s.path("id").asText());
      }
      record(
          p,
          system,
          "END",
          f.identity(),
          new Fault(
              f.code(), BusinessChecks.explain(f.code()), f.key(), f.expected(), f.actual(), refs));
    }
  }

  private void record(Packet p, String system, String phase, String key, Fault f) {
    var evidence =
        Map.of(
            "day",
            p.day(),
            "phase",
            phase,
            "system",
            system,
            "org",
            p.org(),
            "revision",
            p.revision(),
            "fault",
            f,
            "unit",
            "金额均为人民币分");
    int n =
        db.update(
            """
insert into monitor_incident(scope_id,revision,org,phase,system_code,finding_key,evidence)
values(?,?,?,?,?,?,?::jsonb) on conflict do nothing
""",
            p.scope(),
            p.revision(),
            p.org(),
            phase,
            system,
            key,
            Json.write(evidence));
    if (n == 0) return;
    String cause =
        "monitor:"
            + p.scope()
            + ":"
            + p.revision()
            + ":"
            + phase
            + ":"
            + system
            + ":"
            + p.org()
            + ":"
            + key;
    String text =
        p.day()
            + " · "
            + (phase.equals("DAY") ? "日间" : "日终")
            + " · "
            + system
            + " · "
            + f.name()
            + "，请查看运行监测";
    for (String user : List.of("U-" + p.org(), "U-HQ-INV", "U-OPS"))
      db.update(
          "insert into notice(owner,cause,message) values(?,?,?) on conflict do nothing",
          user,
          cause,
          text);
  }
}
