package com.ledgerpilot.knowledge;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ledgerpilot.common.Documents;
import com.ledgerpilot.common.Problem;
import java.time.LocalDate;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** §5.8. Lexical and dense ranks share the same publication, version and scope filters. */
@Service
public final class KnowledgeIndex {
  public record Hit(
      UUID id,
      String kind,
      int revision,
      int ordinal,
      String title,
      String locator,
      String excerpt,
      String sourceIndex,
      List<Evidence> units) {}

  public record Evidence(int ordinal, String locator, String excerpt) {}

  public record Result(List<Hit> hits, String mode, String ranker) {}

  private final JdbcTemplate db;
  private final Documents docs;
  private final KnowledgeEmbeddings embeddings;
  private final int limit;
  private final KnowledgeHierarchySearch hierarchy;

  KnowledgeIndex(
      JdbcTemplate db,
      Documents docs,
      KnowledgeEmbeddings embeddings,
      KnowledgeHierarchySearch hierarchy,
      @Value("${LP_RAG_TOP_K:6}") int limit) {
    if (limit < 1 || limit > 10) throw new IllegalArgumentException("Invalid RAG result limit");
    this.db = db;
    this.docs = docs;
    this.embeddings = embeddings;
    this.hierarchy = hierarchy;
    this.limit = limit;
  }

  private static final String SEARCH =
      """
      with eligible as materialized (
        select c.*,r.kind,r.title
        from knowledge_chunk c join resource r on r.id=c.version_id and r.rev=c.generation
        join knowledge_index_job j on j.version_id=r.id and j.generation=r.rev and j.state='READY'
        where r.state='PUBLISHED' and r.scope in ('ALL',?) and r.kind in ('KNOWLEDGE','EXPERIENCE')
          and r.id=coalesce(?::uuid,r.id)
          and (r.expires_at is null or r.expires_at>now()) and c.embedding_model=?
          and (r.body->>'validFrom')::date<=? and coalesce((r.body->>'validTo')::date,'infinity')>?
      ), scores as (
        select *,ts_rank(lexemes,to_tsquery('simple',?)) as exact,
          coalesce(1-(embedding <=> ?::public.vector), -1) as sim from eligible
      ), ranks as (
        select *,row_number() over(order by exact desc,version_id,ordinal) l,
                 row_number() over(order by sim desc,version_id,ordinal) v from scores
      ), fused as (
        select *,case when l<=24 and exact>0 then 1.0/(30+l) else 0 end
          +case when v<=24 and sim>=0.43 then 1.0/(30+v) else 0 end as score
        from ranks where exact>0 or sim>=0.43
      )
      select version_id,kind,generation,ordinal,title,locator,body
      from fused where score>0 order by score desc,sim desc,version_id,ordinal limit ?
      """;

  public List<Hit> retrieve(String text, LocalDate asOf, String org) {
    return retrieve(text, text, asOf, org).hits();
  }

  public Result retrieve(String original, String text, LocalDate asOf, String org) {
    return retrieve(original, text, asOf, org, null);
  }

  // §5.8 Apply the document constraint before either ranker chooses candidates.
  Result retrieve(String original, String text, LocalDate asOf, String org, UUID document) {
    String mode =
        db.queryForObject(
            "select mode from knowledge_retrieval_config where singleton", String.class);
    if ("PARENT_CHILD".equals(mode) && !legacyOnlyVersions(asOf, org))
      return hierarchy.retrieve(original, text, asOf, org, limit, document);
    return new Result(flat(text, asOf, org, document), "FLAT", "RRF");
  }

  Result compare(String mode, String original, String text, LocalDate asOf, String org) {
    if ("PARENT_CHILD".equals(mode)) return hierarchy.retrieve(original, text, asOf, org, limit);
    if (!"FLAT".equals(mode)) throw Problem.invalid("未知的知识索引类型");
    return new Result(flat(text, asOf, org, null), "FLAT", "RRF");
  }

  private boolean legacyOnlyVersions(LocalDate asOf, String org) {
    return Boolean.TRUE.equals(
        db.queryForObject(
            """
select exists (
  select 1 from resource r
  join knowledge_index_job f on f.version_id=r.id and f.generation=r.rev and f.state='READY'
  left join knowledge_parent_job p on p.version_id=r.id and p.generation=r.rev and p.state='READY'
  where p.version_id is null and r.state='PUBLISHED' and r.scope in ('ALL',?)
    and r.kind in ('KNOWLEDGE','EXPERIENCE')
    and (r.expires_at is null or r.expires_at>now())
    and (r.body->>'validFrom')::date<=? and coalesce((r.body->>'validTo')::date,'infinity')>?
)
""",
            Boolean.class,
            org,
            asOf,
            asOf));
  }

  private List<Hit> flat(String text, LocalDate asOf, String org, UUID document) {
    var terms = KnowledgeChunks.terms(text);
    if (terms.isEmpty()) return List.of();
    String vector = null;
    try {
      vector = embeddings.encode(List.of(text)).getFirst();
    } catch (Problem unavailable) {
      if (unavailable.status != 503) throw unavailable;
      // A valid, already-built index still supports exact terms during a model outage.

    }
    return db.query(
        SEARCH,
        (row, n) ->
            new Hit(
                row.getObject(1, UUID.class),
                row.getString(2),
                row.getInt(3),
                row.getInt(4),
                row.getString(5),
                row.getString(6),
                row.getString(7),
                "FLAT",
                List.of()),
        org,
        document,
        KnowledgeEmbeddings.MODEL,
        asOf,
        asOf,
        String.join(" | ", terms),
        vector,
        limit);
  }

  public List<Documents.Item> search(String q, LocalDate asOf, String org) {
    var matches = new LinkedHashMap<UUID, Documents.Item>();
    for (var hit : retrieve(q, asOf, org)) {
      if (matches.containsKey(hit.id())) continue;
      var item = docs.get(hit.kind(), hit.id());
      if (!item.state().equals("PUBLISHED")
          || hit.revision() != item.rev()
          || !(item.scope().equals("ALL") || item.scope().equals(org))) continue;
      var annotated = (ObjectNode) item.body().deepCopy();
      var focus = preview(hit, KnowledgeChunks.terms(q));
      annotated.put("locator", focus.locator());
      annotated.put("ordinal", hit.ordinal());
      annotated.put("excerpt", focus.excerpt());
      matches.put(
          hit.id(),
          new Documents.Item(
              item.id(),
              item.kind(),
              item.owner(),
              item.scope(),
              item.state(),
              item.title(),
              annotated,
              item.rev(),
              item.updatedAt()));
    }
    return List.copyOf(matches.values());
  }

  // §5.8 Keep the entire parent for synthesis, but open the most relevant clause in the reader.
  // The matched child is first in units(), so it wins ties and purely semantic matches.
  static Evidence preview(Hit hit, Set<String> terms) {
    if (hit.units().isEmpty()) return new Evidence(hit.ordinal(), hit.locator(), hit.excerpt());
    Evidence best = hit.units().getFirst();
    int score = 0;
    for (var unit : hit.units()) {
      var words = KnowledgeChunks.terms(unit.excerpt());
      words.retainAll(terms);
      if (words.size() > score) {
        score = words.size();
        best = unit;
      }
    }
    return best;
  }

  Optional<Map<String, Object>> parentReference(
      String kind, UUID id, int rev, int ordinal, String org, LocalDate day) {
    return db
        .queryForList(
            """
select r.title,u.generation as version,u.locator,u.body as excerpt
from knowledge_parent_unit u join resource r on r.id=u.version_id and r.rev=u.generation
join knowledge_parent_job j on j.version_id=u.version_id and j.generation=u.generation and j.state='READY'
where r.kind=? and r.state='PUBLISHED' and r.scope in ('ALL',?)
  and (r.expires_at is null or r.expires_at>now())
  and (r.body->>'validFrom')::date<=? and coalesce((r.body->>'validTo')::date,'infinity')>?
  and u.version_id=? and u.generation=? and u.ordinal=?
""",
            kind,
            org,
            day,
            day,
            id,
            rev,
            ordinal)
        .stream()
        .findFirst();
  }

  Optional<Map<String, Object>> reference(
      String kind, UUID id, int rev, int ordinal, String org, LocalDate day, boolean semantic) {
    return db
        .queryForList(
            """
select r.title,c.generation as version,c.locator,left(c.body,900) as excerpt
from knowledge_chunk c join resource r on r.id=c.version_id and r.rev=c.generation
where r.kind=? and r.state='PUBLISHED' and r.scope in ('ALL',?)
  and (r.expires_at is null or r.expires_at>now())
  and (r.body->>'validFrom')::date<=? and coalesce((r.body->>'validTo')::date,'infinity')>?
  and c.version_id=? and c.generation=? and c.ordinal=? and c.embedding_model=?
""",
            kind,
            org,
            day,
            day,
            id,
            rev,
            ordinal,
            semantic ? KnowledgeEmbeddings.MODEL : "legacy-hash")
        .stream()
        .findFirst();
  }
}
