package com.ledgerpilot.files;

import java.util.*;

final class WorkbookData {
  private WorkbookData() {}

  record Column(int index, String name, String key) {}

  record Row(int sourceRow, List<Object> cells, List<String> display) {}

  record Issue(int row, String severity, String message) {}

  record Profile(int headerRow, int headerLines, Map<String, String> aliases) {}

  record Sheet(
      int number,
      String name,
      String kind,
      String state,
      int headerRow,
      int headerLines,
      List<Column> columns,
      Map<String, String> metadata,
      List<Issue> issues,
      int skipped,
      List<Row> rows) {}
}
