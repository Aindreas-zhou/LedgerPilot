package com.ledgerpilot.agent;

import com.ledgerpilot.common.Json;
import com.ledgerpilot.common.Problem;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 5.11.1. Bind a short-lived opaque capability to one lease and current actor. */
@Component
class Delegations {
  record Grant(String owner, long epoch, UUID taskId, UUID runId, String target) {}

  private final JdbcTemplate db;

  Delegations(JdbcTemplate db) {
    this.db = db;
  }

  String issue(UUID taskId, int attempt) {
    String token = UUID.randomUUID().toString() + UUID.randomUUID();
    int rows =
        db.update(
            """
update ai_task set ticket_hash=?,ticket_expiry=least(lease_until,now()+interval '160 seconds')
where id=? and attempt=? and state='RUNNING' and lease_until>now()
""",
            Json.hash(token),
            taskId,
            attempt);
    if (rows != 1) throw Problem.denied();
    return token;
  }

  void revoke(String token) {
    db.update(
        "update ai_task set ticket_hash=null,ticket_expiry=null where ticket_hash=?",
        Json.hash(token));
  }

  Grant authorize(String token) {
    if (token.length() != 72) throw Problem.denied();
    return db
        .query(
            """
            select t.owner,t.epoch,t.id,t.run_id,t.target from ai_task t
            join actor a on a.code=t.owner and a.active and a.epoch=t.epoch
            where t.ticket_hash=? and t.ticket_expiry>now() and t.lease_until>now()
            and t.state='RUNNING' for share of a
            """,
            (r, n) ->
                new Grant(
                    r.getString(1),
                    r.getLong(2),
                    r.getObject(3, UUID.class),
                    r.getObject(4, UUID.class),
                    r.getString(5)),
            Json.hash(token))
        .stream()
        .findFirst()
        .orElseThrow(Problem::denied);
  }
}
