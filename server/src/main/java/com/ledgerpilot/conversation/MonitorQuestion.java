package com.ledgerpilot.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.common.Documents;
import com.ledgerpilot.monitor.MonitorOverview;
import com.ledgerpilot.monitor.MonitorOverview.*;
import com.ledgerpilot.security.Access;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** §5.6/5.9. Resolve a read-only monitoring request independently of any accounting run. */
@Service
final class MonitorQuestion {
  private static final List<String> ALL = List.of("CORE", "LOAN", "GL");
  private static final Map<String, String> SYSTEM =
      Map.of("CORE", "核心系统", "LOAN", "贷款系统", "GL", "总账系统");
  private static final Map<String, String> ORG = Map.of("SZ", "深圳分行", "GZ", "广州分行", "ALL", "授权全行");
  private static final Pattern SCOPE =
      Pattern.compile("(?i)(?<![a-z0-9])([a-f0-9]{8})(?![a-z0-9])");
  private final Access access;
  private final MonitorOverview overview;

  MonitorQuestion(Access access, MonitorOverview overview) {
    this.access = access;
    this.overview = overview;
  }

  // Guard the specific confusion between "系统有异常吗" and "对账有差异吗".
  static boolean direct(String q) {
    if (q.matches(
        "(?s).*(?:假设|如果|制度|规定|规范|操作流程|知识库|如何使用|怎么用|怎么配置|如何配置|对账|账务核对|快照|申请资料|贷款合同|不要查|不用查|别查|发起调查).*"))
      return false;
    return q.matches(
            "(?s).*(?:系统|日间|日终|批次|总账|分录|业务运行).*(?:异常|告警|故障|运行情况|运行状态|运行如何|运行怎么样|正常|延迟|漏发|拒绝|超期|重复发送|出问题|报错).*")
        || q.matches("(?s).*(?:异常|故障|告警).*(?:哪个系统|业务系统|核心系统|贷款系统|总账系统).*")
        || q.matches("(?:今天|今日|昨天|昨日|前天)(?:有|有没有|有哪些|有什么|出现了)(?:什么|哪些)?(?:异常|故障|告警)[吗呢？?。]*");
  }

  static List<BusinessIntent> route(String q, String context, List<BusinessIntent> actions) {
    if (actions.size() != 1) return actions;
    boolean follow =
        "MONITOR".equals(context)
            && q.matches(
                "(?:那|只看|再看|看一下|具体|是|那就|查一下|还有)*(?:日间|日终|白天|深圳|广州|全行|总账|核心|贷款|哪个系统|什么原因|原因|为什么|有几条|今天|昨天|前天)(?:系统|分行|的)?[呢吗啊？?。]*");
    if ((direct(q) || follow)
        && !Set.of(
                BusinessIntent.EXPORT_CHAT,
                BusinessIntent.PREFERENCE,
                BusinessIntent.REMEMBER,
                BusinessIntent.SHARE,
                BusinessIntent.RECALL)
            .contains(actions.getFirst())) return List.of(BusinessIntent.MONITOR);
    return actions;
  }

  String answer(String q, List<Documents.Item> history, Map<String, Object> body) {
    return read(q, history, body, null, r -> {});
  }

  String read(
      String q,
      List<Documents.Item> history,
      Map<String, Object> body,
      Filter bound,
      java.util.function.Consumer<Result> observed) {
    if (BusinessAssistant.UNSUPPORTED_PERIOD.matcher(q).find()) return "运行监测一次查一个业务日，请指定日期。";
    String allowed = access.monitorOrg();
    var previous = history.isEmpty() ? null : history.getFirst().body().get("monitor");
    Filter filter;
    try {
      filter = bound == null ? filter(q, allowed, previous) : bound;
    } catch (DateTimeParseException invalid) {
      return "请提供有效的业务日期，例如 2026-12-17。";
    }
    if (!allowed.equals("ALL") && !allowed.equals(filter.org()))
      return "当前账号仅可查看" + ORG.get(allowed) + "的运行监测。";
    boolean reason = q.matches("(?s).*(?:原因|为什么|怎么回事|分析|详情|具体情况|排查|怎么了|怎么回事儿).*");
    var result = overview.read(filter, reason);
    observed.accept(result);
    LocalDate day = result.day() == null ? filter.day() : result.day();
    body.put(
        "monitor", new Filter(day, filter.org(), filter.systems(), filter.phase(), filter.scope()));
    body.put(
        "dataLabel", "运行监测 · " + (day == null ? "暂无业务日" : day) + " · " + ORG.get(filter.org()));
    return format(filter, result, reason && !access.user().equals("U-SOURCE"));
  }

  static Filter filter(String q, String allowed, JsonNode previous) {
    var day = BusinessAssistant.requestedDay(q);
    boolean again =
        previous != null
            && !q.matches("(?s).*(?:重新查全部|所有演练|所有业务系统|全部业务系统).*")
            && !(day != null && q.matches(".*(?:业务系统|运行监测|所有系统|全行).*"));
    if (again && day == null && previous.path("day").isTextual())
      day = LocalDate.parse(previous.path("day").asText());
    boolean sz = q.contains("深圳"), gz = q.contains("广州");
    String org =
        q.contains("全行") || sz && gz
            ? "ALL"
            : sz ? "SZ" : gz ? "GZ" : again ? previous.path("org").asText(allowed) : allowed;
    // "日终对账" describes the reconciliation run, not the monitoring window.
    boolean daytime = q.contains("日间") || q.contains("白天");
    boolean end = q.replaceAll("日终\\s*(?:的\\s*)?(?:对账|账务|核对)", "").contains("日终");
    String phase =
        daytime && end || q.contains("全天")
            ? ""
            : daytime ? "DAY" : end ? "END" : again ? previous.path("phase").asText() : "";
    var systems = new ArrayList<String>();
    if (q.contains("核心")) systems.add("CORE");
    if (q.contains("贷款系统")
        || q.contains("贷款") && !q.matches("(?is).*(?:贷款合同|贷款申请|LC[0-9]{3,}|AP[0-9]{3,}).*"))
      systems.add("LOAN");
    if (q.contains("总账")) systems.add("GL");
    if (systems.isEmpty() && again && !q.matches(".*(?:所有系统|哪个系统|各系统|三个系统|业务系统).*"))
      previous
          .path("systems")
          .forEach(
              s -> {
                if (ALL.contains(s.asText())) systems.add(s.asText());
              });
    var match = SCOPE.matcher(q);
    String scope =
        match.find()
            ? match.group(1).toLowerCase(Locale.ROOT)
            : again && BusinessAssistant.requestedDay(q) == null
                ? previous.path("scope").asText()
                : "";
    return new Filter(day, org, systems.isEmpty() ? ALL : List.copyOf(systems), phase, scope);
  }

  static String format(Filter f, Result r, boolean reason) {
    var day = r.day() == null ? f.day() : r.day();
    var out = new StringBuilder();
    if (day != null) out.append(day).append(" ");
    out.append(ORG.get(f.org())).append(" ");
    if (!f.scope().isEmpty()) out.append("演练 ").append(f.scope()).append(" ");
    if (f.systems().size() < ALL.size())
      out.append(f.systems().stream().map(SYSTEM::get).collect(Collectors.joining("、")));
    if (!f.phase().isEmpty()) out.append(phase(f.phase()));
    out.append("运行监测");
    if (r.frames() == 0) return out + "暂无观测数据，无法判断是否有异常。";
    int count = r.days() + r.ends();
    int expected =
        r.scopes()
            * f.systems().size()
            * (f.org().equals("ALL") ? 2 : 1)
            * (f.phase().isEmpty() ? 2 : 1);
    if (count == 0) out.append("在已有观测中未发现异常");
    else out.append("发现 ").append(count).append(" 条异常");
    if (f.phase().isEmpty() && count > 0)
      out.append("（日间 ").append(r.days()).append(" 条，日终 ").append(r.ends()).append(" 条）");
    out.append("。");
    if (r.scopes() > 1) out.append("按 ").append(r.scopes()).append(" 次独立演练的最新版本分别统计。");
    if (r.frames() < expected) out.append("部分观测缺失，未覆盖的范围无法判断。");
    if (count > r.findings().size())
      out.append("仅列出前 ").append(r.findings().size()).append(" 条，完整记录见运行监测。");
    for (var hit : r.findings()) {
      out.append("\n• ")
          .append(phase(hit.phase()))
          .append(" · ")
          .append(ORG.get(hit.org()))
          .append(" · ")
          .append(SYSTEM.get(hit.system()))
          .append(" · ")
          .append(hit.name());
      if (hit.key() != null) out.append(" ").append(hit.key());
      out.append("（").append(hit.scope()).append(" v").append(hit.revision()).append("）");
      if (reason)
        out.append(hit.cause() == null ? "\n  暂无可用的原因分析。" : "\n  AI 分析的可能原因：" + hit.cause());
    }
    return out.toString();
  }

  private static String phase(String value) {
    return value.equals("DAY") ? "日间" : "日终";
  }
}
