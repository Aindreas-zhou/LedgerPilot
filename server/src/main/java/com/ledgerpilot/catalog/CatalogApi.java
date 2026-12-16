package com.ledgerpilot.catalog;

import com.ledgerpilot.common.*;
import com.ledgerpilot.security.Access;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class CatalogApi {
  private final Documents docs;
  private final Access access;
  private final JdbcTemplate db;

  CatalogApi(Documents docs, Access access, JdbcTemplate db) {
    this.docs = docs;
    this.access = access;
    this.db = db;
  }

  record Definition(
      String systemCode,
      String objectCode,
      String title,
      List<String> fields,
      String metric,
      List<String> grain) {}

  record Review(String decision, String reason) {}

  record Sample(String org, LocalDate day, List<Map<String, String>> rows) {}

  @GetMapping("/configs")
  Object configs() {
    access.require("DATA", "REVIEW");
    return docs.list("CONFIG", "U-DATA");
  }

  @PostMapping("/configs")
  Object submit(@RequestBody Definition d) {
    access.require("DATA");
    if (d.systemCode == null
        || d.objectCode == null
        || d.metric == null
        || d.fields == null
        || d.grain == null
        || !d.systemCode.matches("[A-Z][A-Z0-9_]{1,31}")
        || !d.objectCode.matches("[A-Z][A-Z0-9_]{1,31}")) throw Problem.invalid("系统与对象编码须为大写英文标识");
    if (d.fields.size() > 100
        || new HashSet<>(d.fields).size() != d.fields.size()
        || d.grain.isEmpty()
        || !d.fields.containsAll(d.grain)
        || !d.fields.containsAll(List.of("org", "day", d.metric))
        || d.fields.stream().anyMatch(f -> !f.matches("[a-zA-Z][a-zA-Z0-9_]{0,47}")))
      throw Problem.invalid("字段、粒度、机构、日期或度量定义不完整");
    return docs.create("CONFIG", access.user(), "ALL", "PENDING", d.title, d, 0);
  }

  @Transactional
  @PostMapping("/configs/{id}/review")
  public Object publish(
      @PathVariable UUID id, @RequestBody Review r, @RequestHeader("If-Match") int rev) {
    access.require("REVIEW");
    var draft = docs.get("CONFIG", id);
    if (rev != draft.rev() || !"PENDING".equals(draft.state())) throw Problem.conflict("当前版本不可审核");
    if (r.reason == null
        || r.reason.isBlank()
        || !Set.of("PUBLISHED", "REJECTED").contains(r.decision)) throw Problem.invalid("需要审核意见");
    return docs.update(draft, access.user(), draft.title(), r.decision, draft.body());
  }

  @GetMapping("/catalog/objects")
  Object list() {
    access.data();
    return docs.shared("CONFIG", "PUBLISHED", "ALL");
  }

  @PostMapping("/simulations/objects/{id}")
  Object deliver(@PathVariable UUID id, @RequestBody Sample data) {
    access.require("SIM");
    var item = docs.get("CONFIG", id);
    if (!"PUBLISHED".equals(item.state())) throw Problem.denied();
    var d = Json.MAPPER.convertValue(item.body(), Definition.class);
    if (data.org == null
        || data.rows == null
        || !Set.of("SZ", "GZ").contains(data.org)
        || data.rows.size() > 10000
        || data.day == null) throw Problem.invalid("样本范围不正确");
    var keys = new HashSet<List<String>>();
    long total = 0;
    for (var row : data.rows) {
      if (row == null
          || row.values().stream().anyMatch(Objects::isNull)
          || !row.keySet().equals(Set.copyOf(d.fields))
          || !data.org.equals(row.get("org"))
          || !data.day.toString().equals(row.get("day"))
          || !keys.add(d.grain.stream().map(row::get).toList()))
        throw Problem.invalid("列定义、主键或批次范围不符");
      if (!row.get(d.metric).matches("[0-9]{1,14}")) throw Problem.invalid("金额必须为非负整数分");
      total = Math.addExact(total, Long.parseLong(row.get(d.metric)));
    }
    return docs.create(
        "DATASET:" + id,
        access.user(),
        data.org,
        "PUBLISHED",
        item.title(),
        Map.of("data", data, "total", total, "checked", false),
        0);
  }

  @GetMapping("/catalog/objects/{id}/metrics")
  Object metric(@PathVariable UUID id, @RequestParam String org) {
    access.orgScope(org);
    if (!Set.of("SZ", "GZ").contains(org)) throw Problem.invalid("选择一个机构");
    return docs.shared("DATASET:" + id, "PUBLISHED", org).stream()
        .map(
            x ->
                Map.of(
                    "day",
                    x.body().get("data").get("day"),
                    "org",
                    org,
                    "fen",
                    x.body().get("total"),
                    "reconciliation",
                    "未配置"))
        .toList();
  }
}
