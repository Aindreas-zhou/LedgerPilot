package com.ledgerpilot.files;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.util.Map;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class WorkbookParserTest {
  @Test
  void keepsOriginalRowNumbersAndIsolatesUnexpectedCells() throws Exception {
    try (var book = new XSSFWorkbook()) {
      var cover = book.createSheet("数据集说明");
      cover.createRow(0).createCell(0).setCellValue("内部文件标题");
      var note = cover.createRow(2);
      note.createCell(0).setCellValue("用途");
      note.createCell(1).setCellValue("模拟");

      var sheet = book.createSheet("还款流水");
      sheet.createRow(0).createCell(0).setCellValue("2026 年零售报表");
      sheet.createRow(1).createCell(0).setCellValue("金额单位：元");
      var head = sheet.createRow(2);
      head.createCell(0).setCellValue("申请编号");
      head.createCell(1).setCellValue("本期");
      sheet.addMergedRegion(new CellRangeAddress(2, 3, 0, 0));
      sheet.addMergedRegion(new CellRangeAddress(2, 2, 1, 2));
      var keys = sheet.createRow(3);
      keys.createCell(1).setCellValue("本金");
      keys.createCell(2).setCellValue("利息");
      var first = sheet.createRow(4);
      first.createCell(0).setCellValue("0001");
      first.createCell(1).setCellValue(0);
      var total = sheet.createRow(5);
      total.createCell(0).setCellValue("合计");
      total.createCell(1).setCellValue(30);
      var invalid = sheet.createRow(7);
      invalid.createCell(0).setCellValue("0002");
      invalid.createCell(1).setCellValue(30);
      invalid.createCell(4).setCellValue("在有效表头之外");

      var parsed = WorkbookParser.parse(bytes(book), (a, b) -> null);
      assertEquals("DESCRIPTION", parsed.getFirst().kind());
      assertEquals(2, parsed.getFirst().rows().size());
      var data = parsed.get(1);
      assertEquals("PARTIAL", data.state());
      assertEquals(3, data.headerRow());
      assertEquals(2, data.headerLines());
      assertEquals("本期 / 利息", data.columns().getLast().name());
      assertEquals("apply_id", data.columns().getFirst().key());
      assertEquals("元", data.metadata().get("金额单位"));
      assertEquals(1, data.rows().size());
      assertEquals(5, data.rows().getFirst().sourceRow());
      assertEquals("0001", data.rows().getFirst().cells().getFirst());
      assertEquals("0", data.rows().getFirst().cells().get(1).toString());
      assertNull(data.rows().getFirst().cells().getLast());
      assertEquals(2, data.skipped());
      assertEquals(8, data.issues().getFirst().row());
    }
  }

  @Test
  void appliesConfirmedLayoutToTheSameHeaderShape() throws Exception {
    try (var book = new XSSFWorkbook()) {
      var sheet = book.createSheet("业务表");
      var row = sheet.createRow(0);
      row.createCell(0).setCellValue("单号");
      row.createCell(1).setCellValue("款项");
      var payload = sheet.createRow(1);
      payload.createCell(0).setCellValue("XM1");
      payload.createCell(1).setCellValue(12);
      var forced = new WorkbookData.Profile(1, 1, Map.of("单号", "entry_id"));
      byte[] bytes = bytes(book);
      var first = WorkbookParser.parse(bytes, (a, b) -> forced).getFirst();
      String signature = first.metadata().get("结构签名");
      payload.getCell(1).setCellValue(30);
      var second =
          WorkbookParser.parse(bytes(book), (a, b) -> b.equals(signature) ? forced : null)
              .getFirst();
      assertEquals("entry_id", second.columns().getFirst().key());
      assertEquals("30", second.rows().getFirst().display().getLast());
      assertEquals(signature, second.metadata().get("结构签名"));
    }
  }

  private static byte[] bytes(XSSFWorkbook book) throws Exception {
    var stream = new ByteArrayOutputStream();
    book.write(stream);
    return stream.toByteArray();
  }
}
