package com.ledgerpilot.schedules;

import com.ledgerpilot.common.Problem;
import java.time.LocalTime;
import java.util.UUID;
import java.util.regex.Pattern;

/** 5.9.2. Only approved read operations can enter a preview. Approval is separate. */
final class ScheduleText {
  private ScheduleText() {}

  private static final Pattern FORM =
      Pattern.compile(
          "^(每天|每日|每个业务日|每周|一次)([01]?[0-9]|2[0-3])[:：]([0-5][0-9])(检查交付|检查对账|查询转出本金|生成日终报告|异常提醒)$");

  static Schedules.Plan parse(String text, UUID scope) {
    if (text.length() > 100) throw Problem.invalid("任务描述过长");
    var m = FORM.matcher(text.replaceAll("\\s+", ""));
    if (!m.matches()) throw Problem.invalid("请明确周期、时间与只读动作，例如每天 08:30 检查交付。调查、重跑和自动导出不能加入计划。");
    String recurrence =
        switch (m.group(1)) {
          case "每个业务日" -> "BUSINESS_DAY";
          case "每周" -> "WEEKLY";
          case "一次" -> "ONCE";
          default -> "DAILY";
        };
    String type =
        switch (m.group(4)) {
          case "查询转出本金" -> "QUERY";
          case "生成日终报告" -> "REPORT";
          case "异常提醒" -> "ALERT";
          default -> "CHECK";
        };
    return new Schedules.Plan(
        m.group(4),
        type,
        LocalTime.of(Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))),
        recurrence,
        scope,
        null);
  }
}
