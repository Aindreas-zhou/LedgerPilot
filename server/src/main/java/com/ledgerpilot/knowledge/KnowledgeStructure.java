package com.ledgerpilot.knowledge;

import java.util.*;
import java.util.regex.Pattern;

/** §5.8. Preserve source lines, numbered clauses, table rows and original text offsets. */
final class KnowledgeStructure {
  record Unit(int ordinal, String section, String locator, String text, int start, int end) {}

  private record Line(int number, int start, int end, String text) {}

  private record Boundary(int level, String title) {}

  private static final Pattern LINES = Pattern.compile("\\R");
  private static final Pattern MARKDOWN = Pattern.compile("^(#{1,6})\\s+(.+)");
  private static final Pattern CHAPTER = Pattern.compile("^第[一二三四五六七八九十百零0-9]+([章节篇部分])\\s*.*");
  private static final Pattern CLAUSE =
      Pattern.compile(
          "^(第[一二三四五六七八九十百零0-9]+条|[0-9]{1,3}[.．、)）](?![0-9])|[（(][一二三四五六七八九十百零0-9]+[)）]|[一二三四五六七八九十]+、)\\s*.*");
  private static final Pattern ROW = Pattern.compile("^第\\s*(\\d+)\\s*行\\s*[:：·]?.*");
  private static final Pattern SENTENCE = Pattern.compile("[。；;！？!?]\\s*");
  private static final int UNIT_LIMIT = 1400;

  private KnowledgeStructure() {}

  static List<Unit> parse(String original, String kind) {
    var result = new ArrayList<Unit>();
    var headings = new TreeMap<Integer, String>();
    List<Line> rule = new ArrayList<>();
    String ruleLabel = "";
    String tableContext = "";
    for (var line : lines(original)) {
      var heading = heading(line.text, kind);
      var tableRow = ROW.matcher(line.text);
      var clause = CLAUSE.matcher(line.text);
      boolean table = tableRow.matches() || line.text.contains(" | ");
      boolean numbered = clause.matches() && !table;
      if (heading != null
          || line.text.isBlank()
          || table
          || numbered
          || line.text.startsWith("字段顺序：")) {
        add(result, original, rule, section(headings), ruleLabel);
        rule.clear();
        ruleLabel = "";
      }
      if (heading != null) {
        headings.tailMap(heading.level, true).clear();
        headings.put(heading.level, heading.title);
        tableContext = "";
      } else if (line.text.startsWith("字段顺序：")) {
        tableContext = line.text;
        add(result, original, List.of(line), section(headings), "表头");
      } else if (table) {
        String label =
            tableRow.matches() ? "第 " + tableRow.group(1) + " 行" : "第 " + line.number + " 段";
        String path = section(headings);
        if (!tableContext.isBlank() && path.isBlank()) path = "数据表";
        add(result, original, List.of(line), path, label);
      } else if (numbered) {
        ruleLabel = clauseLabel(clause.group(1));
        rule.add(line);
      } else if (!line.text.isBlank()) {
        // A continuation line inside a numbered rule remains attached to the condition.
        if (!rule.isEmpty()) rule.add(line);
        else add(result, original, List.of(line), section(headings), "");
      }
    }
    add(result, original, rule, section(headings), ruleLabel);
    // An otherwise heading-only publication remains available for literal search.
    if (result.isEmpty() && !original.isBlank()) {
      for (var line : lines(original))
        if (!line.text.isBlank()) add(result, original, List.of(line), "", "");
    }
    return List.copyOf(result);
  }

  private static Boundary heading(String text, String kind) {
    var md = MARKDOWN.matcher(text);
    if (md.matches()) return new Boundary(md.group(1).length(), clip(md.group(2), 90));
    var chapter = CHAPTER.matcher(text);
    if (chapter.matches() && text.length() <= 100)
      return new Boundary(chapter.group(1).equals("节") ? 2 : 1, clip(text, 90));
    if (kind.equals("EXPERIENCE") && text.matches("^(案例|事件|经验案例)\\s*[一二三四五六七八九十0-9：:].{0,70}$"))
      return new Boundary(2, text);
    return null;
  }

  private static String clauseLabel(String token) {
    if (token.startsWith("第")) return token;
    String number = token.replaceAll("[^一二三四五六七八九十百零0-9]", "");
    return number.isBlank() ? token : "第 " + number + " 条";
  }

  private static String section(Map<Integer, String> headings) {
    return clip(String.join(" / ", headings.values()), 115);
  }

  private static void add(
      List<Unit> result, String original, List<Line> span, String section, String label) {
    if (span.isEmpty()) return;
    var first = span.getFirst();
    var last = span.getLast();
    String leaf = label.isBlank() ? "第 " + first.number + " 段" : label;
    String locator = section.isBlank() ? leaf : section + " · " + leaf;
    int start = first.start, end = last.end;
    int part = 0;
    while (start < end) {
      int stop = boundary(original, start, end, UNIT_LIMIT);
      String text = original.substring(start, stop).strip();
      if (!text.isBlank())
        result.add(
            new Unit(
                result.size() + 1,
                section,
                part == 0 ? locator : locator + "（续 " + (part + 1) + "）",
                text,
                start,
                stop));
      start = stop;
      part++;
    }
  }

  static int boundary(String text, int start, int end, int limit) {
    if (end - start <= limit) return end;
    int stop = start + limit;
    if (Character.isLowSurrogate(text.charAt(stop))) stop--;
    var matcher = SENTENCE.matcher(text).region(start, stop);
    int punctuation = -1;
    while (matcher.find()) punctuation = matcher.end();
    return punctuation >= start + (limit / 2) ? punctuation : stop;
  }

  static String clip(String text, int limit) {
    if (text.length() <= limit) return text;
    return text.substring(0, Character.isLowSurrogate(text.charAt(limit)) ? limit - 1 : limit);
  }

  private static List<Line> lines(String text) {
    var rows = new ArrayList<Line>();
    var matcher = LINES.matcher(text);
    int start = 0;
    while (matcher.find()) {
      rows.add(line(text, rows.size() + 1, start, matcher.start()));
      start = matcher.end();
    }
    rows.add(line(text, rows.size() + 1, start, text.length()));
    return rows;
  }

  private static Line line(String text, int number, int start, int end) {
    while (start < end && Character.isWhitespace(text.charAt(start))) start++;
    while (end > start && Character.isWhitespace(text.charAt(end - 1))) end--;
    return new Line(number, start, end, text.substring(start, end));
  }
}
