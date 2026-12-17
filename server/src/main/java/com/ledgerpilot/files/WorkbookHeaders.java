package com.ledgerpilot.files;

import com.ledgerpilot.files.WorkbookData.Column;
import com.ledgerpilot.files.WorkbookData.Profile;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;

/** Detect actual header bands. A workbook title alone is insufficient evidence of a header. */
final class WorkbookHeaders {
  record Band(int row, int depth, List<Column> columns) {}

  private static final Map<String, String> ALIASES =
      Map.ofEntries(
          Map.entry("申请编号", "apply_id"),
          Map.entry("申请流水号", "apply_id"),
          Map.entry("贷款申请编号", "apply_id"),
          Map.entry("客户编号", "cust_id"),
          Map.entry("客户姓名", "cust_name"),
          Map.entry("申请人姓名", "cust_name"),
          Map.entry("借款人姓名", "cust_name"),
          Map.entry("姓名", "cust_name"),
          Map.entry("城市", "city"),
          Map.entry("所在城市", "city"),
          Map.entry("机构名称", "branch_name"),
          Map.entry("申请状态", "apply_status"),
          Map.entry("申请日期", "apply_time"),
          Map.entry("申请时间", "apply_time"),
          Map.entry("产品名称", "prod_name"),
          Map.entry("申请渠道", "apply_channel"),
          Map.entry("申请期限", "apply_term"),
          Map.entry("贷款用途", "apply_purpose"),
          Map.entry("拒绝原因", "reject_reason"),
          Map.entry("审批金额", "final_amt"),
          Map.entry("客户号", "cust_id"),
          Map.entry("合同编号", "contract_id"),
          Map.entry("贷款合同编号", "contract_id"),
          Map.entry("贷款金额", "loan_amt"),
          Map.entry("合同金额", "loan_amt"),
          Map.entry("还款方式", "repay_method"),
          Map.entry("贷款期限", "loan_term"),
          Map.entry("年利率", "annual_rate"),
          Map.entry("合同状态", "status"),
          Map.entry("审批节点", "node"),
          Map.entry("审批意见", "opinion"),
          Map.entry("审批结果", "action"),
          Map.entry("审批时间", "approval_time"),
          Map.entry("合同号", "contract_id"),
          Map.entry("申请金额", "apply_amt"),
          Map.entry("还款金额", "repay_amt"),
          Map.entry("逾期余额", "overdue_amt"),
          Map.entry("逾期金额", "overdue_amt"),
          Map.entry("机构编号", "branch_id"),
          Map.entry("业务日期", "biz_day"));
  private static final Set<String> META =
      Set.of("机构", "支行", "所属机构", "分行", "业务日期", "报表日期", "统计期间", "金额单位", "单位", "制表人");
  private static final Pattern NUMERIC = Pattern.compile("^[+\\-]?[0-9,.]+%?$|^\\d{4}[-/.年].*");

  private WorkbookHeaders() {}

  static Band detect(Sheet source, NavigableMap<Integer, List<String>> rows, Profile profile) {
    if (profile != null)
      return band(source, rows, profile.headerRow(), profile.headerLines(), profile.aliases());
    Band strongest = null;
    int strongestScore = 0;
    for (var entry : rows.entrySet()) {
      int index = entry.getKey();
      var labels = entry.getValue().stream().filter(v -> !v.isBlank()).toList();
      boolean singleHeader =
          labels.size() == 1
              && normalized(labels.getFirst())
                  .matches("id|date|name|amount|(?:.+)?(?:编号|名称|金额|备注|日期|标识)");
      if (index > 80 || (labels.size() < 2 && !singleHeader) || isMeta(entry.getValue())) continue;
      // A merged header band has visible parent labels and a second label row.
      int depth = mergedHeader(source, index, entry.getValue(), rows.get(index + 1)) ? 2 : 1;
      var candidate = band(source, rows, index, depth, Map.of());
      if (candidate == null) continue;
      int score = score(candidate, rows);
      if (score > strongestScore) {
        strongest = candidate;
        strongestScore = score;
      }
      // Prefer the earliest strongly supported header over data far below it.
      if (score >= 12) return candidate;
    }
    return strongestScore >= 8 ? strongest : null;
  }

  private static int score(Band band, NavigableMap<Integer, List<String>> rows) {
    var after = rows.tailMap(band.row + band.depth, true).values().stream().limit(5).toList();
    if (after.isEmpty()) return 8; // An empty data template can still have a valid header.
    int edge = band.columns.getLast().index();
    int following =
        (int)
            after.stream()
                .filter(
                    row -> row.size() > band.columns.getFirst().index() && row.size() <= edge + 1)
                .count();
    if (following == 0) return 0;
    boolean identifier =
        band.columns.stream().anyMatch(c -> c.key().contains("_") || c.name().endsWith("编号"));
    return 7 + following + (identifier ? 3 : 0) + (band.depth == 2 ? 2 : 0);
  }

  private static boolean mergedHeader(Sheet sheet, int row, List<String> top, List<String> bottom) {
    if (bottom == null || bottom.size() < 2) return false;
    long descriptive = bottom.stream().filter(WorkbookHeaders::label).count();
    if (descriptive < 2 || descriptive * 2 < bottom.size()) return false;
    return sheet.getMergedRegions().stream()
        .anyMatch(
            m ->
                m.getFirstRow() == row - 1
                    && (m.getLastColumn() > m.getFirstColumn() || m.getLastRow() == row)
                    && m.getFirstColumn() < top.size());
  }

  private static Band band(
      Sheet sheet,
      NavigableMap<Integer, List<String>> rows,
      int row,
      int depth,
      Map<String, String> aliases) {
    var top = rows.get(row);
    var bottom = depth == 2 ? rows.get(row + 1) : top;
    if (top == null || bottom == null) return null;
    int end = Math.max(top.size(), bottom.size());
    var positions = new ArrayList<Column>();
    var used = new HashSet<String>();
    for (int c = 0; c < end; c++) {
      String parent = expanded(sheet, rows, row, c);
      String child = depth == 2 ? expanded(sheet, rows, row + 1, c) : parent;
      String title =
          parent.isBlank() || parent.equals(child)
              ? child
              : child.isBlank() ? parent : parent + " / " + child;
      if (title.isBlank()) {
        if (!positions.isEmpty()) return null;
        continue;
      }
      if (!label(title)) return null;
      String key = aliases.getOrDefault(title, canonical(title));
      if (!used.add(key)) return null;
      positions.add(new Column(c, title, key));
    }
    return positions.isEmpty() ? null : new Band(row, depth, List.copyOf(positions));
  }

  private static String expanded(
      Sheet sheet, NavigableMap<Integer, List<String>> rows, int row, int col) {
    String found = at(rows.get(row), col);
    if (!found.isBlank()) return found;
    for (CellRangeAddress range : sheet.getMergedRegions()) {
      if (range.isInRange(row - 1, col))
        return at(rows.get(range.getFirstRow() + 1), range.getFirstColumn());
    }
    return "";
  }

  static String at(List<String> cells, int index) {
    return cells == null || index >= cells.size() ? "" : cells.get(index);
  }

  static String normalized(String text) {
    return Normalizer.normalize(text, Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);
  }

  static String canonical(String text) {
    String value = normalized(text);
    return ALIASES.getOrDefault(value, value.replaceAll("\\s+", "_"));
  }

  private static boolean label(String text) {
    return !text.isBlank() && text.length() <= 100 && !NUMERIC.matcher(text).matches();
  }

  static boolean isMeta(List<String> row) {
    String first = row.stream().filter(v -> !v.isBlank()).findFirst().orElse("");
    return META.contains(normalized(first).split("[:：]", 2)[0].strip());
  }

  static Map<String, String> metadata(NavigableMap<Integer, List<String>> rows, int header) {
    var result = new LinkedHashMap<String, String>();
    for (var entry : rows.headMap(header, false).entrySet()) {
      var values = entry.getValue().stream().filter(v -> !v.isBlank()).toList();
      if (values.isEmpty()) continue;
      var first = values.getFirst().split("[:：]", 2);
      String label = first[0].strip();
      if (META.contains(label)) {
        var value =
            first.length == 2
                ? first[1].strip()
                : String.join(" ", values.subList(1, values.size()));
        if (!value.isBlank()) result.put(label, value);
      } else if (values.size() == 1 && values.getFirst().length() < 160) {
        result.putIfAbsent("标题", values.getFirst());
      }
    }
    return result;
  }
}
