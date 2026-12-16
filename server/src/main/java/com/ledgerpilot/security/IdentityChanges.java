package com.ledgerpilot.security;

import com.ledgerpilot.common.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** §5.11 A simulated identity change needs two different actors. */
@RestController
@RequestMapping("/api/v1/admin")
class IdentityChanges {
  private final Access access;
  private final JdbcTemplate db;
  private final Documents docs;

  IdentityChanges(Access access, JdbcTemplate db, Documents docs) {
    this.access = access;
    this.db = db;
    this.docs = docs;
  }

  record Request(String user, boolean active, String reason) {}

  record Review(String decision, String reason) {}

  @GetMapping("/subjects")
  Object subjects() throws IOException {
    access.require("AUTH", "AUDIT");
    var names = new Properties();
    try (var stream = Files.newInputStream(Path.of(".secrets/users"))) {
      names.load(stream);
    }
    for (var name : names.stringPropertyNames())
      db.update("insert into actor(code) values(?) on conflict do nothing", name);
    return db.queryForList("select code,epoch,active from actor order by code");
  }

  @GetMapping("/changes")
  Object changes() {
    access.require("AUTH", "AUDIT");
    return docs.list("IAM", "U-AUTH");
  }

  @PostMapping("/changes")
  Object submit(@RequestBody Request r) {
    access.require("AUTH");
    if (r.user == null || Set.of("U-AUTH", "U-AUDIT").contains(r.user)) throw Problem.denied();
    if (r.reason == null || r.reason.isBlank()) throw Problem.invalid("需要说明原因");
    var ep =
        db.queryForList(
            "select epoch from actor where code=? and active<>?", Long.class, r.user, r.active);
    if (ep.isEmpty()) throw Problem.conflict("主体不存在或状态未变化");
    return docs.create(
        "IAM",
        access.user(),
        "ALL",
        "PENDING",
        r.user + (r.active ? " 启用" : " 停用"),
        Map.of("code", r.user, "reason", r.reason, "active", r.active, "epoch", ep.getFirst()),
        0);
  }

  @PostMapping("/changes/{id}/review")
  @Transactional
  public Object review(
      @PathVariable UUID id, @RequestBody Review r, @RequestHeader("If-Match") int rev) {
    access.require("AUDIT");
    var m = docs.get("IAM", id);
    if (!m.state().equals("PENDING") || m.rev() != rev) throw Problem.conflict("变更已失效");
    if (r.reason == null
        || r.reason.isBlank()
        || !Set.of("PUBLISHED", "REJECTED").contains(r.decision)) throw Problem.invalid("需要复核意见");
    var b = m.body();
    if (r.decision.equals("PUBLISHED")
        && db.update(
                "update actor set active=?,epoch=epoch+1 where code=? and epoch=?",
                b.get("active").asBoolean(),
                b.get("code").asText(),
                b.get("epoch").asLong())
            != 1) throw Problem.conflict("授权版本冲突");
    ((com.fasterxml.jackson.databind.node.ObjectNode) b).put("review", r.reason);
    return docs.update(m, access.user(), m.title(), r.decision, b);
  }
}
