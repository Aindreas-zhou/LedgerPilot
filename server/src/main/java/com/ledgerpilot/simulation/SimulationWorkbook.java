package com.ledgerpilot.simulation;

import static com.ledgerpilot.simulation.WorkbookContract.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ledgerpilot.common.*;
import com.ledgerpilot.files.Reader;
import com.ledgerpilot.reconciliation.model.Ledger.*;
import java.io.*;
import java.time.LocalDate;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** The worksheet controls facts. Template names never select the simulator's fixture generator. */
final class SimulationWorkbook {
  record Delivery(LocalDate bizDay, String scenario, Map<String, ObjectNode> packets) {}

  private final Map<String, ObjectNode> packets = new TreeMap<>();
  private final Set<String> unique = new HashSet<>();
  private final LocalDate day;
  private int total;

  private SimulationWorkbook(LocalDate day) {
    this.day = day;
    for (String org : List.of("SZ", "GZ"))
      for (String system : List.of("CORE", "LOAN", "GL")) {
        var rows = Json.MAPPER.createObjectNode();
        for (var tab : TABS) if (tab.accepts(system)) rows.putArray(tab.table());
        packets.put(system + "/" + org, rows);
      }
  }

  static Delivery parse(byte[] bytes) {
    try {
      Reader.checkZip(bytes);
      try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
        if (book.getNumberOfSheets() != TABS.size() + 1 || book.getSheet("演练说明") == null)
          throw Problem.invalid("请使用三系统演练模板，保留说明及全部 12 张数据表");
        for (Sheet sheet : book) {
          if (sheet.getLastRowNum() > 2000)
            throw Problem.invalid(sheet.getSheetName() + " 超过 2000 行数据");
          for (Row row : sheet)
            for (Cell c : row)
              if (c.getCellType() == CellType.FORMULA || c.getCellType() == CellType.ERROR)
                throw error(row, c.getAddress() + " 禁止公式及错误值");
        }
        var guide = book.getSheet("演练说明");
        if (guide.getRow(1) == null || guide.getRow(2) == null)
          throw Problem.invalid("演练说明缺少业务日或样例编号");
        Cell date = guide.getRow(1).getCell(1);
        LocalDate day;
        try {
          day =
              date.getCellType() == CellType.NUMERIC
                  ? date.getLocalDateTimeCellValue().toLocalDate()
                  : LocalDate.parse(text(date));
        } catch (RuntimeException invalid) {
          throw Problem.invalid("演练说明 B2 请填写有效业务日，如 2026-12-17");
        }
        String code = text(guide.getRow(2).getCell(1));
        if (!CASES.contains(code)) throw Problem.invalid("演练说明 B3 请保留原样例编号");
        var upload = new SimulationWorkbook(day);
        for (var tab : TABS) upload.readSheet(book.getSheet(tab.title()), tab);
        for (var packet : upload.packets.entrySet())
          if (!packet.getKey().startsWith("GL/") && packet.getValue().path("events").isEmpty())
            throw Problem.invalid(packet.getKey() + " 缺少模拟业务流水");
        return new Delivery(day, "DUAL_XLSX_" + code.substring(5), upload.packets);
      }
    } catch (Problem p) {
      throw p;
    } catch (IOException | RuntimeException ex) {
      throw Problem.invalid("无法识别未加密的 XLSX 工作簿，请检查文件和表头");
    }
  }

  private void readSheet(Sheet sheet, Tab tab) {
    if (sheet == null || sheet.getRow(0) == null)
      throw Problem.invalid("缺少工作表或表头 · " + tab.title());
    var columns = tab.columns();
    for (int i = 0; i < columns.size(); i++) {
      String header = columns.get(i).split(":")[0];
      if (!header.equals(text(sheet.getRow(0).getCell(i))))
        throw Problem.invalid(tab.title() + " 第 " + (i + 1) + " 列应为 " + header);
    }
    for (Row row : sheet) {
      boolean empty = true;
      for (Cell cell : row) {
        if (cell.getCellType() == CellType.BLANK
            || cell.getCellType() == CellType.STRING && text(cell).isEmpty()) continue;
        if (cell.getColumnIndex() >= columns.size()) throw error(row, "存在表头之外的数据");
        empty = false;
      }
      if (empty || row.getRowNum() == 0) continue;
      if (++total > 5000) throw Problem.invalid("单个演练最多 5000 条记录");
      var fields = Json.MAPPER.createObjectNode();
      for (int i = 0; i < columns.size(); i++) {
        var value = WorkbookContract.parse(row, i, columns.get(i), tab);
        if (value != null) fields.set(columns.get(i).split(":")[1], Json.MAPPER.valueToTree(value));
      }
      String system = fields.remove("system").asText(), org = fields.remove("org").asText();
      if (!tab.accepts(system)) throw error(row, "系统代码与工作表不匹配");
      normalize(row, tab.table(), org, fields);
      packets.get(system + "/" + org).withArray(tab.table()).add(fields);
    }
  }

  private void distinct(Row row, String key) {
    if (!unique.add(key)) throw error(row, "记录标识重复，请核对编号及分摊序号");
  }

  private void normalize(Row row, String table, String org, ObjectNode value) {
    String id = value.path("id").asText();
    distinct(row, table + "/" + id);
    if (table.equals("lines")) distinct(row, "token/" + value.path("token").asText());
    if (table.equals("expected"))
      distinct(
          row,
          "expected-key/" + value.path("entryId").asText() + "/" + value.path("number").asText());
    if (table.equals("events")) {
      if (!id.startsWith(org + "-")) throw error(row, "流水号前缀应与机构相同");
      value.put("day", day.toString()).put("from", org);
      if (!value.has("to")) value.put("to", org).put("feeExpected", 0);
    }
    if (table.equals("entries") || table.equals("lines")) {
      var bucket = value.putObject("bucket").put("day", day.toString()).put("org", org);
      for (String key : List.of("side", "account", "peer"))
        if (value.has(key)) bucket.set(key, value.remove(key));
    }
    if (table.equals("receives")) value.put("org", org);
    Class<?> type =
        switch (table) {
          case "events" -> Event.class;
          case "receives" -> Receive.class;
          case "entries" -> Entry.class;
          case "lines" -> Line.class;
          case "expected", "actual" -> Allocation.class;
          default -> null;
        };
    if (type != null)
      try {
        Json.read(value.toString(), type);
      } catch (IllegalArgumentException invalid) {
        throw error(row, "记录不符合业务约束，请核对原流水、所属流水或往来编号");
      }
  }
}
