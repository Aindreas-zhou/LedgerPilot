package com.ledgerpilot.files;

import static com.ledgerpilot.files.WorkbookData.*;

import com.ledgerpilot.common.Problem;
import java.util.*;

/** Do not flatten customer and transaction detail into RAG. */
final class WorkbookKnowledge {
  record Extract(
      String content, int rows, List<String> includedSheets, List<String> omittedSheets) {}

  private static final int MAX_CHARS = 20000;

  private WorkbookKnowledge() {}

  static Extract extract(List<Sheet> sheets) {
    var included = new ArrayList<String>();
    var omitted = new ArrayList<String>();
    var content = new StringBuilder();
    int count = 0;
    for (var sheet : sheets) {
      if (!Set.of("DESCRIPTION", "DICTIONARY", "REFERENCE").contains(sheet.kind())
          || !Set.of("READY", "PARTIAL").contains(sheet.state())) {
        if (!Set.of("EMPTY", "HIDDEN").contains(sheet.kind())) omitted.add(sheet.name());
        continue;
      }
      var chapter = new StringBuilder("## ").append(sheet.name()).append("\n");
      if (sheet.kind().equals("DICTIONARY")) {
        chapter
            .append("字段顺序：")
            .append(String.join(" | ", sheet.columns().stream().map(Column::name).toList()))
            .append("\n");
      }
      for (var row : sheet.rows()) {
        if (sheet.kind().equals("DICTIONARY")) {
          chapter
              .append("第")
              .append(row.sourceRow())
              .append("行 · ")
              .append(String.join(" | ", row.display()))
              .append("\n");
          if (content.length() + chapter.length() > MAX_CHARS) break;
          continue;
        }
        var fields = new ArrayList<String>();
        for (int i = 0; i < row.display().size(); i++) {
          String value = row.display().get(i);
          if (value.isBlank()) continue;
          if (sheet.kind().equals("DESCRIPTION")) fields.add(value);
          else fields.add(sheet.columns().get(i).name() + "：" + value);
        }
        if (!fields.isEmpty()) {
          if (!sheet.kind().equals("DESCRIPTION"))
            chapter.append("第").append(row.sourceRow()).append("行 · ");
          chapter.append(String.join(" | ", fields)).append("\n");
        }
        if (content.length() + chapter.length() > MAX_CHARS) break;
      }
      if (content.length() + chapter.length() > MAX_CHARS) {
        omitted.add(sheet.name());
        continue;
      }
      included.add(sheet.name());
      count += sheet.rows().size();
      content.append(chapter).append("\n");
    }
    if (included.isEmpty()) {
      var tables =
          sheets.stream()
              .filter(
                  s -> s.kind().equals("TABLE") && Set.of("READY", "PARTIAL").contains(s.state()))
              .toList();
      if (tables.isEmpty()) throw Problem.invalid("没有识别到可用的业务表或说明页，请核对表头");
      // A table-only workbook may be published without adding its rows to the vector index.
      content.append("结构化工作表：").append(String.join("、", tables.stream().map(Sheet::name).toList()));
    }
    return new Extract(content.toString().strip(), count, included, omitted);
  }
}
