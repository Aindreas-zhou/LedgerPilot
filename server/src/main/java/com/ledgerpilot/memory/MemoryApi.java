package com.ledgerpilot.memory;

import com.ledgerpilot.common.*;
import com.ledgerpilot.security.Access;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class MemoryApi {
  private final Documents docs;
  private final JdbcTemplate db;
  private final Access access;

  public MemoryApi(Documents docs, JdbcTemplate db, Access access) {
    this.docs = docs;
    this.db = db;
    this.access = access;
  }

  public record Candidate(String title, String content) {}

  record Preference(boolean autoMemory) {}

  @GetMapping("/memories")
  public Object list() {
    return docs.list("MEMORY", access.user());
  }

  @GetMapping("/me/preferences")
  Object settings() {
    return new Preference(
        Boolean.TRUE.equals(
            db.queryForObject(
                "select auto_memory from actor where code=?", Boolean.class, access.user())));
  }

  @GetMapping("/memories/{id}")
  Object get(@PathVariable UUID id) {
    var item = docs.own("MEMORY", id, access.user());
    var meta = db.queryForMap("select created_at,expires_at from resource where id=?", id);
    return Map.of("memory", item, "retention", meta);
  }

  @PatchMapping("/memories/{id}")
  @Transactional
  public Object revise(
      @PathVariable UUID id, @RequestBody Candidate input, @RequestHeader("If-Match") int rev) {
    var item = docs.own("MEMORY", id, access.user());
    if (item.rev() != rev) throw new Problem(412, "VERSION_MISMATCH", "记忆版本已改变");
    if (!item.title().equals(input.title())) throw Problem.invalid("更正时请保留同一记忆名称");
    validate(input);
    if (!Set.of("ACTIVE", "PENDING").contains(item.state())) throw Problem.conflict("旧版记忆已停用");
    return docs.update(
        item,
        access.user(),
        item.title(),
        "PENDING",
        Map.of("content", input.content(), "origin", "个人修订"));
  }

  @PatchMapping("/me/preferences")
  Object preferences(@RequestBody Preference p) {
    db.update("update actor set auto_memory=? where code=?", p.autoMemory, access.user());
    return p;
  }

  @PostMapping("/memories")
  public Object propose(@RequestBody Candidate c) {
    validate(c);
    return docs.create(
        "MEMORY",
        access.user(),
        "SELF",
        "PENDING",
        c.title,
        Map.of("content", c.content, "origin", "个人填写"),
        90);
  }

  private void validate(Candidate c) {
    if ("金额展示单位".equals(c.title)) throw Problem.invalid("请通过助手设置展示单位");
    if (c.content == null
        || c.content.isBlank()
        || c.content.length() > 500
        || (c.title + " " + c.content).matches("(?is).*(\\d{8,}|sk-|private.key|密码|密钥|银行账号).*"))
      throw Problem.invalid("个人记忆只接收非敏感偏好或脱敏经验");
  }

  @PostMapping("/memories/{id}/confirm")
  @Transactional
  public Object confirm(@PathVariable UUID id, @RequestHeader("If-Match") int rev) {
    var m = docs.own("MEMORY", id, access.user());
    if (m.rev() != rev) throw new Problem(412, "VERSION_MISMATCH", "候选内容已改变");
    if (!m.state().equals("PENDING")) throw Problem.conflict("记忆不是待确认状态");
    return activate(m);
  }

  @Transactional
  public Documents.Item rememberUnit(String unit) {
    if (!Set.of("元", "万元", "分").contains(unit)) throw Problem.invalid("未允许自动保存的内容");
    if (!db.queryForObject(
        "select auto_memory from actor where code=?", Boolean.class, access.user())) return null;
    db.queryForObject(
        "select code from actor where code=? for update", String.class, access.user());
    var existing =
        docs.list("MEMORY", access.user()).stream()
            .filter(x -> x.title().equals("金额展示单位") && x.state().equals("ACTIVE"))
            .findFirst();
    if (existing.isPresent() && existing.get().body().path("content").asText().equals(unit)) {
      db.update(
          "update resource set updated_at=now(),expires_at=now()+interval '180 days' where id=?",
          existing.get().id());
      return existing.get();
    }
    var m =
        docs.create(
            "MEMORY",
            access.user(),
            "SELF",
            "PENDING",
            "金额展示单位",
            Map.of("content", unit, "origin", "对话偏好"),
            180);
    return existing.isPresent() ? m : activate(m);
  }

  private Documents.Item activate(Documents.Item m) {
    db.queryForObject(
        "select code from actor where code=? for update", String.class, access.user());
    db.update(
        "update resource set state='SUPERSEDED',rev=rev+1 where owner=? and kind='MEMORY' and"
            + " title=? and state='ACTIVE'",
        access.user(),
        m.title());
    return docs.update(m, access.user(), m.title(), "ACTIVE", m.body());
  }

  public List<Documents.Item> confirmed() {
    return docs.list("MEMORY", access.user()).stream()
        .filter(m -> "ACTIVE".equals(m.state()))
        .toList();
  }

  public String unit() {
    return confirmed().stream()
        .filter(m -> "金额展示单位".equals(m.title()))
        .map(m -> m.body().path("content").asText())
        .filter(x -> Set.of("元", "万元", "分").contains(x))
        .findFirst()
        .orElse("元");
  }

  @DeleteMapping("/memories/{id}")
  void delete(@PathVariable UUID id) {
    docs.delete(docs.own("MEMORY", id, access.user()), access.user());
  }
}
