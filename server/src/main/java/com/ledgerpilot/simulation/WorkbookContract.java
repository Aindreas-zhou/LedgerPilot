package com.ledgerpilot.simulation;

import com.ledgerpilot.common.Problem;
import java.util.*;
import org.apache.poi.ss.usermodel.*;

/** SIM-R2 workbook. Only typed, allowlisted fields can become simulator input or AI evidence. */
final class WorkbookContract {
  private WorkbookContract() {}

  record Tab(String title, String table, String system, String fields) {
    List<String> columns() {
      return List.of(("系统:system 机构:org " + fields).split(" "));
    }

    boolean accepts(String source) {
      return switch (system) {
        case "ALL" -> true;
        case "SRC" -> !"GL".equals(source);
        default -> system.equals(source);
      };
    }
  }

  static final List<Tab> TABS =
      List.of(
          new Tab(
              "核心流水",
              "events",
              "CORE",
              "流水号:id 业务类型:kind 处理状态:state 金额分:amount 转入机构:to 应收手续费分:feeExpected 原流水号:original"
                  + " 所属流水号:parent 往来编号:pair"),
          new Tab("贷款流水", "events", "LOAN", "流水号:id 业务类型:kind 处理状态:state 金额分:amount"),
          new Tab(
              "核心分录",
              "entries",
              "CORE",
              "分录号:id 回执关联号:receiveId 角色:role 科目:account 借贷:side 金额分:fen 对手机构:peer 往来编号:pair"),
          new Tab(
              "贷款分录",
              "entries",
              "LOAN",
              "分录号:id 回执关联号:receiveId 角色:role 科目:account 借贷:side 金额分:fen"),
          new Tab("发送记录", "sends", "SRC", "发送号:id 流水号:event 发送秒:at 分录行数:count"),
          new Tab("来源分摊", "expected", "SRC", "分摊号:id 分录号:entryId 序号:number 目标标识:target 金额分:fen"),
          new Tab("总账回执", "acks", "GL", "回执号:id 流水号:event 回执秒:at 结果:status 返回码:code"),
          new Tab("总账接收", "receives", "GL", "接收号:id 流水号:eventId 接收状态:status"),
          new Tab(
              "总账凭证",
              "lines",
              "GL",
              "凭证行号:id 凭证号:journal 目标标识:token 科目:account 借贷:side 金额分:fen 过账状态:status 对手机构:peer"),
          new Tab("总账分摊", "actual", "GL", "分摊号:id 分录号:entryId 序号:number 目标标识:target 金额分:fen"),
          new Tab("运行日志", "logs", "ALL", "日志号:id 流水号:event 记录秒:at 事件码:code"),
          new Tab("日终批次", "close", "ALL", "批次号:id 完成秒:at 批次状态:status 声明行数:count 返回码:code"));
  static final Set<String> CASES =
      Set.of(
          "DUAL_OK",
          "DUAL_MIX",
          "DUAL_FAILURE",
          "DUAL_UNSENT",
          "DUAL_REPEAT",
          "DUAL_DELAY",
          "DUAL_REJECT",
          "DUAL_BATCH",
          "DUAL_MISSING",
          "DUAL_UNBALANCED",
          "DUAL_RECEIPT",
          "DUAL_POST",
          "DUAL_AMOUNT");
  private static final Set<String> OPTIONAL = Set.of("parent", "original", "pair", "peer");
  private static final Set<String> NUMBERS =
      Set.of("at", "count", "number", "amount", "fen", "feeExpected");
  private static final Map<String, String> CODES =
      Map.ofEntries(
          Map.entry("system", "CORE LOAN GL"),
          Map.entry("org", "SZ GZ"),
          Map.entry("to", "SZ GZ"),
          Map.entry("peer", "SZ GZ"),
          Map.entry("account", "DEP DUE LOAN FEE INTEREST"),
          Map.entry("side", "D C"),
          Map.entry("role", "T1 T2 F1 F2 X1 X2 X3 X4 L1 L2"),
          Map.entry("state", "SUCCESS FAILED PROCESSING"),
          Map.entry(
              "code",
              "OK BALANCE_LIMIT OUTBOX_PENDING DUPLICATE_SUPPRESSED ACCOUNT_MAPPING_MISSING"
                  + " CHECKPOINT_TIMEOUT"),
          Map.entry("CORE", "TRANSFER CHARGE REVERSAL REFUND"),
          Map.entry("LOAN", "DISBURSE REPAY INTEREST"),
          Map.entry("acks", "ACCEPTED REJECTED PROCESSING"),
          Map.entry("receives", "ACCEPTED REJECTED PROCESSING"),
          Map.entry("lines", "POSTED IMPORTED FAILED"),
          Map.entry("close", "DONE FAILED"));

  static Problem error(Row row, String issue) {
    return Problem.invalid(
        row.getSheet().getSheetName() + " 第 " + (row.getRowNum() + 1) + " 行 · " + issue);
  }

  static String text(Cell c) {
    if (c == null || c.getCellType() == CellType.BLANK) return "";
    if (c.getCellType() != CellType.STRING) throw error(c.getRow(), c.getAddress() + " 请使用文本值");
    return c.getStringCellValue().strip();
  }

  static Object parse(Row row, int index, String column, Tab tab) {
    var cell = row.getCell(index);
    String[] pair = column.split(":");
    String key = pair[1], label = pair[0];
    if (NUMBERS.contains(key)) {
      if (cell == null || cell.getCellType() != CellType.NUMERIC) throw error(row, label + " 需要整数");
      double n = cell.getNumericCellValue();
      long max =
          switch (key) {
            case "at" -> 172799;
            case "count", "number" -> 10000;
            default -> 999999999999L;
          };
      int min = Set.of("amount", "fen", "number").contains(key) ? 1 : 0;
      if (!Double.isFinite(n) || n != Math.rint(n) || n < min || n > max)
        throw error(row, label + " 须为 " + min + " 至 " + max + " 的整数");
      return (long) n;
    }
    String value = text(cell);
    if (value.isEmpty() && OPTIONAL.contains(key)) return null;
    String code =
        switch (key) {
          case "kind" -> tab.system;
          case "status" -> tab.table;
          default -> key;
        };
    if (CODES.containsKey(code)) {
      if (!Arrays.asList(CODES.get(code).split(" ")).contains(value))
        throw error(row, label + " 可选值为 " + CODES.get(code));
    } else if (!value.matches("[A-Z][A-Z0-9-]{0,46}")
        || value.matches(".*[0-9]{7}.*")
        || value.startsWith("SK-")) throw error(row, label + " 请使用模拟编号，仅含大写字母、短数字及连字符");
    return value;
  }
}
