package com.ledgerpilot.reports;

import com.ledgerpilot.common.*;
import com.ledgerpilot.query.*;
import com.ledgerpilot.security.Access;
import java.io.*;
import java.util.*;
import org.apache.commons.csv.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

// Retired from the assistant workspace. Keep archived records intact.
@org.springframework.context.annotation.Profile("legacy-personal")
@RestController
@RequestMapping("/api/v1")
public class ReportApi {
  private final Documents docs;
  private final RunStore runs;
  private final Access auth;
  private final com.ledgerpilot.monitor.MonitorStore monitor;

  public ReportApi(
      Documents docs, RunStore runs, Access auth, com.ledgerpilot.monitor.MonitorStore monitor) {
    this.monitor = monitor;
    this.docs = docs;
    this.runs = runs;
    this.auth = auth;
  }

  public record Request(UUID runId, String title) {}

  @PostMapping("/reports")
  public Object generate(@RequestBody Request request) {
    auth.data();
    return save(runs.get(request.runId), auth.user(), auth.epoch(), request.title);
  }

  public Documents.Item save(Published run, String user, long epoch, String title) {
    var report = new LinkedHashMap<>(run.summary(user));
    report.put("epoch", epoch);
    if (run.batch().dual()) {
      report.put("source", "P-ALL · 核心 + 贷款 → 总账 · SIM-R2");
      report.put("monitor", monitor.report(run, user));
    } else report.put("source", "P-ALL · CORE / ACC / GL · SIM-R1");
    if (!"U-HQ-SUM".equals(user)) report.put("findings", run.issues(Access.org(user)));
    return docs.create("REPORT", user, "SELF", "PUBLISHED", title, report, 0);
  }

  @GetMapping("/reports")
  Object list() {
    auth.data();
    return docs.list("REPORT", auth.user()).stream()
        .filter(x -> x.body().path("epoch").asLong() == auth.epoch())
        .toList();
  }

  @GetMapping("/reports/{id}")
  Object show(@PathVariable UUID id) {
    auth.data();
    var item = docs.own("REPORT", id, auth.user());
    if (item.body().path("epoch").asLong() != auth.epoch()) throw Problem.denied();
    return item;
  }

  @GetMapping("/reports/{id}/pdf")
  ResponseEntity<byte[]> pdf(@PathVariable UUID id) {
    var report = (Documents.Item) show(id);
    byte[] content = PdfReport.render(report);
    if (!auth.current(auth.user(), auth.epoch())) throw Problem.denied();
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .contentType(MediaType.APPLICATION_PDF)
        .header("Content-Disposition", "attachment; filename=LedgerPilot-" + id + ".pdf")
        .body(content);
  }
}
