package com.ledgerpilot.files;

import static com.ledgerpilot.files.WorkbookData.*;

import com.ledgerpilot.common.Documents;
import com.ledgerpilot.common.Problem;
import com.ledgerpilot.security.Access;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Data administrators confirm layouts using sheet and row metadata only. */
@RestController
@RequestMapping("/api/v1/workbook-reviews")
class WorkbookReview {
  record Decision(int headerRow, int headerLines, Map<String, String> aliases) {}

  private final Access access;
  private final JdbcTemplate db;
  private final Documents docs;
  private final WorkbookImports imports;
  private final WorkbookStore store;

  WorkbookReview(
      Access access,
      JdbcTemplate db,
      Documents docs,
      WorkbookImports imports,
      WorkbookStore store) {
    this.access = access;
    this.db = db;
    this.docs = docs;
    this.imports = imports;
    this.store = store;
  }

  @GetMapping
  Object queue() {
    access.require("DATA");
    return db.queryForList(
        """
        select w.asset_id,w.sheet_no,w.name,w.state,w.header_row,w.header_lines,
          w.metadata->>'前部非空行' as candidate_rows,r.updated_at
        from workbook_sheet w join resource r on r.id=w.asset_id and r.kind='FILE'
        where r.state='PARSED' and r.expires_at>now()
          and w.state in ('NEEDS_REVIEW','PARTIAL')
        order by r.updated_at desc,w.sheet_no limit 100
        """);
  }

  @PostMapping("/{file}/{sheet}")
  @Transactional
  Object confirm(@PathVariable UUID file, @PathVariable int sheet, @RequestBody Decision decision) {
    access.require("DATA");
    if (decision.headerRow < 1
        || decision.headerRow > 100
        || (decision.headerLines != 1 && decision.headerLines != 2))
      throw Problem.invalid("请输入第 1 至 100 行的表头位置和 1 或 2 行的表头层数");
    var aliases = Objects.requireNonNullElse(decision.aliases, Map.<String, String>of());
    if (aliases.size() > 256
        || aliases.entrySet().stream()
            .anyMatch(
                e ->
                    e.getKey().isBlank()
                        || e.getKey().length() > 100
                        || e.getValue() == null
                        || !e.getValue().matches("[A-Za-z_][A-Za-z0-9_]{0,63}")))
      throw Problem.invalid("字段别名须以字母或下划线开头，最多 64 个字符");
    if (db.queryForList(
            """
            select id from resource where id=? and kind='FILE' and state='PARSED'
              and expires_at>now() for update
            """,
            UUID.class,
            file)
        .isEmpty()) throw Problem.missing();
    var current = store.summary(file, sheet);
    if (!Set.of("NEEDS_REVIEW", "PARTIAL").contains(current.state()))
      throw Problem.conflict("当前工作表无待确认结构");
    var item = docs.get("FILE", file);
    if (!item.state().equals("PARSED") || !item.body().path("workbook").asBoolean())
      throw Problem.missing();
    var profile = new Profile(decision.headerRow, decision.headerLines, aliases);
    var ownerOrg = Access.org(item.owner());
    var parsed =
        WorkbookParser.parse(
            imports.original(item),
            (name, signature) ->
                name.equals(current.name())
                    ? profile
                    : store.profile(ownerOrg, name, signature).orElse(null));
    var target =
        parsed.stream()
            .filter(value -> value.number() == sheet)
            .findFirst()
            .orElseThrow(Problem::missing);
    if (target.columns().isEmpty()) throw Problem.invalid("所选行仍不能识别为表头，请核对源文件版式");
    store.replace(file, target);
    store.saveProfile(
        ownerOrg, target.name(), target.metadata().get("结构签名"), profile, access.user());
    db.update(
        "insert into audit_event(actor,action,target,decision,trace) values(?, 'WORKBOOK_LAYOUT',"
            + " ?, 'ALLOW', ?)",
        access.user(),
        file + ":" + sheet,
        "workbook-template");
    return Map.of("state", target.state(), "count", target.rows().size());
  }
}
