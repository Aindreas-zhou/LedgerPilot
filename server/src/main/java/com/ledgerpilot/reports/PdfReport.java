package com.ledgerpilot.reports;

import com.ledgerpilot.common.Documents;
import com.ledgerpilot.common.Problem;
import java.io.*;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.apache.fontbox.ttf.TrueTypeCollection;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

/** 5.10. Only render the frozen, access-checked report. No network resources or model text. */
final class PdfReport {
  private PdfReport() {}

  private static final File FONT = new File("/usr/share/fonts/truetype/arphic/uming.ttc");

  static byte[] render(Documents.Item report) {
    if (!FONT.canRead()) throw new Problem(503, "DEPENDENCY_UNAVAILABLE", "中文字体不可用，请使用网页预览或表格导出");
    try (var collection = new TrueTypeCollection(FONT);
        var doc = new PDDocument();
        var out = new ByteArrayOutputStream()) {
      var font = PDType0Font.load(doc, collection.getFontByName("UMingCN"), true);
      var lines = content(report);
      for (int start = 0; start < lines.size(); start += 28) {
        var page = new PDPage(PDRectangle.A4);
        doc.addPage(page);
        try (var painter = new PDPageContentStream(doc, page)) {
          painter.setNonStrokingColor(15 / 255f, 44 / 255f, 64 / 255f);
          painter.addRect(0, 755, 596, 87);
          painter.fill();
          painter.setNonStrokingColor(1f, 1f, 1f);
          text(painter, font, "LedgerPilot   /   模拟账务核对报告", 19, 790);
          painter.setNonStrokingColor(0.06f, 0.19f, 0.27f);
          for (int i = start; i < Math.min(start + 28, lines.size()); i++)
            text(painter, font, lines.get(i), 11, 722 - (i - start) * 23);
          text(painter, font, "模拟环境  /  仅限授权范围  /  第 " + (1 + start / 28) + " 页", 9, 40);
        }
      }
      doc.save(out);
      return out.toByteArray();
    } catch (IOException ex) {
      throw new Problem(503, "DEPENDENCY_UNAVAILABLE", "PDF 生成失败，仍可使用网页预览或表格导出");
    }
  }

  private static List<String> content(Documents.Item report) {
    var b = report.body();
    var lines = new ArrayList<String>();
    lines.add(report.title());
    lines.add(
        "生成时间  "
            + report
                .updatedAt()
                .atZone(ZoneId.of("Asia/Shanghai"))
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
            + "    使用者  "
            + report.owner());
    lines.add("数据版本  " + b.path("source").asText() + "  v" + b.path("revision").asText());
    lines.add("快照  " + b.path("id").asText());
    lines.add("业务日  " + b.path("day").asText() + "   结论  " + b.path("verdict").asText());
    lines.add(
        "转出本金（分）  " + b.path("principal").asText() + "    转入本金（分）  " + b.path("incoming").asText());
    lines.add("净手续费（分）  " + b.path("fee").asText() + "    待关注项  " + b.path("count").asText());
    lines.add("涉及本金（分）  " + b.path("affectedFen").asText("无法判定"));
    if (b.path("dual").asBoolean()) {
      lines.add(
          "贷款（分） 放款 "
              + b.path("DISBURSE").asText()
              + "   还本 "
              + b.path("REPAY").asText()
              + "   付息 "
              + b.path("INTEREST").asText());
      var monitor = b.path("monitor");
      lines.add("运行监测异常 " + monitor.path("incidentCount").asInt() + " 项（独立于账务差异）");
      for (var issue : monitor.path("incidents")) {
        var e = issue.path("evidence");
        lines.add(
            e.path("phase").asText()
                + " "
                + e.path("org").asText()
                + " "
                + e.path("system").asText()
                + " "
                + e.path("fault").path("name").asText()
                + " "
                + e.path("fault").path("key").asText());
      }
    }
    if (b.path("findings").size() > 0) lines.add("规则   机构   核对项   对象   判定");
    for (var f : b.path("findings"))
      lines.add(
          f.path("rule").asText()
              + "   "
              + f.path("org").asText()
              + "   "
              + f.path("code").asText()
              + "   "
              + f.path("key").asText()
              + "   "
              + f.path("verdict").asText());
    lines.add("所列差异仅为核对结果，不能据此认定资金损失。");
    return lines;
  }

  private static void text(
      PDPageContentStream canvas, PDType0Font font, String text, int size, int y)
      throws IOException {
    var line = new StringBuilder();
    float width = 0;
    for (int code : text.codePoints().toArray()) {
      String ch = new String(Character.toChars(code));
      float delta;
      try {
        delta = font.getStringWidth(ch);
      } catch (IllegalArgumentException bad) {
        ch = "?";
        delta = font.getStringWidth(ch);
      }
      width += delta * size / 1000;
      if (width > 480) {
        line.append("...");
        break;
      }
      line.append(ch);
    }
    canvas.beginText();
    canvas.setFont(font, size);
    canvas.newLineAtOffset(46, y);
    canvas.showText(line.toString());
    canvas.endText();
  }
}
