package com.ledgerpilot.conversation;

import com.ledgerpilot.common.*;
import com.ledgerpilot.monitor.MonitorOverview;
import com.ledgerpilot.query.*;
import com.ledgerpilot.security.Access;
import java.time.LocalDate;
import java.util.*;
import org.springframework.stereotype.Service;

/** §5.6/5.9 Operations evidence stays on one date, branch and set of revisions. */
@Service
final class OperationalTools {
  private final MonitorQuestion monitor;
  private final RunStore runs;
  private final Access access;

  OperationalTools(MonitorQuestion monitor, RunStore runs, Access access) {
    this.monitor = monitor;
    this.runs = runs;
    this.access = access;
  }

  record Reading(String text, int count, LocalDate day, String org, Map<UUID, Integer> versions) {}

  Reading monitor(String q, List<Documents.Item> history, Map<String, Object> body, Reading bound) {
    access.monitorOrg();
    MonitorOverview.Filter filter = null;
    if (bound != null) {
      if (bound.versions().size() != 1) throw Problem.denied();
      var scope = bound.versions().keySet().iterator().next().toString().substring(0, 8);
      var request = MonitorQuestion.filter(q, bound.org(), null);
      filter =
          new MonitorOverview.Filter(
              bound.day(), bound.org(), request.systems(), request.phase(), scope);
    }
    var values = new ArrayList<MonitorOverview.Result>();
    var text = monitor.read(q, history, body, filter, values::add);
    if (values.isEmpty()) return new Reading(text, 0, null, null, Map.of());
    var result = values.getFirst();
    if (bound != null && !bound.versions().equals(result.versions())) {
      body.remove("monitor");
      return new Reading("未找到同版监测数据，不能关联不同版本。", 0, bound.day(), bound.org(), Map.of());
    }
    var f = (MonitorOverview.Filter) body.get("monitor");
    return new Reading(text, result.days() + result.ends(), f.day(), f.org(), result.versions());
  }

  Reading selected(UUID id, String org, String summary) {
    access.orgScope(org);
    var run = runs.get(id);
    var issues = run.issues(org);
    var text = run.batch().day() + " " + org + " · " + tag(run) + " " + summary + detail(run, org);
    return new Reading(
        text, issues.size(), run.batch().day(), org, Map.of(run.scopeId(), run.revision()));
  }

  Reading reconcile(Reading bound) {
    access.orgScope(bound.org());
    var published = runs.observed(bound.versions());
    int count = 0;
    var lines = new ArrayList<String>();
    for (var run : published) {
      if (!Objects.equals(bound.versions().get(run.scopeId()), run.revision())
          || !bound.day().equals(run.batch().day())) throw Problem.denied();
      int issues = run.issues(bound.org()).size();
      count += issues;
      if (lines.size() < 12)
        lines.add(tag(run) + " " + issues + " 项差异或待确认" + detail(run, bound.org()));
    }
    int missing = bound.versions().size() - published.size();
    if (published.isEmpty()) {
      String unavailable =
          bound.day() + " · " + bound.org() + " " + missing + " 批同版日终对账结果未发布，无法判断账务差异。";
      return new Reading(unavailable, 0, bound.day(), bound.org(), bound.versions());
    }
    String text =
        bound.day()
            + " · "
            + bound.org()
            + " 同版日终对账（演练全链路）已发布 "
            + published.size()
            + " 批，已发布批次共 "
            + count
            + " 项差异或待确认。";
    if (missing > 0) text += missing + " 批同版结果未发布，不能判定已对齐。";
    if (published.size() > lines.size()) text += "仅列前 " + lines.size() + " 批。";
    return new Reading(
        text + "\n" + String.join("\n", lines), count, bound.day(), bound.org(), bound.versions());
  }

  private String detail(Published run, String org) {
    String note = run.batch().independentProof() ? "" : " 独立核验依据不足。";
    if (!access.canReadDetail()) return note;
    var issues = run.issues(org);
    return note
        + String.join(
            "",
            issues.stream()
                .limit(5)
                .map(f -> " · " + f.key() + " " + f.rule() + " " + f.code())
                .toList())
        + (issues.size() > 5 ? "（仅前 5 项）" : "");
  }

  private static String tag(Published run) {
    return "演练 " + run.scopeId().toString().substring(0, 8) + " v" + run.revision();
  }
}
