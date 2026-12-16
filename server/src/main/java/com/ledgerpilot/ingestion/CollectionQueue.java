package com.ledgerpilot.ingestion;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Design 5.1.3. Persist the pending work before acknowledging a page of source changes. */
@Service
public class CollectionQueue {
  record Change(long sequence, UUID scope) {}

  private final JdbcTemplate db;

  CollectionQueue(JdbcTemplate db) {
    this.db = db;
  }

  public Map<String, Object> health() {
    return db.queryForMap(
        """
        select case when not enabled then 'PAUSED'
            when observed_at is null or observed_at<now()-interval '5 minutes' then 'UNKNOWN'
            else status end as status,observed_at as "observedAt"
        from collection_control where source='SIM'
        """);
  }

  boolean enabled() {
    return Boolean.TRUE.equals(
        db.queryForObject(
            "select enabled from collection_control where source='SIM'", Boolean.class));
  }

  long position() {
    return db.queryForObject(
        "select cursor_seq from collection_control where source='SIM'", Long.class);
  }

  @Transactional
  public void enqueue(List<Change> changes) {
    if (changes.isEmpty()) return;
    db.batchUpdate(
        """
insert into collection_queue(scope_id,source_seq) values(?,?)
on conflict(scope_id) do update set source_seq=excluded.source_seq,
   dirty=true,ready_at=now(),attempts=0 where collection_queue.source_seq<excluded.source_seq
""",
        changes,
        1000,
        (p, x) -> {
          p.setObject(1, x.scope());
          p.setLong(2, x.sequence());
        });
    db.update(
        "update collection_control set cursor_seq=greatest(cursor_seq,?) where source='SIM'",
        changes.getLast().sequence());
  }

  void detectFileChanges(PacketSource source) {
    var rows = db.queryForList("select scope_id,file_stamp from collection_queue where not dirty");
    for (var row : rows) {
      UUID id = (UUID) row.get("scope_id");
      if (!source.fileStamp(id).equals(row.get("file_stamp")))
        db.update("update collection_queue set dirty=true,ready_at=now() where scope_id=?", id);
    }
  }

  List<UUID> pending() {
    return db.queryForList(
        """
        select scope_id from collection_queue where dirty and ready_at<=now()
          order by ready_at,source_seq limit 100
        """,
        UUID.class);
  }

  void complete(UUID id, String stamp) {
    db.update(
        "update collection_queue set dirty=false,attempts=0,file_stamp=? where scope_id=?",
        stamp,
        id);
  }

  void retry(UUID id) {
    db.update(
        """
        update collection_queue set attempts=attempts+1,
          ready_at=now()+least(300,5*power(2,least(6,attempts)))*interval '1 second'
        where scope_id=?
        """,
        id);
  }
}
