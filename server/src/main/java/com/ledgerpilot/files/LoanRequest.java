package com.ledgerpilot.files;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.common.Documents;
import java.util.*;
import java.util.regex.*;

/** Only literal identifiers from this conversation may reach the lookup. */
public record LoanRequest(String name, String customer, String application, String status) {
  private static final Pattern ID =
      Pattern.compile("(?i)(?<![A-Z0-9])(AP\\d{3,}|C\\d{4,})(?![A-Z0-9])");
  private static final Pattern PERSON =
      Pattern.compile(
          "(?:^|找|查|看|调出|检索|搜索|查询|知道|客户|姓名|申请人|借款人|[，：:"
              + " ])(?:一下|下|叫|为)?[\\s“「]*([\\p{IsHan}·]{2,5})[”」]?(?:这个人有|名下的?|的|\\s+)(?:所有|全部|历史|已通过的?|被拒绝的?)?(?:贷款|借款|信贷|申请资料|申请记录)");
  private static final Pattern NON_NAME =
      Pattern.compile(
          ".*(?:查|看|申请|贷款|帮我|资料|所有|全部|客户|我要|刚才|这笔|那个|我想|需要|这个|知道|没有|找|一下|谁|什么|个人|审批|企业|本人|通过|拒绝|提交|办理).*");

  public static boolean explicit(String q) {
    if (q.matches(".*(?:不要查|别查|取消|如何|流程|准入|政策|规定|怎么申请|需要什么|哪些材料|多少条|刚上传).*")) return false;
    return ID.matcher(q).find() || (q.matches(".*(?:申请|贷款|借款).*") && !person(q).isBlank());
  }

  public static boolean continues(String q, List<Documents.Item> history) {
    if (history.isEmpty()) return false;
    var previous = history.getFirst().body();
    if (previous.has("loanFilter")) {
      if (previous.path("choice").path("kind").asText().equals("identifier"))
        return valid(q) && q.length() <= 5 && !q.matches(".*(?:不清楚|算了|取消|谢谢|你好|手续费|本金|交易金额).*");
      return q.matches(
          "(?:那|再|我想|帮我)?(?:查|查一下|只看|看|仅看|只查|筛选)?(?:全部|所有|全部状态|拒绝|已拒绝|被拒|通过|已通过|未通过|没通过|获批|拒贷)(?:的|记录|申请|申请记录)?[呢吧。？?！!]*");
    }
    return q.matches("(?:可以|好的?|行)?[，, ]*(?:执行吧|执行|查吧|没有|不知道|直接查|都查)[。！!]?")
        && !parse(q, null, history).empty();
  }

  private static String person(String q) {
    var m = PERSON.matcher(q);
    while (m.find()) {
      String s = m.group(1).replaceFirst("^(?:请|帮我|只)?(?:查询|找|查|看|知道)(?:一下|下)?", "");
      if (valid(s)) return s;
    }
    return "";
  }

  private static boolean valid(String value) {
    return value.matches("[\\p{IsHan}·]{2,12}") && !NON_NAME.matcher(value).matches();
  }

  private static String literal(JsonNode args, String key, String q) {
    String s = args == null ? "" : args.path(key).asText("").strip();
    return s.length() <= 64 && q.contains(s) ? s : "";
  }

  public static LoanRequest parse(String q, JsonNode args, List<Documents.Item> history) {
    String customer = literal(args, "customer_id", q), app = literal(args, "apply_id", q);
    var ids = ID.matcher(q);
    while (ids.find()) {
      String id = ids.group().toUpperCase(Locale.ROOT);
      if (id.startsWith("AP")) app = id;
      else customer = id;
    }
    String name = literal(args, "name", q);
    if (!valid(name)) name = person(q);
    String status =
        q.matches(".*(?:拒绝|被拒|未通过|没通过|拒贷).*")
            ? "拒绝"
            : q.matches(".*(?:(?:只看|只查|仅看|筛选|看)?已通过|只看通过|只查通过|仅看通过|审批通过|通过的|获批|^通过).*") ? "通过" : "";
    if (!history.isEmpty() && name.isEmpty() && app.isEmpty() && customer.isEmpty()) {
      var previous = history.getFirst().body();
      if (previous.has("loanFilter")) {
        if (valid(q)
            && previous.path("choice").path("kind").asText().equals("identifier")
            && !q.matches(".*(?:全部|可以|执行|继续|通过|拒绝|获批|被拒|只看|看看|明细|历史|再来|不限|好的|不清楚).*")) name = q;
        else {
          var last = previous.path("loanFilter");
          name = last.path("name").asText("");
          customer = last.path("customer").asText("");
          app = last.path("application").asText("");
        }
      } else if (q.matches(".*(?:执行吧|查吧|可以|没有|不知道|直接查|都查).*")) {
        name =
            history.stream()
                .limit(4)
                .takeWhile(m -> m.body().path("plannedActions").path(0).asText().equals("CLARIFY"))
                .map(m -> person(m.body().path("question").asText()))
                .filter(s -> !s.isBlank())
                .findFirst()
                .orElse("");
      }
    }
    return new LoanRequest(name, customer, app, status);
  }

  // A dialog selection is only a reference to a visible row in the previous turn.
  // A new explicit identifier overrides it. Never use a client-supplied ID as a grant.
  public LoanRequest selected(String key, String q, List<Documents.Item> history) {
    if (key == null || key.isBlank() || !continues(q, history)) return this;
    var match =
        history
            .getFirst()
            .body()
            .path("applications")
            .valueStream()
            .filter(
                row ->
                    (row.path("version").asText()
                            + ":"
                            + (row.path("customer").asText().isBlank()
                                ? row.path("sheet").asText() + ":" + row.path("sourceRow").asInt()
                                : row.path("customer").asText()))
                        .equals(key))
            .findFirst()
            .orElseThrow(() -> com.ledgerpilot.common.Problem.invalid("客户选项已失效，请重新查询"));
    String id = match.path("customer").asText();
    return new LoanRequest(
        match.path("name").asText(),
        id,
        id.isBlank() ? match.path("application").asText() : "",
        status);
  }

  public boolean empty() {
    return name.isBlank() && customer.isBlank() && application.isBlank();
  }

  Map<String, String> conditions() {
    var fields = new LinkedHashMap<String, String>();
    if (!application.isEmpty()) fields.put("apply_id", application);
    if (!customer.isEmpty()) fields.put("cust_id", customer);
    if (!name.isEmpty()) fields.put("cust_name", name);
    if (!status.isEmpty()) fields.put("apply_status", status);
    return fields;
  }
}
