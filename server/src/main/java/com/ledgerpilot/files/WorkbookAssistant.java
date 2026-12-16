package com.ledgerpilot.files;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.common.Documents;
import com.ledgerpilot.common.Problem;
import com.ledgerpilot.security.Access;
import java.util.*;
import org.springframework.stereotype.Service;

/** Resolve only named tables of the requesting employee's personal uploads. */
@Service
public class WorkbookAssistant {
  private final Documents docs;
  private final Access access;
  private final WorkbookStore store;
  private final WorkbookImports imports;

  WorkbookAssistant(Documents docs, Access access, WorkbookStore store, WorkbookImports imports) {
    this.docs = docs;
    this.access = access;
    this.store = store;
    this.imports = imports;
  }

  record Match(Documents.Item asset, WorkbookStore.Summary sheet) {}

  public String answer(String question, JsonNode request, Map<String, Object> body) {
    access.detail();
    String file = field(request, "file"), sheet = field(request, "sheet");
    if (sheet != null) sheet = sheet.strip().replaceFirst("工作表$|表$", "");
    var candidates =
        docs.list("FILE", access.user()).stream()
            .limit(20)
            .filter(item -> item.body().path("workbook").asBoolean())
            .filter(item -> file == null || item.title().contains(file))
            .toList();
    if (candidates.isEmpty()) return "当前没有可以查询的工作簿。可以先在「文件分析」上传原件。";
    final String requestedSheet = sheet;
    var matches =
        candidates.stream()
            .flatMap(
                fileItem ->
                    store.summaries(fileItem.id()).stream()
                        .filter(WorkbookStore.Summary::tabular)
                        .filter(
                            summary ->
                                requestedSheet == null
                                    ? question.contains(summary.name())
                                    : summary.name().equalsIgnoreCase(requestedSheet))
                        .map(summary -> new Match(fileItem, summary)))
            .toList();
    if (matches.isEmpty()) return "没有找到对应的已识别工作表，请告诉我工作表名称。";
    if (matches.size() > 1 && !question.matches(".*(?:刚上传|最新|最近上传).*"))
      return "有多个工作簿或工作表符合这个问题，请告诉我文件名和工作表名称。";
    var chosen = matches.getFirst();
    String operation = field(request, "operation");
    if (operation == null && question.matches(".*(?:多少条|多少笔|有几条|行数|记录数).*")) operation = "COUNT";
    if (operation == null || !Set.of("COUNT", "SUM", "LIST").contains(operation))
      return "请告诉我需要统计记录数、汇总哪一列，还是查看该表的明细。";
    String key = field(request, "field");
    String filterField = field(request, "filter_field"), equals = field(request, "equals");
    Map<String, Object> result;
    try {
      result =
          imports.query(
              new WorkbookImports.Query(
                  chosen.asset.id(), chosen.sheet.number(), operation, key, filterField, equals));
    } catch (Problem invalid) {
      if (invalid.status == 422) return invalid.getMessage();
      throw invalid;
    }
    body.put(
        "workbookSource",
        Map.of(
            "file",
            chosen.asset.title(),
            "sheet",
            chosen.sheet.name(),
            "assetId",
            chosen.asset.id(),
            "sheetNo",
            chosen.sheet.number()));
    String subject = "「" + chosen.sheet.name() + "」";
    String note = Boolean.TRUE.equals(result.get("partial")) ? "该表存在待核对行，本次只统计可用记录。" : "";
    return switch (operation) {
      case "COUNT" ->
          subject
              + "有 "
              + result.get("count")
              + " 条"
              + (filterField == null ? "" : "符合筛选条件的")
              + "记录。"
              + note;
      case "SUM" ->
          subject
              + "的「"
              + key
              + "」合计为 "
              + result.get("value")
              + "，计入 "
              + result.get("numbers")
              + " 条数值。"
              + note;
      default -> subject + "有 " + result.get("count") + " 条记录，可从下方来源进入文件分析查看和导出明细。" + note;
    };
  }

  private static String field(JsonNode request, String name) {
    String value = request == null ? "" : request.path(name).asText("").strip();
    return value.isBlank() || value.length() > 200 ? null : value;
  }
}
