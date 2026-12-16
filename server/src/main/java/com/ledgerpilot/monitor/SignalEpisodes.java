package com.ledgerpilot.monitor;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** V1.1 5.9.1. A signal persists across observations; recovery requires a new valid delivery. */
@Service
public class SignalEpisodes {
  private final JdbcTemplate db;

  public SignalEpisodes(JdbcTemplate db) {
    this.db = db;
  }

  @Transactional
  public void observe(UUID scope, String signal, String message) {
    var closed =
        db.queryForList(
            """
            update signal_episode set closed_at=now(),observed_at=now()
            where scope_id=? and signal<>? and closed_at is null returning id
            """,
            UUID.class,
            scope,
            signal);
    for (var id : closed) notify(scope, id + ":closed", "交付异常已解除，核对结果以发布快照为准");
    if ("PUBLISHED".equals(signal)) return;
    var opened =
        db.queryForList(
            """
insert into signal_episode(scope_id,signal) values(?,?) on conflict do nothing returning id
""",
            UUID.class,
            scope,
            signal);
    if (!opened.isEmpty()) notify(scope, opened.getFirst() + ":open", message);
  }

  @Scheduled(fixedDelay = 60000)
  @Transactional
  public void repeat() {
    var rows =
        db.queryForList(
            """
update signal_episode e set occurrences=occurrences+1,observed_at=now(),
  last_sent=case when last_sent<=now()-interval '30 minutes' then now() else last_sent end
from scope s where e.scope_id=s.id and e.closed_at is null and e.signal=s.state
returning e.id,e.scope_id,e.occurrences,s.reason,e.last_sent=now() as due
""");
    for (var r : rows)
      if (Boolean.TRUE.equals(r.get("due")))
        notify(
            (UUID) r.get("scope_id"),
            r.get("id") + ":" + r.get("occurrences"),
            "持续异常 · " + r.get("reason"));
  }

  public void publish(UUID id, int revision, String message) {
    notify(id, id + ":" + revision, message);
  }

  private void notify(UUID scope, String cause, String message) {
    for (var name : List.of("U-SZ", "U-GZ", "U-HQ-INV", "U-HQ-SUM", "U-OPS"))
      db.update(
          "insert into notice(owner,cause,message) values(?,?,?) on conflict do nothing",
          name,
          cause,
          scope.toString().substring(0, 8) + " · " + message);
  }
}
