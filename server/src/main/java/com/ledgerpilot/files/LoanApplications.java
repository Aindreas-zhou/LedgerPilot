package com.ledgerpilot.files;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ledgerpilot.common.Documents;
import com.ledgerpilot.common.Problem;
import com.ledgerpilot.security.Access;
import java.util.*;
import org.springframework.stereotype.Service;

/**
 * §5.6, §5.8. Exact, parameter-bound lookups over published Excel rows. Policy RAG remains
 * separate. Do not send credentials or customer contact data to the model.
 */
@Service
public class LoanApplications {
  private final Access access;
  private final PublishedWorkbooks published;
  private final WorkbookStore store;

  LoanApplications(Access access, PublishedWorkbooks published, WorkbookStore store) {
    this.access = access;
    this.published = published;
    this.store = store;
  }

  record Branch(String city, String label) {}

  record Hit(
      UUID version,
      int revision,
      String file,
      String sheet,
      int sourceRow,
      String customer,
      String name,
      String application,
      String product,
      String amount,
      String submitted,
      String status,
      String branch,
      String channel,
      String term,
      String purpose,
      String reason,
      String approved) {}

  static Map<String, Integer> columns(WorkbookStore.Summary sheet) {
    var positions = new HashMap<String, Integer>();
    for (int i = 0; i < sheet.columns().size(); i++) {
      var c = sheet.columns().get(i);
      if (positions.put(c.key(), i) != null) return Map.of();
    }
    return positions;
  }

  record Cells(Map<String, Integer> positions, WorkbookData.Row row) {
    String get(String key) {
      Integer pos = positions.get(key);
      return pos == null || pos >= row.display().size()
          ? ""
          : Objects.toString(row.display().get(pos), "").strip();
    }
  }

  // Never infer a city from a branch code, customer residence or the name of a file.
  Map<String, Branch> branches(UUID id, List<WorkbookStore.Summary> sheets) {
    var result = new HashMap<String, Branch>();
    var duplicate = new HashSet<String>();
    for (var sheet : sheets) {
      if (!sheet.tabular() || !sheet.name().matches("机构信息表?|机构表|网点信息表?|branch(es)?")) continue;
      var pos = columns(sheet);
      if (!pos.keySet().containsAll(Set.of("branch_id", "city"))) continue;
      for (var row : store.rows(id, sheet.number(), 0, sheet.count(), null)) {
        var fields = new Cells(pos, row);
        String branch = fields.get("branch_id");
        if (branch.isEmpty()) continue;
        if (result.putIfAbsent(branch, new Branch(fields.get("city"), fields.get("branch_name")))
            != null) duplicate.add(branch);
      }
    }
    duplicate.forEach(result::remove);
    return result;
  }

  static boolean visible(String org, Branch branch) {
    return switch (org) {
      case "ALL" -> true;
      case "SZ" -> branch != null && Set.of("深圳", "深圳市").contains(branch.city);
      case "GZ" -> branch != null && Set.of("广州", "广州市").contains(branch.city);
      default -> false;
    };
  }

  List<Hit> find(PublishedWorkbooks.Source source, LoanRequest query, String org) {
    var sheets = store.summaries(source.id());
    var branches = branches(source.id(), sheets);
    var hits = new ArrayList<Hit>();
    for (var sheet : sheets) {
      if (!sheet.tabular() || !sheet.kind().equals("TABLE")) continue;
      var pos = columns(sheet);
      if (!pos.containsKey("apply_id")
          || !pos.containsKey("cust_name")
          || !(pos.containsKey("apply_amt") || sheet.name().contains("申请"))) continue;
      var filters = query.conditions();
      if (!pos.keySet().containsAll(filters.keySet())) continue;
      var primary = filters.entrySet().iterator().next();
      var filter = new WorkbookStore.Filter(pos.get(primary.getKey()), primary.getValue());
      for (var row : store.rows(source.id(), sheet.number(), 0, sheet.count(), filter)) {
        var c = new Cells(pos, row);
        var code = c.get("branch_id");
        var branch = branches.get(code);
        if (!visible(org, branch)
            || filters.entrySet().stream().anyMatch(e -> !c.get(e.getKey()).equals(e.getValue())))
          continue;
        var label = branch == null || branch.label.isBlank() ? code : branch.label;
        hits.add(
            new Hit(
                source.id(),
                source.rev(),
                source.file(),
                sheet.name(),
                row.sourceRow(),
                c.get("cust_id"),
                c.get("cust_name"),
                c.get("apply_id"),
                c.get("prod_name"),
                c.get("apply_amt"),
                c.get("apply_time"),
                c.get("apply_status"),
                label,
                c.get("apply_channel"),
                c.get("apply_term"),
                c.get("apply_purpose"),
                c.get("reject_reason"),
                c.get("final_amt")));
      }
    }
    return hits;
  }

  public String answer(
      String q,
      JsonNode args,
      List<Documents.Item> history,
      String selection,
      Map<String, Object> body) {
    access.detail();
    var base = LoanRequest.parse(q, args, history);
    var query = base.selected(selection, q, history);
    String version =
        query != base
            ? selection.split(":", 2)[0]
            : LoanRequest.continues(q, history)
                ? history.getFirst().body().path("loanVersion").asText("")
                : "";
    if (!version.isEmpty()) body.put("loanVersion", version);
    body.put("loanFilter", query);
    if (query.empty()) {
      body.put("choice", Map.of("kind", "identifier", "title", "查谁的贷款申请？"));
      return "提供姓名、客户号、申请编号中的任意一项即可查询。";
    }
    String org = Access.org(access.user());
    var sources = published.sources(org);
    if (sources.isEmpty()) return "当前可见的企业知识库中没有已发布且生效的 Excel 工作簿。";
    boolean pending = sources.stream().anyMatch(s -> !s.ready());
    var seen = new HashSet<String>();
    var hits = new ArrayList<Hit>();
    for (var source : sources)
      if (source.ready()
          && (version.isEmpty() || source.id().toString().equals(version))
          && seen.add(source.digest())) hits.addAll(find(source, query, org));
    if (!access.current(access.user(), access.epoch())) throw Problem.denied();
    String note = pending ? "部分工作簿正在导入，可稍后再查。" : "";
    if (hits.isEmpty()) return "在当前授权范围内的已入库申请中未查到匹配记录。" + note;
    hits.sort(Comparator.comparing(Hit::submitted).reversed().thenComparing(Hit::application));
    body.put("applications", hits);
    body.put("loanOrg", org);
    long groups =
        hits.stream()
            .map(
                h ->
                    h.version
                        + ":"
                        + (h.customer.isBlank() ? h.sheet + ":" + h.sourceRow : h.customer))
            .distinct()
            .count();
    if (groups > 1) body.put("choice", Map.of("kind", "customer", "title", "选择要查看的客户"));
    String who =
        query.name().isBlank()
            ? ""
            : "“"
                + query.name()
                + "”"
                + (query.customer().isEmpty() ? "" : "（" + query.customer() + "）")
                + "的";
    return "查到"
        + who
        + " "
        + hits.size()
        + " 笔贷款申请"
        + (groups > 1 ? "，分属 " + groups + " 组客户记录，可按客户查看或查看全部。" : "。")
        + note;
  }

  /** Re-check visibility on every history read, including after expiry or revocation. */
  public Documents.Item project(Documents.Item item) {
    var hits = item.body().path("applications");
    var evidence = item.body().path("loanEvidence");
    if (!hits.isArray() && !evidence.isArray()) return item;
    String org = Access.org(access.user());
    if (access.canReadDetail() && org.equals(item.body().path("loanOrg").asText())) {
      var valid = new HashSet<String>();
      for (var source : published.sources(org))
        if (source.ready()) valid.add(source.id() + ":" + source.rev());
      if (java.util.stream.Stream.concat(hits.valueStream(), evidence.valueStream())
          .allMatch(
              h -> valid.contains(h.path("version").asText() + ":" + h.path("revision").asInt())))
        return item;
    }
    var clean = (ObjectNode) item.body().deepCopy();
    clean.remove(
        List.of(
            "applications",
            "choice",
            "loanFilter",
            "loanOrg",
            "loanVersion",
            "contractFilter",
            "loanEvidence",
            "loanRefs",
            "policyRefs",
            "knowledgeEvidence",
            "operationEvidence",
            "reactSteps",
            "toolSteps",
            "replyRequestId"));
    clean.put("answer", "信贷资料的来源已失效或不可见，请重新查询。");
    return new Documents.Item(
        item.id(),
        item.kind(),
        item.owner(),
        item.scope(),
        item.state(),
        item.title(),
        clean,
        item.rev(),
        item.updatedAt());
  }
}
