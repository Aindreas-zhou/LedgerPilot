package com.ledgerpilot.common;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Persistence primitives only. Each domain controls its own sharing and lifecycle rules. */
@Repository
public class Documents {
  public record Item(
      UUID id,
      String kind,
      String owner,
      String scope,
      String state,
      String title,
      JsonNode body,
      int rev,
      Instant updatedAt) {}

  private final JdbcTemplate db;

  public Documents(JdbcTemplate db) {
    this.db = db;
  }

  private final RowMapper<Item> map =
      (r, n) ->
          new Item(
              r.getObject("id", UUID.class),
              r.getString("kind"),
              r.getString("owner"),
              r.getString("scope"),
              r.getString("state"),
              r.getString("title"),
              Json.parse(r.getString("body")),
              r.getInt("rev"),
              r.getTimestamp("updated_at").toInstant());
  private static final String LIVE =
      " and state<>'DELETED' and (expires_at is null or expires_at>now()) ";

  @Transactional
  public Item create(
      String kind, String user, String scope, String state, String title, Object body, int days) {
    checkTitle(title);
    UUID id = UUID.randomUUID();
    db.update(
        """
        insert into resource(id,kind,owner,scope,state,title,body,expires_at)
        values (?,?,?,?,?,?,?::jsonb,case when ?>0 then now()+?*interval '1 day' end)
        """,
        id,
        kind,
        user,
        scope,
        state,
        title.trim(),
        Json.write(body),
        days,
        days);
    return get(kind, id);
  }

  public Item get(String kind, UUID id) {
    return db.query("select * from resource where kind=? and id=?" + LIVE, map, kind, id).stream()
        .findFirst()
        .orElseThrow(Problem::missing);
  }

  public Item own(String kind, UUID id, String user) {
    var item = get(kind, id);
    if (!item.owner.equals(user)) throw Problem.missing();
    return item;
  }

  public List<Item> list(String kind, String user) {
    return db.query(
        "select * from resource where kind=? and owner=?"
            + LIVE
            + " order by updated_at desc, created_at desc, id desc limit 100",
        map,
        kind,
        user);
  }

  public List<Item> shared(String kind, String state, String org) {
    return db.query(
        "select * from resource where kind=? and state=? and scope in ('ALL',?)"
            + LIVE
            + " order by updated_at desc limit 100",
        map,
        kind,
        state,
        org);
  }

  @Transactional
  public Item update(Item before, String user, String title, String state, Object body) {
    checkTitle(title);
    db.update(
        "insert into resource_history values(?,?,?::jsonb,?,?,now()) on conflict do nothing",
        before.id,
        before.rev,
        Json.write(before.body),
        before.state,
        user);
    int n =
        db.update(
            """
            update resource set title=?,body=?::jsonb,state=?,rev=rev+1,updated_at=now()
            where id=? and rev=? and state<>'DELETED'
            """,
            title,
            Json.write(body),
            state,
            before.id,
            before.rev);
    if (n != 1) throw new Problem(412, "VERSION_MISMATCH", "内容已变化，请刷新");
    return get(before.kind, before.id);
  }

  @Transactional
  public void delete(Item item, String owner) {
    if (!item.owner.equals(owner)) throw Problem.missing();
    db.update("delete from resource_history where resource_id=?", item.id);
    if (db.update(
            "update resource set body='{}',title='已删除',state='DELETED',rev=rev+1 where id=? and"
                + " rev=?",
            item.id,
            item.rev)
        != 1) throw Problem.conflict("内容已变化");
  }

  private void checkTitle(String title) {
    if (title == null || title.isBlank() || title.length() > 200)
      throw Problem.invalid("标题长度应为1–200字符");
  }
}
