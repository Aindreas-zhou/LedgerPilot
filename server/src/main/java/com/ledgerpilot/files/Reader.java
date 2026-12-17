package com.ledgerpilot.files;

import com.ledgerpilot.common.Problem;
import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipInputStream;
import org.apache.commons.csv.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

/** §5.10 Read values only. Document text and formula cells cannot issue tool calls. */
public final class Reader {
  private Reader() {}

  record Table(List<String> columns, List<List<String>> rows) {}

  static Table parse(String name, byte[] bytes) {
    validateSize(bytes);
    String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    try {
      if (Set.of("xlsx", "docx").contains(ext)) checkZip(bytes);
      return switch (ext) {
        case "csv" -> csv(bytes);
        case "xlsx" -> xlsx(bytes);
        case "pdf" -> pdf(bytes);
        case "docx" -> doc(bytes);
        default -> throw new Problem(415, "FILE_UNSUPPORTED", "支持 CSV、XLSX、PDF、DOCX");
      };
    } catch (Problem e) {
      throw e;
    } catch (Exception e) {
      throw Problem.invalid("文件内容无法解析，检查格式、UTF-8 编码、表头和密码保护");
    }
  }

  static void validateSize(byte[] bytes) {
    if (bytes.length == 0 || bytes.length > 20 * 1024 * 1024)
      throw new Problem(413, "FILE_LIMIT", "文件为空或超过20 MiB");
  }

  public static void checkZip(byte[] data) throws IOException {
    try (var zip = new ZipInputStream(new ByteArrayInputStream(data))) {
      long total = 0;
      int n = 0;
      byte[] buf = new byte[8192];
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        String name = entry.getName().toLowerCase(Locale.ROOT);
        if (++n > 4000
            || name.contains("vbaproject")
            || name.contains("externallinks")
            || name.contains("embeddings/")) throw Problem.invalid("不允许宏、外链或嵌入对象");
        int size;
        while ((size = zip.read(buf)) != -1) {
          total += size;
          if (total > 104857600) throw new Problem(413, "FILE_LIMIT", "解压超过限制");
        }
      }
    }
  }

  private static Table csv(byte[] bytes) throws IOException {
    String raw =
        StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
    if (raw.indexOf(0) >= 0) throw Problem.invalid("不是有效文本");
    var rows = new ArrayList<List<String>>();
    try (var parser = CSVFormat.DEFAULT.parse(new StringReader(raw.replaceFirst("^\uFEFF", "")))) {
      for (var r : parser) {
        if (rows.size() > 100000) throw Problem.invalid("超过10万行");
        rows.add(r.toList());
      }
    }
    return table(rows);
  }

  private static Table xlsx(byte[] bytes) throws IOException {
    var rows = new ArrayList<List<String>>();
    try (var book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
      var fmt = new DataFormatter(Locale.ROOT);
      for (var r : book.getSheetAt(0)) {
        if (rows.size() > 100000 || r.getLastCellNum() > 256) throw Problem.invalid("表格规模超限");
        var values = new ArrayList<String>();
        for (int i = 0; i < r.getLastCellNum(); i++) {
          var cell = r.getCell(i);
          if (cell != null && cell.getCellType() == CellType.FORMULA)
            throw Problem.invalid("请先将公式转换为确定数值");
          values.add(fmt.formatCellValue(cell));
        }
        rows.add(values);
      }
    }
    return table(rows);
  }

  private static Table table(List<List<String>> rows) {
    if (rows.isEmpty()) throw Problem.invalid("缺少表头");
    var columns = rows.removeFirst().stream().map(String::strip).toList();
    if (columns.size() > 256
        || columns.stream().anyMatch(String::isBlank)
        || new HashSet<>(columns).size() != columns.size()) throw Problem.invalid("表头为空、重复或列数过多");
    if (rows.stream().anyMatch(r -> r.size() != columns.size())) throw Problem.invalid("数据列数与表头不同");
    return new Table(columns, rows);
  }

  private static Table doc(byte[] bytes) throws IOException {
    try (var doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
      return text(doc.getParagraphs().stream().map(x -> x.getText()).toList());
    }
  }

  private static Table pdf(byte[] bytes) throws IOException {
    try (var doc = Loader.loadPDF(bytes)) {
      if (doc.isEncrypted() || doc.getNumberOfPages() > 200)
        throw Problem.invalid("PDF 已加密或超过200页");
      return text(new PDFTextStripper().getText(doc).lines().toList());
    }
  }

  private static Table text(List<String> lines) {
    var rows = lines.stream().filter(s -> !s.isBlank()).limit(100000).map(List::of).toList();
    if (rows.isEmpty()) throw Problem.invalid("没有可读取的文字");
    return new Table(List.of("正文"), rows);
  }
}
