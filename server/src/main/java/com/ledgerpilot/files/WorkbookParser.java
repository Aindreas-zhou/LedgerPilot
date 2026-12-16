package com.ledgerpilot.files;

import static com.ledgerpilot.files.WorkbookData.*;

import com.ledgerpilot.common.Json;
import com.ledgerpilot.common.Problem;
import java.io.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.function.BiFunction;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** §5.10. Parse worksheets without modifying the original or evaluating formulas. */
final class WorkbookParser {
  private static final int MAX_COLUMNS = 256;
  private static final int MAX_ROWS = 100000;
  private static final int MAX_ISSUES = 200;
  private static final Set<String> SUMMARY = Set.of("合计", "总计", "小计", "汇总", "total", "subtotal");
  private static final Set<String> DETAIL_COLUMNS =
      Set.of(
          "cust_id",
          "cust_name",
          "contract_id",
          "apply_id",
          "repay_id",
          "id_card",
          "证件号",
          "mobile",
          "贷款合同号",
          "手机号",
          "客户姓名",
          "account",
          "卡号",
          "账号");

  record InputRow(List<String> visible, List<Object> typed, boolean formula, boolean invalid) {}

  private WorkbookParser() {}

  static List<WorkbookData.Sheet> parse(
      byte[] bytes, BiFunction<String, String, Profile> profiles) {
    Reader.validateSize(bytes);
    try {
      Reader.checkZip(bytes);
      try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
        if (book.getNumberOfSheets() > 100) throw Problem.invalid("工作簿超过 100 张工作表");
        var format = new DataFormatter(Locale.ROOT);
        format.setUseCachedValuesForFormulaCells(true);
        var result = new ArrayList<WorkbookData.Sheet>();
        int count = 0;
        for (int i = 0; i < book.getNumberOfSheets(); i++) {
          var sheet = book.getSheetAt(i);
          var rows = new TreeMap<Integer, InputRow>();
          for (var row : sheet) {
            if (++count > MAX_ROWS) throw Problem.invalid("工作簿有效行总数超过 10 万行");
            var parsed = read(row, format);
            if (!parsed.visible.isEmpty() || parsed.invalid) rows.put(row.getRowNum() + 1, parsed);
          }
          result.add(parseSheet(i, sheet, rows, profiles));
        }
        return result;
      }
    } catch (Problem e) {
      throw e;
    } catch (IOException | IllegalArgumentException e) {
      throw Problem.invalid("无法读取 Excel 工作簿，请核对文件格式");
    }
  }

  static String layoutSignature(NavigableMap<Integer, List<String>> rows, int throughRow) {
    var shapes =
        rows.headMap(throughRow, false).entrySet().stream()
            .limit(25)
            .map(
                e ->
                    List.of(
                        e.getKey(),
                        e.getValue().size(),
                        (int) e.getValue().stream().filter(v -> !v.isBlank()).count()))
            .toList();
    var labels =
        rows.getOrDefault(throughRow, List.of()).stream().map(WorkbookHeaders::normalized).toList();
    return Json.hash(Json.write(List.of(throughRow, shapes, labels)));
  }

  private static WorkbookData.Sheet parseSheet(
      int number,
      org.apache.poi.ss.usermodel.Sheet source,
      NavigableMap<Integer, InputRow> rows,
      BiFunction<String, String, Profile> profiles) {
    String name = source.getSheetName();
    var display = new TreeMap<Integer, List<String>>();
    rows.forEach((line, row) -> display.put(line, row.visible));
    if (rows.isEmpty())
      return sheet(number, name, "EMPTY", "EMPTY", Map.of(), List.of(), List.of());
    if (source.getWorkbook().isSheetHidden(number)
        || source.getWorkbook().isSheetVeryHidden(number))
      return sheet(number, name, "HIDDEN", "SKIPPED", Map.of(), List.of(), List.of());
    if (name.matches("(?i).*(数据集说明|说明页|使用说明|封面|目录|README).*")) return prose(number, name, rows);

    Profile profile = null;
    for (int row : display.keySet().stream().limit(25).toList()) {
      profile = profiles.apply(name, layoutSignature(display, row));
      if (profile != null) break;
    }
    var header = WorkbookHeaders.detect(source, display, profile);
    if (header == null) {
      var metadata = WorkbookHeaders.metadata(display, display.lastKey() + 1);
      var candidates = display.keySet().stream().limit(12).map(String::valueOf).toList();
      metadata.put("前部非空行", String.join("、", candidates));
      return sheet(
          number,
          name,
          "UNKNOWN",
          "NEEDS_REVIEW",
          metadata,
          List.of(new Issue(display.firstKey(), "REVIEW", "系统无法确定有效表头，需要数据管理员确认")),
          List.of());
    }
    boolean dictionary = name.matches("(?i).*(数据字典|字段说明|字段字典|dictionary).*");
    var metadata = WorkbookHeaders.metadata(display, header.row());
    metadata.put("结构签名", layoutSignature(display, header.row() + header.depth() - 1));
    String kind =
        dictionary ? "DICTIONARY" : isReference(name, header.columns()) ? "REFERENCE" : "TABLE";
    var normalized = new ArrayList<Row>();
    var issues = new ArrayList<Issue>();
    int skipped = 0;
    int rejected = 0;
    for (var entry : rows.tailMap(header.row() + header.depth(), true).entrySet()) {
      int line = entry.getKey();
      var row = entry.getValue();
      if (row.invalid) {
        skipped++;
        rejected++;
        issue(issues, line, "ROW_ERROR", "包含错误单元格、无缓存公式或超出 256 列");
        continue;
      }
      if (ignored(row, header)) {
        skipped++;
        continue;
      }
      if (outside(row, header)) {
        skipped++;
        rejected++;
        issue(issues, line, "ROW_ERROR", "表头覆盖范围之外还有非空数据");
        continue;
      }
      if (row.formula) issue(issues, line, "NOTICE", "读取公式的已保存值，未重新计算");
      normalized.add(
          new Row(
              line,
              header.columns().stream().map(c -> typedAt(row, c.index())).toList(),
              header.columns().stream()
                  .map(c -> WorkbookHeaders.at(row.visible, c.index()))
                  .toList()));
    }
    String state = rejected > 0 ? "PARTIAL" : "READY";
    return new WorkbookData.Sheet(
        number,
        name,
        kind,
        state,
        header.row(),
        header.depth(),
        header.columns(),
        metadata,
        issues,
        skipped,
        normalized);
  }

  private static WorkbookData.Sheet prose(
      int number, String name, NavigableMap<Integer, InputRow> rows) {
    var values = new ArrayList<Row>();
    rows.forEach(
        (line, row) -> {
          if (row.invalid) return;
          String text = String.join(" | ", row.visible.stream().filter(v -> !v.isBlank()).toList());
          if (!text.isBlank()) values.add(new Row(line, List.of(text), List.of(text)));
        });
    return sheet(number, name, "DESCRIPTION", "READY", Map.of(), List.of(), values);
  }

  private static WorkbookData.Sheet sheet(
      int number,
      String name,
      String kind,
      String state,
      Map<String, String> metadata,
      List<Issue> issues,
      List<Row> rows) {
    return new WorkbookData.Sheet(
        number,
        name,
        kind,
        state,
        0,
        0,
        kind.equals("DESCRIPTION") ? List.of(new Column(0, "正文", "正文")) : List.of(),
        metadata,
        issues,
        0,
        rows);
  }

  private static boolean isReference(String name, List<Column> columns) {
    boolean ruleFields =
        columns.stream()
            .anyMatch(
                c ->
                    Set.of("rule_desc", "rule_description", "规则描述", "操作规范", "政策内容")
                        .contains(c.key()));
    return (ruleFields || name.matches(".*(产品要素|风控规则|额度策略|定价策略|规则表|政策表|操作规范|手册).*"))
        && columns.stream().noneMatch(c -> DETAIL_COLUMNS.contains(c.key()));
  }

  private static void issue(List<Issue> issues, int row, String severity, String text) {
    if (issues.size() < MAX_ISSUES) issues.add(new Issue(row, severity, text));
  }

  private static boolean ignored(InputRow row, WorkbookHeaders.Band header) {
    String first = row.visible.stream().filter(v -> !v.isBlank()).findFirst().orElse("");
    return SUMMARY.contains(WorkbookHeaders.normalized(first).replaceAll("[:：]$", ""))
        || first.matches("^(备注|注|说明)\\s*[:：].*")
        || header.columns().stream()
            .allMatch(c -> WorkbookHeaders.at(row.visible, c.index()).equals(c.name()));
  }

  private static boolean outside(InputRow row, WorkbookHeaders.Band header) {
    int start = header.columns().getFirst().index(), end = header.columns().getLast().index();
    for (int i = 0; i < row.visible.size(); i++)
      if ((i < start || i > end) && !row.visible.get(i).isBlank()) return true;
    return false;
  }

  private static Object typedAt(InputRow row, int index) {
    return index < row.typed.size() ? row.typed.get(index) : null;
  }

  private static InputRow read(org.apache.poi.ss.usermodel.Row row, DataFormatter format) {
    int end = 0;
    boolean formula = false, invalid = false;
    var display = new ArrayList<String>();
    var typed = new ArrayList<Object>();
    for (Cell cell : row) {
      if (cell.getCellType() == CellType.BLANK || cell.getCellType() == CellType._NONE) continue;
      int index = cell.getColumnIndex();
      if (index >= MAX_COLUMNS) {
        if (!format.formatCellValue(cell).isBlank()) invalid = true;
        continue;
      }
      boolean cached = cell.getCellType() == CellType.FORMULA;
      formula |= cached;
      var type = cached ? cell.getCachedFormulaResultType() : cell.getCellType();
      if (type == CellType.ERROR
          || cached
              && (type == CellType._NONE
                  || type == CellType.BLANK
                  || cell instanceof org.apache.poi.xssf.usermodel.XSSFCell x
                      && !x.getCTCell().isSetV())) invalid = true;
      String value = format.formatCellValue(cell).strip();
      if (value.isBlank()) continue;
      if (value.length() > 4000) invalid = true;
      while (display.size() <= index) {
        display.add("");
        typed.add(null);
      }
      display.set(index, value);
      typed.set(index, typed(cell, type, value));
      end = index + 1;
    }
    return new InputRow(display.subList(0, end), typed.subList(0, end), formula, invalid);
  }

  private static Object typed(Cell cell, CellType type, String formatted) {
    if (type == CellType.BOOLEAN) return cell.getBooleanCellValue();
    if (type != CellType.NUMERIC) return formatted;
    if (DateUtil.isCellDateFormatted(cell)) return cell.getLocalDateTimeCellValue().toString();
    // Preserve formatted identifiers with leading zeros as text.
    if (formatted.matches("0\\d+")) return formatted;
    return BigDecimal.valueOf(cell.getNumericCellValue()).stripTrailingZeros();
  }
}
