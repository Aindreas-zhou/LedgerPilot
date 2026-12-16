package com.ledgerpilot.knowledge;

import com.ledgerpilot.common.Documents;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** §5.8. Transactional publication queues revisions; the worker commits complete indexes only. */
@Service
final class KnowledgeIndexer {
  private record Job(UUID id, int generation, int attempts) {}

  private final JdbcTemplate db;
  private final TransactionTemplate transactions;
  private final Documents docs;
  private final KnowledgeChunks chunks;
  private final KnowledgeEmbeddings embeddings;

  KnowledgeIndexer(
      JdbcTemplate db,
      TransactionTemplate transactions,
      Documents docs,
      KnowledgeChunks chunks,
      KnowledgeEmbeddings embeddings) {
    this.db = db;
    this.transactions = transactions;
    this.docs = docs;
    this.chunks = chunks;
    this.embeddings = embeddings;
  }

  void onReview(Documents.Item item) {
    for (String table : List.of("knowledge_index_job", "knowledge_parent_job")) {
      if (item.state().equals("PUBLISHED"))
        db.update(
            "insert into "
                + table
                + "(version_id,generation,state) values(?,?,'QUEUED')"
                + " on conflict do nothing",
            item.id(),
            item.rev());
      else
        db.update(
            "update "
                + table
                + " set state='CANCELLED',updated_at=now()"
                + " where version_id=? and state in ('QUEUED','RUNNING','FAILED')",
            item.id());
    }
  }

  Map<UUID, String> states(Collection<Documents.Item> documents) {
    var ids =
        documents.stream()
            .filter(d -> d.state().equals("PUBLISHED"))
            .map(Documents.Item::id)
            .toList();
    if (ids.isEmpty()) return Map.of();
    var states = new HashMap<UUID, String>();
    db.query(
        """
        select j.version_id,j.state from knowledge_index_job j
        join resource r on r.id=j.version_id and r.rev=j.generation
        where j.version_id in (
        """
            + String.join(",", Collections.nCopies(ids.size(), "?"))
            + ")",
        row -> {
          states.put(row.getObject(1, UUID.class), row.getString(2));
        },
        ids.toArray());
    return states;
  }

  @Scheduled(fixedDelayString = "2000", initialDelayString = "1000")
  void indexNext() {
    var jobs =
        db.query(
            """
            with next as (
              select version_id,generation from knowledge_index_job
              where ((state in ('QUEUED','FAILED') and available_at<=now())
                or (state='RUNNING' and updated_at<now()-interval '10 minutes'))
              order by available_at for update skip locked limit 1
            )
            update knowledge_index_job j set state='RUNNING',attempts=j.attempts+1,updated_at=now()
            from next where j.version_id=next.version_id and j.generation=next.generation
            returning j.version_id,j.generation,j.attempts
            """,
            (row, n) -> new Job(row.getObject(1, UUID.class), row.getInt(2), row.getInt(3)));
    if (jobs.isEmpty()) return;
    var job = jobs.getFirst();
    try {
      index(job);
    } catch (RuntimeException failure) {
      LoggerFactory.getLogger(KnowledgeIndexer.class)
          .warn(
              "Knowledge index {} revision {} retry: {}",
              job.id,
              job.generation,
              failure.getClass().getSimpleName());
      long delay = Math.min(300, 2L << Math.min(job.attempts, 7));
      db.update(
          """
          update knowledge_index_job set state='FAILED',available_at=now()+?*interval '1 second',
          updated_at=now() where version_id=? and generation=? and state='RUNNING' and attempts=?
          """,
          delay,
          job.id,
          job.generation,
          job.attempts);
    }
  }

  private void index(Job job) {
    var active =
        db.queryForList(
            """
            select kind from resource where id=? and rev=? and state='PUBLISHED'
              and (expires_at is null or expires_at>now())
            """,
            String.class,
            job.id,
            job.generation);
    if (active.isEmpty()) {
      finish(job, "CANCELLED");
      return;
    }
    var version = docs.get(active.getFirst(), job.id);
    if (version.rev() != job.generation || !version.state().equals("PUBLISHED")) {
      finish(job, "CANCELLED");
      return;
    }
    var blocks = chunks.split(version.body().path("content").asText());
    var texts =
        blocks.stream().map(b -> version.title() + "\n" + b.locator() + "\n" + b.text()).toList();
    var vectors = embeddings.encode(texts);
    var rows = new ArrayList<Object[]>();
    for (int i = 0; i < blocks.size(); i++) {
      var block = blocks.get(i);
      rows.add(
          new Object[] {
            job.id,
            block.ordinal(),
            job.generation,
            block.locator(),
            block.text(),
            String.join(" ", KnowledgeChunks.terms(texts.get(i))),
            vectors.get(i),
            KnowledgeEmbeddings.MODEL
          });
    }
    transactions.executeWithoutResult(
        status -> {
          if (!finish(job, "READY")) return;
          db.batchUpdate(
              """
insert into knowledge_chunk(version_id,ordinal,generation,locator,body,lexemes,embedding,embedding_model)
values(?,?,?,?,?,to_tsvector('simple',?),?::public.vector,?)
on conflict(version_id,generation,ordinal,embedding_model) do update set
  locator=excluded.locator,body=excluded.body,lexemes=excluded.lexemes,embedding=excluded.embedding
""",
              rows);
        });
  }

  private boolean finish(Job job, String state) {
    return db.update(
            """
            update knowledge_index_job set state=?,updated_at=now()
            where version_id=? and generation=? and state='RUNNING' and attempts=?
            """,
            state,
            job.id,
            job.generation,
            job.attempts)
        == 1;
  }
}
