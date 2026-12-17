package com.ledgerpilot.files;

import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * §5.8, §5.10. Parse the reviewed original, never copy an employee's temporary upload. A workbook's
 * sheets become visible together. The version ID is the persistent asset ID.
 */
@Service
public class PublishedWorkbooks {
  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final KnowledgeAttachments attachments;
  private final WorkbookStore store;

  PublishedWorkbooks(
      JdbcTemplate db,
      TransactionTemplate tx,
      KnowledgeAttachments attachments,
      WorkbookStore store) {
    this.db = db;
    this.tx = tx;
    this.attachments = attachments;
    this.store = store;
  }

  @Scheduled(fixedDelay = 15000, initialDelay = 2000)
  public void ingest() {
    var ids =
        db.queryForList(
            """
            select r.id from resource r join knowledge_attachment a on a.version_id=r.id
            where r.kind='KNOWLEDGE' and r.state='PUBLISHED' and lower(a.name) like '%.xlsx'
            and not exists (select from workbook_sheet w where w.asset_id=r.id)
            and (r.expires_at is null or r.expires_at>now())
            order by r.updated_at
            """,
            UUID.class);
    for (var id : ids) {
      try {
        var sheets =
            WorkbookParser.parse(attachments.download(id).content(), (name, signature) -> null);
        tx.executeWithoutResult(
            status -> {
              if (db.queryForList(
                          """
select id from resource where id=? and state='PUBLISHED' and kind='KNOWLEDGE' for update
""",
                          UUID.class,
                          id)
                      .isEmpty()
                  || !store.summaries(id).isEmpty()) return;
              for (var sheet : sheets) store.replace(id, sheet);
            });
      } catch (RuntimeException failure) {
        LoggerFactory.getLogger(getClass())
            .warn(
                "Workbook {} import failed ({}), will retry",
                id,
                failure.getClass().getSimpleName());
      }
    }
  }

  public void remove(UUID id) {
    db.update("delete from workbook_sheet where asset_id=?", id);
  }

  public Map<UUID, Boolean> status() {
    return db.query(
        """
        select version_id,exists(select from workbook_sheet w where w.asset_id=a.version_id)
        from knowledge_attachment a join resource r on r.id=a.version_id
        where r.kind='KNOWLEDGE' and r.state='PUBLISHED' and lower(a.name) like '%.xlsx'
        """,
        rs -> {
          Map<UUID, Boolean> versions = new HashMap<>();
          while (rs.next()) versions.put(rs.getObject(1, UUID.class), rs.getBoolean(2));
          return versions;
        });
  }

  record Source(UUID id, int rev, String file, String digest, boolean ready) {}

  List<Source> sources(String org) {
    return db.query(
        """
select r.id,r.rev,a.name,a.digest,exists(select from workbook_sheet w where w.asset_id=r.id)
from resource r join knowledge_attachment a on a.version_id=r.id
where r.kind='KNOWLEDGE' and r.state='PUBLISHED' and lower(a.name) like '%.xlsx'
  and r.scope in ('ALL',?) and (r.expires_at is null or r.expires_at>now())
  and (r.body->>'validFrom')::date <= (now() at time zone 'Asia/Shanghai')::date
  and ((r.body->>'validTo') is null or (r.body->>'validTo')::date > (now() at time zone 'Asia/Shanghai')::date)
order by r.updated_at desc,r.id
""",
        (r, n) ->
            new Source(
                r.getObject(1, UUID.class),
                r.getInt(2),
                r.getString(3),
                r.getString(4),
                r.getBoolean(5)),
        org);
  }
}
