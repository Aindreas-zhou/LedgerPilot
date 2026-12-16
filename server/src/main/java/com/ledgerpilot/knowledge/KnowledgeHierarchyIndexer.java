package com.ledgerpilot.knowledge;

import com.ledgerpilot.common.Documents;
import com.ledgerpilot.common.Json;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Build a new index generation without replacing previously cited flat chunks. */
@Service
final class KnowledgeHierarchyIndexer {
  private record Job(UUID id, int revision, int attempt) {}

  private final JdbcTemplate db;
  private final Documents docs;
  private final KnowledgeEmbeddings embeddings;
  private final TransactionTemplate transaction;

  KnowledgeHierarchyIndexer(
      JdbcTemplate db,
      Documents docs,
      KnowledgeEmbeddings embeddings,
      TransactionTemplate transaction) {
    this.db = db;
    this.docs = docs;
    this.embeddings = embeddings;
    this.transaction = transaction;
  }

  @Scheduled(fixedDelayString = "2500", initialDelayString = "1200")
  void indexNext() {
    var jobs =
        db.query(
            """
            with next as (
              select version_id,generation from knowledge_parent_job
              where (state in ('QUEUED','FAILED') and available_at<=now())
                 or (state='RUNNING' and updated_at<now()-interval '10 minutes')
              order by available_at for update skip locked limit 1
            )
            update knowledge_parent_job j set state='RUNNING',attempts=j.attempts+1,updated_at=now()
            from next where j.version_id=next.version_id and j.generation=next.generation
            returning j.version_id,j.generation,j.attempts
            """,
            (r, n) -> new Job(r.getObject(1, UUID.class), r.getInt(2), r.getInt(3)));
    if (jobs.isEmpty()) return;
    var job = jobs.getFirst();
    try {
      build(job);
    } catch (RuntimeException e) {
      LoggerFactory.getLogger(getClass())
          .warn(
              "Parent index {} revision {} retry: {}",
              job.id,
              job.revision,
              e.getClass().getSimpleName());
      long delay = Math.min(300, 2L << Math.min(job.attempt, 7));
      db.update(
          """
          update knowledge_parent_job set state='FAILED',available_at=now()+?*interval '1 second',
            updated_at=now() where version_id=? and generation=? and attempts=? and state='RUNNING'
          """,
          delay,
          job.id,
          job.revision,
          job.attempt);
    }
  }

  private void build(Job job) {
    var kinds =
        db.queryForList(
            """
            select kind from resource where id=? and rev=? and state='PUBLISHED'
              and (expires_at is null or expires_at>now())
            """,
            String.class,
            job.id,
            job.revision);
    if (kinds.isEmpty()) {
      finish(job, "CANCELLED");
      return;
    }
    var item = docs.get(kinds.getFirst(), job.id);
    if (!item.state().equals("PUBLISHED") || item.rev() != job.revision) {
      finish(job, "CANCELLED");
      return;
    }
    var layout =
        KnowledgeHierarchyChunks.build(
            item.body().path("content").asText(),
            item.kind(),
            texts ->
                embeddings.encode(texts).stream()
                    .map(v -> Json.parse(v).valueStream().mapToDouble(x -> x.asDouble()).toArray())
                    .toList());
    var titles = layout.parents().stream().map(p -> item.title() + "\n" + p.locator()).toList();
    var texts =
        layout.children().stream().map(c -> titles.get(c.parent() - 1) + "\n" + c.body()).toList();
    var vectors = embeddings.encode(texts);
    transaction.executeWithoutResult(
        status -> {
          if (!finish(job, "READY")) return;
          db.update(
              "delete from knowledge_parent where version_id=? and generation=?",
              job.id,
              job.revision);
          saveParents(job, layout.parents());
          saveChildren(job, layout.children(), texts, vectors);
        });
  }

  private void saveParents(Job job, List<KnowledgeHierarchyChunks.Parent> parents) {
    db.batchUpdate(
        """
        insert into knowledge_parent(version_id,generation,ordinal,section,locator,body)
        values(?,?,?,?,?,?)
        """,
        parents.stream()
            .map(
                p ->
                    new Object[] {
                      job.id, job.revision, p.ordinal(), p.section(), p.locator(), p.body()
                    })
            .toList());
    var units = new ArrayList<Object[]>();
    for (var parent : parents)
      for (var unit : parent.units())
        units.add(
            new Object[] {
              job.id,
              job.revision,
              unit.ordinal(),
              parent.ordinal(),
              unit.locator(),
              unit.text(),
              unit.start(),
              unit.end()
            });
    db.batchUpdate(
        """
insert into knowledge_parent_unit(version_id,generation,ordinal,parent_ordinal,locator,body,start_offset,end_offset)
values(?,?,?,?,?,?,?,?)
""",
        units);
  }

  private void saveChildren(
      Job job,
      List<KnowledgeHierarchyChunks.Child> children,
      List<String> texts,
      List<String> vectors) {
    var rows = new ArrayList<Object[]>();
    for (int i = 0; i < children.size(); i++) {
      var child = children.get(i);
      rows.add(
          new Object[] {
            job.id,
            job.revision,
            child.ordinal(),
            child.parent(),
            child.firstUnit(),
            child.lastUnit(),
            child.body(),
            String.join(" ", KnowledgeChunks.terms(texts.get(i))),
            vectors.get(i)
          });
    }
    db.batchUpdate(
        """
insert into knowledge_child(version_id,generation,ordinal,parent_ordinal,first_unit,last_unit,body,lexemes,embedding)
values(?,?,?,?,?,?,?,to_tsvector('simple',?),?::public.vector)
""",
        rows);
  }

  private boolean finish(Job job, String state) {
    return db.update(
            """
            update knowledge_parent_job set state=?,updated_at=now()
            where version_id=? and generation=? and attempts=? and state='RUNNING'
            """,
            state,
            job.id,
            job.revision,
            job.attempt)
        == 1;
  }
}
