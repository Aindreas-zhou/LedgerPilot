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
  Preference settings() {
    return new Preference(
        Boolean.TRUE.equals(
            db.queryForObject(
                "select auto_memory from actor where code=?", Boolean.class, access.user())));
  }

  @GetMapping("/memories/{id}")
  Object get(@PathVariable UUID id) {
    var item = docs.own("MEMORY", id, access.user());
    var meta =
        db.queryForMap(
            """
select created_at,expires_at,(select count(*) from resource m where m.owner=? and m.kind like 'CHAT:%' and m.state='ACTIVE'
 and jsonb_exists(m.body->'usedMemories',cast(? as text))) as uses from resource where id=?
""",
            access.user(), id, id);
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
        Map.of(
            "content",
            input.content(),
            "origin",
            "个人修订",
            "sourceMessages",
            item.body().path("sourceMessages").valueStream().map(n -> n.asText()).toList(),
            "category",
            item.body().path("category").asText("personal")));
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
        Map.of("content", c.content, "origin", "个人填写", "category", "personal"),
        90);
  }

  private void validate(Candidate c) {
    if ("金额展示单位".equals(c.title)) throw Problem.invalid("请通过助手设置展示单位");
    if (c.content == null
        || c.content.isBlank()
        || c.content.length() > 500
        || MemoryGuard.sensitive(c.title + " " + c.content)
        || (c.title + " " + c.content).matches("(?is).*(\\d{8,}|sk-|private.key|密码|密钥|银行账号).*"))
      throw Problem.invalid("个人记忆只接收非敏感偏好或脱敏经验");
  }

  @PostMapping("/memories/{id}/confirm")
  @Transactional
  public Object confirm(@PathVariable UUID id, @RequestHeader("If-Match") int rev) {
    var m = docs.own("MEMORY", id, access.user());
    if (m.rev() != rev) throw new Problem(412, "VERSION_MISMATCH", "候选内容已改变");
    if (!m.state().equals("PENDING")) throw Problem.conflict("记忆不是待确认状态");
    if (m.body().path("category").asText().equals("summary"))
      db.update("update resource set expires_at=now()+interval '90 days' where id=?", m.id());
    return activate(m);
  }

  public boolean automatic() {
    return settings().autoMemory();
  }

  /** §5.9. Serialize concurrent observations and never activate a summary on behalf of the user. */
  @Transactional
  public Documents.Item learn(
      String type,
      String title,
      String content,
      String origin,
      UUID source,
      int count,
      boolean manual,
      List<UUID> support) {
    boolean summary = "summary".equals(type);
    boolean personal = "personal".equals(type);
    boolean pending = summary;
    if (!Set.of("summary", "habit", "personal", "preference").contains(type)
        || title.isBlank()
        || title.length() > 100
        || content.isBlank()
        || content.length() > 300
        || MemoryGuard.sensitive(title + " " + content)) return null;
    if (title.equals("金额展示单位") && !Set.of("元", "万元", "分").contains(content)) return null;
    if (title.equals("回答详略") && !Set.of("简洁", "详细").contains(content)) return null;
    Boolean auto =
        db.queryForObject(
            "select auto_memory from actor where code=? and active and epoch=? for update",
            Boolean.class,
            access.user(),
            access.epoch());
    if (!Boolean.TRUE.equals(auto) && !manual) return null;
    var current =
        docs.list("MEMORY", access.user()).stream()
            .filter(
                item ->
                    Set.of("PENDING", "ACTIVE").contains(item.state())
                        && item.title().equals(title))
            .toList();
    for (var item : current) {
      if (item.body().path("content").asText().equals(content)) {
        if (item.state().equals("ACTIVE") && !summary)
          db.update(
              "update resource set expires_at=now()+interval '180 days',updated_at=now() where"
                  + " id=?",
              item.id());
        return item;
      }
      if (item.state().equals("ACTIVE")
          && type.equals("habit")
          && !item.body().path("category").asText().equals("habit")) return null;
    }
    if (summary) {
      for (var previous : current) {
        if (previous.state().equals("PENDING")
            && previous.body().path("category").asText().equals("summary"))
          return docs.update(
              previous,
              access.user(),
              title,
              "PENDING",
              Map.of(
                  "content",
                  content,
                  "category",
                  type,
                  "origin",
                  origin,
                  "observations",
                  count,
                  "sourceMessages",
                  support));
      }
    }
    var body = new LinkedHashMap<String, Object>();
    body.put("category", type);
    body.put("content", content);
    body.put("origin", origin);
    body.put("observations", count);
    if (!support.isEmpty()) body.put("sourceMessages", support);
    if (source != null) body.put("sourceChat", source);
    var item =
        docs.create(
            "MEMORY",
            access.user(),
            "SELF",
            "PENDING",
            title,
            body,
            summary || personal ? 90 : 180);
    return pending ? item : activate(item);
  }

  @Transactional
  public Documents.Item rememberUnit(String unit) {
    return learn("preference", "金额展示单位", unit, "明确偏好", null, 1, false, List.of());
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

  public boolean chatVisible(UUID id) {
    return Boolean.TRUE.equals(
        db.queryForObject(
            "select exists (select from resource where kind='CHAT' and id=? and owner=? and"
                + " state='ACTIVE' and (expires_at is null or expires_at>now()) and"
                + " body->>'epoch'=?)",
            Boolean.class,
            id,
            access.user(),
            String.valueOf(access.epoch())));
  }

  public List<Documents.Item> live() {
    return docs.list("MEMORY", access.user());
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
  @Transactional
  public void delete(
      @PathVariable UUID id, @RequestHeader(value = "If-Match", required = false) Integer rev) {
    var item = docs.own("MEMORY", id, access.user());
    if (rev != null && rev != item.rev()) throw new Problem(412, "VERSION_MISMATCH", "记忆版本已改变");
    docs.delete(item, access.user());
    // Persist only opaque source IDs. Never retain the deleted memory's text or title.
    if (item.body().has("sourceMessages")
        && !"summary".equals(item.body().path("category").asText()))
      db.update(
          "update resource set body=jsonb_build_object('excludedMessages',?::jsonb) where id=? and"
              + " state='DELETED'",
          Json.write(item.body().path("sourceMessages")),
          id);
  }
}
