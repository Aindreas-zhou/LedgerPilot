package com.ledgerpilot.query;

import com.ledgerpilot.common.Problem;
import com.ledgerpilot.security.Access;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import org.springframework.web.bind.annotation.*;

/** 5.6. An explicit reference is required because two exercises on one day need not be related. */
@RestController
@RequestMapping("/api/v1/queries")
class PeriodAnalysis {
  private final RunStore runs;
  private final Access access;

  PeriodAnalysis(RunStore runs, Access access) {
    this.runs = runs;
    this.access = access;
  }

  record Comparison(UUID snapshotId, UUID baseId, String org, String metricCode, String period) {}

  @PostMapping("/comparison")
  Object compare(@RequestBody Comparison req) {
    access.orgScope(req.org);
    if (req.snapshotId == null
        || req.metricCode == null
        || !Set.of(
                "OUT_PRINCIPAL",
                "IN_PRINCIPAL",
                "NET_PRINCIPAL",
                "FEE_GROSS",
                "FEE_RETURN",
                "FEE_NET")
            .contains(req.metricCode)) throw Problem.invalid("请选择交易或手续费指标");
    var current = runs.get(req.snapshotId);
    var day = current.batch().day();
    var expected =
        switch (Objects.toString(req.period, "")) {
          case "YEAR" -> day.minusYears(1);
          case "MONTH" -> day.minusMonths(1);
          case "DAY" -> day.minusDays(1);
          default -> throw Problem.invalid("请选择比较周期");
        };
    var data = new LinkedHashMap<String, Object>();
    long now = current.metric(req.metricCode, req.org);
    data.put("current", Long.toString(now));
    data.put("expectedBaseDay", expected);
    data.put("unit", "分");
    if (req.baseId == null) {
      data.put("reason", "缺少基期快照");
      return data;
    }
    var base = runs.get(req.baseId);
    if (!base.batch().day().equals(expected)) throw Problem.invalid("基期业务日不匹配，应为 " + expected);
    long previous = base.metric(req.metricCode, req.org);
    var delta = BigDecimal.valueOf(now).subtract(BigDecimal.valueOf(previous));
    data.put("base", Long.toString(previous));
    data.put("delta", delta.toPlainString());
    if (previous <= 0) data.put("reason", previous == 0 ? "基期为零，无增长率" : "基期为负，仅展示差额");
    else
      data.put(
          "growth",
          delta
                  .movePointRight(2)
                  .divide(BigDecimal.valueOf(previous), 2, RoundingMode.HALF_UP)
                  .toPlainString()
              + "%");
    return data;
  }
}
