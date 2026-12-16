package com.ledgerpilot.reports;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.common.*;
import com.ledgerpilot.query.*;
import com.ledgerpilot.security.Access;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.apache.commons.csv.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class ReportApi {
  private final Documents docs;
  private final RunStore runs;
  private final Access auth;
  private final BusinessApi data;

  public ReportApi(Documents docs, RunStore runs, Access auth, BusinessApi data) {
    this.docs = docs;
    this.runs = runs;
    this.auth = auth;
    this.data = data;
  }

  public record Request(UUID runId, String title) {}

  public record Export(
      UUID runId, String objectCode, String format, String org, String key, RowFilter filter) {}

  @PostMapping("/reports")
  public Object generate(@RequestBody Request request) {
    auth.data();
    return save(runs.get(request.runId), auth.user(), auth.epoch(), request.title);
  }

  public Documents.Item save(Published run, String user, long epoch, String title) {
    var report = new LinkedHashMap<>(run.summary(user));
    report.put("epoch", epoch);
    report.put("source", "P-ALL · CORE / ACC / GL · SIM-R1");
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

  @PostMapping("/exports")
  @ResponseStatus(HttpStatus.ACCEPTED)
  Object create(@RequestBody Export e) {
    auth.data();
    if (e.runId == null
        || e.objectCode == null
        || !Set.of("CORE", "ACC", "RECEIVE", "GL", "SUMMARY", "DIFF").contains(e.objectCode))
      throw Problem.invalid("请选择有效快照和导出对象");
    if (e.format == null || !Set.of("CSV", "XLSX").contains(e.format))
      throw Problem.invalid("导出格式不支持");
    if (!"SUMMARY".equals(e.objectCode)) auth.detail();
    if (e.org != null) auth.orgScope(e.org);
    if (Set.of("SUMMARY", "DIFF").contains(e.objectCode)
        && (e.filter != null || e.key != null || e.org != null))
      throw Problem.invalid("汇总或差异导出仅接受原快照范围");
    runs.get(e.runId);
    var job =
        docs.create(
            "EXPORT",
            auth.user(),
            "SELF",
            "READY",
            e.objectCode,
            Map.of(
                "expiresAt", Instant.now().plusSeconds(900), "epoch", auth.epoch(), "request", e),
            1);
    return Map.of(
        "jobId", job.id(), "state", job.state(), "expiresAt", job.body().get("expiresAt"));
  }

  @GetMapping("/exports/{id}/content")
  ResponseEntity<byte[]> download(@PathVariable UUID id) throws IOException {
    auth.data();
    var job = docs.own("EXPORT", id, auth.user()).body();
    if (job.path("epoch").asLong() != auth.epoch()) throw Problem.denied();
    if (Instant.now().isAfter(Instant.parse(job.path("expiresAt").asText())))
      throw new Problem(410, "RESULT_EXPIRED", "导出已过期");
    var e = Json.read(job.path("request").toString(), Export.class);
    var run = runs.get(e.runId);
    Object rows =
        switch (e.objectCode) {
          case "SUMMARY" -> List.of(run.summary(auth.user()));
          case "DIFF" -> data.differences(e.runId);
          default ->
              data.exportRows(
                  new BusinessApi.Query(e.runId, e.org, e.objectCode, null, e.key, e.filter));
        };
    var table = table(Json.MAPPER.valueToTree(rows), e.runId);
    boolean excel = "XLSX".equals(e.format);
    byte[] bytes = excel ? xlsx(table) : csv(table);
    if (!auth.current(auth.user(), auth.epoch())) throw Problem.denied();
    return ResponseEntity.ok()
        .header(
            "Content-Disposition",
            "attachment; filename=LedgerPilot-" + id + (excel ? ".xlsx" : ".csv"))
        .contentType(MediaType.APPLICATION_OCTET_STREAM)
        .body(bytes);
  }

  private List<List<String>> table(JsonNode rows, UUID runId) {
    if (!rows.isArray() || rows.size() > 10000) throw Problem.invalid("请缩小导出范围");
    var header =
        new ArrayList<>(
            List.of("snapshot", "actor", "currency_unit", "generated_at", "scope_note"));
    var result = new ArrayList<List<String>>();
    result.add(header);
    if (!rows.isEmpty()) rows.get(0).fieldNames().forEachRemaining(header::add);
    String now = Instant.now().toString();
    for (var row : rows) {
      var values =
          new ArrayList<>(
              List.of(runId.toString(), auth.user(), "CNY 分", now, "SIM · 授权范围 · 无客户身份字段"));
      for (var key : header.subList(5, header.size())) {
        var value = row.path(key);
        String v = value.isContainerNode() ? value.toString() : value.asText("");
        values.add(v.stripLeading().matches("(?s)^[=+@-].*") ? "'" + v : v);
      }
      result.add(values);
    }
    return result;
  }

  private byte[] csv(List<List<String>> rows) throws IOException {
    var text = new StringWriter();
    text.write(0xfeff);
    try (var csv = new CSVPrinter(text, CSVFormat.DEFAULT)) {
      csv.printRecords(rows);
    }
    return text.toString().getBytes(StandardCharsets.UTF_8);
  }

  private byte[] xlsx(List<List<String>> rows) throws IOException {
    try (var workbook = new XSSFWorkbook();
        var buf = new ByteArrayOutputStream()) {
      var sheet = workbook.createSheet("LedgerPilot");
      for (int i = 0; i < rows.size(); i++) {
        var line = sheet.createRow(i);
        for (int j = 0; j < rows.get(i).size(); j++)
          line.createCell(j).setCellValue(rows.get(i).get(j));
      }
      workbook.write(buf);
      return buf.toByteArray();
    }
  }
}
