package com.ledgerpilot.files;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ledgerpilot.common.*;
import com.ledgerpilot.security.Access;
import java.util.*;
import org.springframework.stereotype.Service;

/** §5.6, §5.8. The model can follow a visible row, never specify an asset, column or SQL. */
@Service
public class CreditTools {
  private final Access access;
  private final PublishedWorkbooks books;
  private final WorkbookStore store;
  private final LoanApplications applications;

  CreditTools(
      Access access, PublishedWorkbooks books, WorkbookStore store, LoanApplications applications) {
    this.access = access;
    this.books = books;
    this.store = store;
    this.applications = applications;
  }

  public static final int LIMIT = 20;

  public record Result(String summary, int count, List<ObjectNode> rows) {}

  public Result lookup(
      boolean contracts,
      String q,
      JsonNode args,
      List<Documents.Item> history,
      String selection,
      Map<String, Object> body) {
    access.detail();
    String org = Access.org(access.user());
    JsonNode previous = prior(q, args, history, selection, body);
    if (body.containsKey("choice")) return new Result("上次查到多笔记录，请选择要继续核对的那一笔。", 0, List.of());
    if (previous != null) {
      var found = follow(contracts ? "contracts" : "applications", previous);
      if (!contracts && !found.rows().isEmpty()) {
        body.put("applications", found.rows());
        body.put("loanFilter", new LoanRequest("", "", previous.path("application").asText(), ""));
        body.put("loanVersion", previous.path("version").asText());
      }
      return found;
    }
    if (!contracts) {
      var summary = applications.answer(q, args, history, selection, body);
      var hits = Json.MAPPER.valueToTree(body.get("applications"));
      return new Result(
          summary,
          hits.size(),
          hits.valueStream().limit(LIMIT).map(CreditTools::application).toList());
    }
    var filter = ContractFilter.parse(q, args);
    if (!history.isEmpty()
        && history.getFirst().body().has("contractFilter")
        && filter.contract().isEmpty()
        && filter.application().isEmpty()
        && filter.customer().isEmpty()
        && (q.matches(".*(?:加上|再筛|其中|只看|只要|限定|换成|改成|去查|查吧|执行吧|接着|继续).*")
            || !q.contains("合同") && !filter.empty())) {
      filter =
          filter.extend(
              Json.MAPPER.convertValue(
                  history.getFirst().body().get("contractFilter"), ContractFilter.class));
    }
    if (filter.empty() && q.matches(".*(?:执行|查吧|没有|不知道|继续|去查|帮我查).*")) {
      for (var message : history.stream().limit(4).toList()) {
        var text = message.body().path("question").asText();
        if (text.contains("合同")) {
          filter = ContractFilter.parse(text, null);
          break;
        }
        if (message.body().has("applications")) break;
      }
    }
    if (filter.empty()) {
      body.put("choice", Map.of("kind", "contract", "title", "查询哪份贷款合同？"));
      return new Result("提供合同金额、还款方式、合同号、申请编号或客户号中的任意一项即可。", 0, List.of());
    }
    body.put("contractFilter", filter);
    var sources = books.sources(org);
    var seen = new HashSet<String>();
    var rows = new ArrayList<ObjectNode>();
    for (var book : sources) {
      if (book.ready() && seen.add(book.digest())) rows.addAll(contracts(book, filter, org));
    }
    var result = result("贷款合同", rows);
    if (sources.stream().anyMatch(b -> !b.ready()))
      return new Result(result.summary() + "部分工作簿尚在导入。", result.count(), result.rows());
    return result;
  }

  // Only a re-authorized history record can bind an ordinal or pronoun. A new search supersedes it.
  private JsonNode prior(
      String q,
      JsonNode args,
      List<Documents.Item> history,
      String selection,
      Map<String, Object> body) {
    if (history.isEmpty()
        || LoanRequest.continues(q, history)
        || LoanRequest.explicit(q)
        || !ContractFilter.parse(q, args).empty()) return null;
    int index = args == null ? 0 : args.path("previous_index").asInt(0);
    if (index == 0
        && !q.matches(
            ".*(?:这笔|该笔|那笔|上一笔|第一笔|它的|对应的|为什么|原因|降额|审批意见|合规|符合规定|是否符合|制度依据|这份|那份|他的|她的).*"))
      return null;
    for (var message : history.stream().limit(4).toList()) {
      var b = message.body();
      var rows = b.has("applications") ? b.path("applications") : b.path("loanEvidence");
      if (rows.isEmpty()) {
        if (b.has("loanEvidence") || b.has("loanFilter")) return null;
        continue;
      }
      var matches =
          rows.valueStream()
              .filter(r -> r.path("tool").asText().equals(rows.path(0).path("tool").asText()))
              .filter(
                  r ->
                      selection == null
                          || selection.isBlank()
                          || (r.path("version").asText() + ":" + r.path("customer").asText())
                              .equals(selection))
              .toList();
      if (matches.size() > 1
          && (index > matches.size()
              || !q.matches(".*(?:第[一二三四五六七八九十0-9]+|最后一|最早|最新|首笔|第一|上面第).*"))) {
        var options =
            matches.stream()
                .map(r -> r.path("contract").asText(r.path("application").asText()))
                .filter(code -> code.matches("[A-Za-z0-9_-]{1,64}"))
                .distinct()
                .limit(LIMIT)
                .toList();
        if (options.size() > 1) {
          body.put(
              "choice",
              Map.of("kind", "record", "title", "要核对哪一笔？", "prompt", q, "options", options));
          body.put("loanEvidence", matches.stream().limit(LIMIT).toList());
          body.put("loanOrg", Access.org(access.user()));
          return null;
        }
      }
      if (index == 0 && (matches.size() == 1 || q.contains("第一笔"))) index = 1;
      if (index < 1 || index > matches.size()) return null;
      return matches.get(index - 1);
    }
    return null;
  }

  public Result follow(String action, JsonNode target) {
    access.detail();
    String org = Access.org(access.user());
    var book =
        books.sources(org).stream()
            .filter(
                s ->
                    s.ready()
                        && s.id().toString().equals(target.path("version").asText())
                        && s.rev() == target.path("revision").asInt())
            .findFirst()
            .orElseThrow(Problem::missing);
    String id = target.path("application").asText("");
    if (id.isBlank()) throw Problem.invalid("来源缺少申请编号");
    String customer = target.path("customer").asText("");
    if (action.equals("contracts"))
      return result("贷款合同", contracts(book, new ContractFilter("", id, customer, null, ""), org));
    var request = new LoanRequest("", customer, id, "");
    var hits = applications.find(book, request, org);
    if (action.equals("applications"))
      return result(
          "贷款申请", hits.stream().map(h -> application(Json.MAPPER.valueToTree(h))).toList());
    if (!action.equals("approvals")) throw Problem.denied();
    // Approval rows have no org field. Require an unambiguous in-scope application in this same
    // version.
    if (hits.size() != 1 || !uniqueApplication(book, id))
      return new Result("无法唯一关联有效申请，未读取审批记录。", 0, List.of());
    var rows = new ArrayList<ObjectNode>();
    for (var sheet : store.summaries(book.id())) {
      var pos = LoanApplications.columns(sheet);
      if (!sheet.tabular() || !pos.keySet().containsAll(Set.of("apply_id", "node", "opinion")))
        continue;
      var filter = new WorkbookStore.Filter(pos.get("apply_id"), id);
      for (var row : store.rows(book.id(), sheet.number(), 0, sheet.count(), filter)) {
        var fields = new LoanApplications.Cells(pos, row);
        rows.add(
            source(book, sheet, row)
                .put("application", id)
                .put("node", fields.get("node"))
                .put("decision", fields.get("action"))
                .put("opinion", fields.get("opinion"))
                .put("time", fields.get("approval_time")));
      }
    }
    rows.sort(Comparator.comparing(r -> r.path("time").asText()));
    return result("审批记录", rows);
  }

  private boolean uniqueApplication(PublishedWorkbooks.Source book, String id) {
    long count = 0;
    for (var sheet : store.summaries(book.id())) {
      var pos = LoanApplications.columns(sheet);
      if (sheet.tabular() && pos.keySet().containsAll(Set.of("apply_id", "cust_name", "apply_amt")))
        count +=
            store.count(
                book.id(), sheet.number(), new WorkbookStore.Filter(pos.get("apply_id"), id));
    }
    return count == 1;
  }

  private static ObjectNode application(JsonNode row) {
    ObjectNode out = (ObjectNode) row.deepCopy();
    var requested = ContractFilter.decimal(row.path("amount").asText());
    var approved = ContractFilter.decimal(row.path("approved").asText());
    if (requested != null && approved != null)
      out.put("reduction", requested.subtract(approved).toPlainString());
    return out;
  }

  private static Result result(String table, List<ObjectNode> rows) {
    String summary =
        rows.isEmpty()
            ? "在当前授权范围内未查到匹配的" + table + "。"
            : "查到 "
                + rows.size()
                + " 条"
                + table
                + "。"
                + (rows.size() > LIMIT ? "仅展示前 " + LIMIT + " 条。" : "");
    return new Result(summary, rows.size(), rows.stream().limit(LIMIT).toList());
  }

  private static ObjectNode source(
      PublishedWorkbooks.Source book, WorkbookStore.Summary sheet, WorkbookData.Row row) {
    return Json.MAPPER
        .createObjectNode()
        .put("version", book.id().toString())
        .put("revision", book.rev())
        .put("file", book.file())
        .put("sheet", sheet.name())
        .put("sourceRow", row.sourceRow());
  }

  private List<ObjectNode> contracts(
      PublishedWorkbooks.Source book, ContractFilter filter, String org) {
    var branches = applications.branches(book.id(), store.summaries(book.id()));
    var rows = new ArrayList<ObjectNode>();
    for (var sheet : store.summaries(book.id())) {
      var pos = LoanApplications.columns(sheet);
      if (!sheet.tabular()
          || !pos.keySet().containsAll(Set.of("contract_id", "loan_amt", "repay_method"))) continue;
      var key =
          filter.contract().isBlank()
              ? null
              : new WorkbookStore.Filter(pos.get("contract_id"), filter.contract());
      for (var row : store.rows(book.id(), sheet.number(), 0, sheet.count(), key)) {
        var fields = new LoanApplications.Cells(pos, row);
        String code = fields.get("branch_id");
        var branch = branches.get(code);
        if (!LoanApplications.visible(org, branch) || !filter.matches(fields)) continue;
        rows.add(
            source(book, sheet, row)
                .put("contract", fields.get("contract_id"))
                .put("application", fields.get("apply_id"))
                .put("customer", fields.get("cust_id"))
                .put("branch", branch == null ? code : branch.label())
                .put("amount", fields.get("loan_amt"))
                .put("rate", fields.get("annual_rate"))
                .put("term", fields.get("loan_term"))
                .put("method", fields.get("repay_method"))
                .put("start", fields.get("start_date"))
                .put("due", fields.get("due_date"))
                .put("status", fields.get("status")));
      }
    }
    return rows;
  }
}
