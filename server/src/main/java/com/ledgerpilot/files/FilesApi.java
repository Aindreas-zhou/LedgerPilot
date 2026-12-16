package com.ledgerpilot.files;

import com.ledgerpilot.common.*;
import com.ledgerpilot.security.Access;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
class FilesApi {
  private final Access auth;
  private final Documents docs;
  private final SnapshotTable snapshots;
  private final AssetStore store;
  private final KnowledgeAttachments knowledgeAttachments;
  private final WorkbookImports workbooks;

  FilesApi(
      Access auth,
      Documents docs,
      SnapshotTable snapshots,
      AssetStore store,
      KnowledgeAttachments knowledgeAttachments,
      WorkbookImports workbooks) {
    this.workbooks = workbooks;
    this.knowledgeAttachments = knowledgeAttachments;
    this.store = store;
    this.snapshots = snapshots;
    this.auth = auth;
    this.docs = docs;
  }

  record Request(
      UUID left,
      UUID right,
      String key,
      boolean confirmed,
      UUID snapshotId,
      String objectCode,
      Integer leftSheet,
      Integer rightSheet) {}

  @GetMapping("/assets")
  Object active() {
    auth.require("SZ", "GZ", "HQ-INV", "KB");
    return docs.list("FILE", auth.user()).stream()
        .limit(20)
        .map(i -> Map.of("id", i.id(), "title", i.title()))
        .toList();
  }

  @PostMapping("/knowledge/extract")
  Object extract(@RequestParam("file") MultipartFile file) throws java.io.IOException {
    auth.require("KB");
    String name =
        Objects.toString(file.getOriginalFilename(), "").replaceAll("[\\r\\n\\p{Cntrl}]", "");
    if (name.length() > 255) throw Problem.invalid("原件文件名过长");
    byte[] bytes = file.getBytes();
    if (WorkbookImports.isWorkbook(name)) {
      var extracted = WorkbookKnowledge.extract(workbooks.inspect(bytes));
      var attachment = knowledgeAttachments.stage(auth.user(), name, bytes);
      return Map.of(
          "content",
          extracted.content(),
          "rows",
          extracted.rows(),
          "attachmentId",
          attachment,
          "fileName",
          name,
          "includedSheets",
          extracted.includedSheets(),
          "omittedSheets",
          extracted.omittedSheets());
    }
    var table = Reader.parse(name, bytes);
    StringBuilder text = new StringBuilder();
    if (!table.columns().equals(List.of("正文")))
      text.append(String.join(" | ", table.columns())).append("\n");
    for (var line : table.rows()) {
      text.append(String.join(" | ", line)).append("\n");
      if (text.length() > 20000) throw Problem.invalid("正文超过 20000 字，请按章节拆分");
    }
    if (text.toString().isBlank()) throw Problem.invalid("原件没有可提取的正文");
    var upload = knowledgeAttachments.stage(auth.user(), name, bytes);
    return Map.of(
        "content",
        text.toString().trim(),
        "rows",
        table.rows().size(),
        "attachmentId",
        upload,
        "fileName",
        name);
  }

  @PostMapping("/assets")
  Object upload(@RequestParam("file") MultipartFile file) throws java.io.IOException {
    auth.require("SZ", "GZ", "HQ-INV", "KB");
    var name =
        Objects.requireNonNullElse(file.getOriginalFilename(), "file")
            .replaceAll("[\\r\\n\\p{Cntrl}]", "");
    if (name.isBlank() || name.length() > 200) throw Problem.invalid("文件名为空或超过 200 字");
    byte[] bytes = file.getBytes();
    if (WorkbookImports.isWorkbook(name))
      return workbooks.upload(name, bytes, workbooks.inspect(bytes));
    var table = Reader.parse(name, bytes);
    var ref = store.put(bytes);
    try {
      return preview(docs.create("FILE", auth.user(), "SELF", "PARSED", name, ref, 1), table);
    } catch (RuntimeException e) {
      store.queue(ref.objectKey());
      throw e;
    }
  }

  private Object preview(Documents.Item item, Reader.Table table) {
    return Map.of(
        "id",
        item.id(),
        "title",
        item.title(),
        "columns",
        table.columns(),
        "count",
        table.rows().size(),
        "sample",
        table.rows().stream().limit(10).toList());
  }

  @GetMapping("/assets/{id}")
  Object show(
      @PathVariable UUID id,
      @RequestParam(required = false) Integer sheet,
      @RequestParam(defaultValue = "0") int offset,
      @RequestParam(defaultValue = "10") int limit) {
    var item = docs.own("FILE", id, auth.user());
    if (offset < 0 || offset > 100000 || limit < 1 || limit > 100) throw Problem.invalid("预览页范围无效");
    return item.body().path("workbook").asBoolean()
        ? workbooks.preview(item, sheet, offset, limit)
        : preview(item, read(id, null));
  }

  @GetMapping("/assets/{id}/original")
  ResponseEntity<byte[]> original(@PathVariable UUID id) {
    var item = docs.own("FILE", id, auth.user());
    if (!item.body().hasNonNull("objectKey")) throw Problem.missing();
    var bytes = workbooks.original(item);
    if (!auth.current(auth.user(), auth.epoch())) throw Problem.denied();
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment()
                .filename(item.title(), StandardCharsets.UTF_8)
                .build()
                .toString())
        .contentType(MediaType.APPLICATION_OCTET_STREAM)
        .body(bytes);
  }

  @GetMapping("/assets/{id}/sheets/{number}/export")
  ResponseEntity<byte[]> exportSheet(@PathVariable UUID id, @PathVariable int number)
      throws java.io.IOException {
    auth.detail();
    var item = docs.own("FILE", id, auth.user());
    var table = workbooks.table(item, number);
    var buffer = new java.io.StringWriter();
    buffer.write("\uFEFF");
    try (var csv =
        new org.apache.commons.csv.CSVPrinter(buffer, org.apache.commons.csv.CSVFormat.DEFAULT)) {
      csv.printRecord(table.columns().stream().map(FilesApi::safeCsv).toList());
      for (var row : table.rows()) csv.printRecord(row.stream().map(FilesApi::safeCsv).toList());
    }
    if (!auth.current(auth.user(), auth.epoch())) throw Problem.denied();
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment()
                .filename("工作表-" + (number + 1) + ".csv", StandardCharsets.UTF_8)
                .build()
                .toString())
        .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
        .body(buffer.toString().getBytes(StandardCharsets.UTF_8));
  }

  private static String safeCsv(String value) {
    return value.matches("(?s)^[\\s]*[=+@-].*") && !value.matches("^-?\\d+(?:\\.\\d+)?$")
        ? "'" + value
        : value;
  }

  @PostMapping("/workbook-queries")
  Object workbookQuery(@RequestBody WorkbookImports.Query query) {
    return workbooks.query(query);
  }

  @org.springframework.transaction.annotation.Transactional
  @DeleteMapping("/assets/{id}")
  public void remove(@PathVariable UUID id) {
    var item = docs.own("FILE", id, auth.user());
    if (item.body().has("objectKey")) store.queue(item.body().get("objectKey").asText());
    workbooks.deleteRows(id);
    docs.delete(item, auth.user());
  }

  private Reader.Table read(UUID id, Integer sheet) {
    var item = docs.own("FILE", id, auth.user());
    if (item.body().path("workbook").asBoolean()) return workbooks.table(item, sheet);
    if (!item.body().has("objectKey"))
      return Json.MAPPER.convertValue(item.body(), Reader.Table.class);
    var ref = Json.MAPPER.convertValue(item.body(), AssetStore.Reference.class);
    var contents = store.read(ref);
    docs.own("FILE", id, auth.user());
    if (!auth.current(auth.user(), auth.epoch())) throw Problem.denied();
    return Reader.parse(item.title(), contents);
  }

  @PostMapping("/file-analyses")
  Object compare(@RequestBody Request r) {
    auth.detail();
    if (!r.confirmed) throw Problem.invalid("请确认匹配键、单位和表头");
    if (r.left == null
        || r.key == null
        || r.key.isBlank()
        || (r.right == null) == (r.snapshotId == null)) throw Problem.invalid("请指定一个文件和唯一比对来源");
    var left = read(r.left, r.leftSheet);
    var right =
        r.right != null
            ? read(r.right, r.rightSheet)
            : snapshots.project(r.snapshotId, r.objectCode, left.columns());
    var result = Compare.compare(left, right, r.key);
    return Map.of("count", result.size(), "items", result.stream().limit(100).toList());
  }
}
