package com.ledgerpilot.knowledge;

import com.ledgerpilot.agent.AgentClient;
import com.ledgerpilot.common.Problem;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Match child chunks under ACL, expand parents, then rerank the shortlist. */
@Service
final class KnowledgeHierarchySearch {
  private static final int CANDIDATES = 10;
  private static final String RERANKER = "bge-reranker-v2-m3-int8";
  private static final List<String> QUALIFIERS =
      List.of("跨境", "境外", "国际交易", "外币", "节假日", "非工作日", "特殊交易", "紧急", "跨分行", "冲正");

  private record Key(UUID id, int revision, int parent) {}

  private record Rank(
      Key key,
      String kind,
      String title,
      String locator,
      String body,
      String child,
      int firstUnit,
      int lastUnit) {}

  private record Ordered(Rank rank, double rrf) {}

  private record Ranked(List<Rank> list, String method) {}

  private final JdbcTemplate db;
  private final KnowledgeEmbeddings embeddings;
  private final AgentClient agent;

  KnowledgeHierarchySearch(JdbcTemplate db, KnowledgeEmbeddings embeddings, AgentClient agent) {
    this.db = db;
    this.embeddings = embeddings;
    this.agent = agent;
  }

  private static final String CHILD_SEARCH =
      """
with eligible as materialized (
  select c.*,r.kind,r.title,p.locator,p.body as parent_body
  from knowledge_child c
  join knowledge_parent p on p.version_id=c.version_id and p.generation=c.generation and p.ordinal=c.parent_ordinal
  join knowledge_parent_job j on j.version_id=c.version_id and j.generation=c.generation and j.state='READY'
  join resource r on r.id=c.version_id and r.rev=c.generation
  where r.state='PUBLISHED' and r.kind in ('KNOWLEDGE','EXPERIENCE') and r.scope in ('ALL',?)
    and r.id=coalesce(?::uuid,r.id)
    and (r.expires_at is null or r.expires_at>now())
    and (r.body->>'validFrom')::date<=? and coalesce((r.body->>'validTo')::date,'infinity')>?
), scores as (
  select *,ts_rank(lexemes,to_tsquery('simple',?)) as exact,
    coalesce(1-(embedding <=> ?::public.vector), -1) as sim from eligible
), ranks as (
  select *,row_number() over(order by exact desc,version_id,ordinal) l,
    row_number() over(order by sim desc,version_id,ordinal) v from scores
), fused as (
  select *,case when l<=32 and exact>0 then 1.0/(30+l) else 0 end
    +case when v<=32 and sim>=0.43 then 1.0/(30+v) else 0 end as score
  from ranks where exact>0 or sim>=0.43
), chosen as (
  select *,row_number() over(partition by version_id,generation,parent_ordinal
    order by score desc,sim desc,ordinal) as best from fused where score>0
)
select version_id,generation,parent_ordinal,kind,title,locator,parent_body,body,first_unit,last_unit
from chosen where best=1 order by score desc,sim desc,version_id,parent_ordinal limit ?
""";

  KnowledgeIndex.Result retrieve(
      String original, String search, LocalDate day, String org, int limit) {
    return retrieve(original, search, day, org, limit, null);
  }

  KnowledgeIndex.Result retrieve(
      String original, String search, LocalDate day, String org, int limit, UUID document) {
    var qualifiers =
        QUALIFIERS.stream().filter(q -> original.contains(q) || search.contains(q)).toList();
    var queries = new ArrayList<String>(List.of(search));
    if (!qualifiers.isEmpty())
      queries.add(
          String.join(" ", qualifiers)
              + " "
              + KnowledgeStructure.clip(search, 100)
              + " 例外 无论 额外 审查 合规");
    List<String> vectors;
    try {
      vectors = embeddings.encode(queries);
    } catch (Problem unavailable) {
      if (unavailable.status != 503) throw unavailable;
      vectors = Collections.nCopies(queries.size(), null);
    }

    var scores = new LinkedHashMap<Key, Ordered>();
    var exceptionChoices = new LinkedHashMap<String, Rank>();
    for (int i = 0; i < queries.size(); i++) {
      var children = lookup(queries.get(i), vectors.get(i), day, org, document);
      double weight = i == 0 ? 1.0 : .82;
      if (i > 0)
        for (String qualifier : qualifiers)
          children.stream()
              .filter(c -> mentionsException(c.body, qualifier))
              .findFirst()
              .ifPresent(c -> exceptionChoices.putIfAbsent(qualifier, c));
      for (int n = 0; n < children.size(); n++) {
        var item = children.get(n);
        double rrf = weight / (31 + n);
        scores.merge(
            item.key,
            new Ordered(item, rrf),
            (left, right) -> new Ordered(left.rank, left.rrf + right.rrf));
      }
    }
    var byRrf =
        scores.values().stream()
            .sorted(Comparator.comparingDouble(Ordered::rrf).reversed())
            .map(Ordered::rank)
            .toList();
    var retained = new LinkedHashSet<Rank>();
    if (!byRrf.isEmpty()) retained.add(byRrf.getFirst());
    exceptionChoices.values().stream().distinct().limit(CANDIDATES - 1).forEach(retained::add);
    for (var rank : byRrf) {
      if (retained.size() >= CANDIDATES) break;
      retained.add(rank);
    }
    var shortlist = byRrf.stream().filter(retained::contains).toList();
    var ranked = rerank(original, shortlist);
    var selected = coverExceptions(ranked.list, qualifiers, limit);
    var hits = selected.stream().map(item -> hit(item, org, day)).filter(Objects::nonNull).toList();
    return new KnowledgeIndex.Result(hits, "PARENT_CHILD", ranked.method);
  }

  private List<Rank> lookup(String text, String vector, LocalDate day, String org, UUID document) {
    var terms = KnowledgeChunks.terms(text);
    if (terms.isEmpty()) return List.of();
    return db.query(
        CHILD_SEARCH,
        (r, n) ->
            new Rank(
                new Key(r.getObject(1, UUID.class), r.getInt(2), r.getInt(3)),
                r.getString(4),
                r.getString(5),
                r.getString(6),
                r.getString(7),
                r.getString(8),
                r.getInt(9),
                r.getInt(10)),
        org,
        document,
        day,
        day,
        String.join(" | ", terms),
        vector,
        CANDIDATES);
  }

  private Ranked rerank(String question, List<Rank> candidates) {
    if (candidates.size() < 2) return new Ranked(candidates, "RRF");
    try {
      int budget = Math.min(6, candidates.size());
      var shortlist = candidates.subList(0, budget);
      var passages = shortlist.stream().map(KnowledgeHierarchySearch::rankText).toList();
      var reply =
          agent.request(
              "knowledge/rerank",
              Map.of("question", KnowledgeStructure.clip(question, 500), "passages", passages));
      var values = reply.path("scores");
      if (reply.path("model").asText().equals(RERANKER)
          && values.size() == budget
          && values.isArray()
          && values.valueStream().allMatch(v -> v.isNumber() && Double.isFinite(v.asDouble()))) {
        var positions = java.util.stream.IntStream.range(0, budget).boxed().toList();
        var byModel =
            positions.stream()
                .sorted(
                    Comparator.comparingDouble((Integer pos) -> values.get(pos).asDouble())
                        .reversed())
                .toList();
        int[] modelRanks = new int[budget];
        for (int i = 0; i < budget; i++) modelRanks[byModel.get(i)] = i;
        // Keep hybrid retrieval's exact term evidence, including amounts and field names.
        var ordered =
            new ArrayList<>(
                positions.stream()
                    .sorted(
                        Comparator.comparingDouble(
                                (Integer pos) -> .6 / (20 + pos) + .4 / (20 + modelRanks[pos]))
                            .reversed())
                    .map(candidates::get)
                    .toList());
        ordered.addAll(candidates.subList(budget, candidates.size()));
        return new Ranked(ordered, RERANKER);
      }
    } catch (Problem unavailable) {
      if (unavailable.status != 503) throw unavailable;
    }
    return new Ranked(candidates, "RRF_FALLBACK");
  }

  private static String rankText(Rank candidate) {
    String body = candidate.body;
    int childStart = body.indexOf(candidate.child);
    String window = candidate.child;
    if (childStart >= 0) {
      int start = Math.max(0, childStart - 32);
      if (Character.isLowSurrogate(body.charAt(start))) start--;
      int end = Math.min(body.length(), childStart + candidate.child.length() + 32);
      if (end < body.length() && Character.isLowSurrogate(body.charAt(end))) end--;
      window = body.substring(start, end);
    }
    return KnowledgeStructure.clip(candidate.title + " · " + candidate.locator, 90)
        + "\n"
        + KnowledgeStructure.clip(window, 310);
  }

  private List<Rank> coverExceptions(List<Rank> ranked, List<String> qualifiers, int limit) {
    var protectedRanks = new LinkedHashSet<Rank>();
    // Reserve at most one explicit exception per stated qualifier; preserve a spot for the main
    // result.
    if (!ranked.isEmpty()) protectedRanks.add(ranked.getFirst());
    for (String qualifier : qualifiers) {
      if (protectedRanks.size() >= limit) break;
      ranked.stream()
          .filter(candidate -> mentionsException(candidate.body, qualifier))
          .findFirst()
          .ifPresent(protectedRanks::add);
    }
    for (Rank rank : ranked) {
      if (protectedRanks.size() >= limit) break;
      protectedRanks.add(rank);
    }
    return ranked.stream().filter(protectedRanks::contains).toList();
  }

  private static boolean mentionsException(String body, String term) {
    String location =
        Set.of("跨境", "境外", "国际交易").contains(term)
            ? "(?:跨境|境外|国际交易)"
            : java.util.regex.Pattern.quote(term);
    return java.util.regex.Pattern.compile(location).matcher(body).find()
        && body.matches("(?s).*(?:无论|不论|不受|例外|额外|另行|均需|一律|合规审查|合规复核).*");
  }

  private KnowledgeIndex.Hit hit(Rank rank, String org, LocalDate day) {
    var units =
        db.query(
            """
select u.ordinal,u.locator,u.body
from knowledge_parent_unit u join resource r on r.id=u.version_id and r.rev=u.generation
join knowledge_parent_job j on j.version_id=u.version_id and j.generation=u.generation and j.state='READY'
where u.version_id=? and u.generation=? and u.parent_ordinal=?
  and r.state='PUBLISHED' and r.scope in ('ALL',?)
  and (r.expires_at is null or r.expires_at>now())
  and (r.body->>'validFrom')::date<=? and coalesce((r.body->>'validTo')::date,'infinity')>?
order by u.ordinal
""",
            (r, n) -> new KnowledgeIndex.Evidence(r.getInt(1), r.getString(2), r.getString(3)),
            rank.key.id,
            rank.key.revision,
            rank.key.parent,
            org,
            day,
            day);
    if (units.isEmpty()) return null;
    var evidence =
        units.stream()
            .sorted(
                Comparator.comparing(
                        (KnowledgeIndex.Evidence unit) ->
                            unit.ordinal() < rank.firstUnit || unit.ordinal() > rank.lastUnit)
                    .thenComparingInt(KnowledgeIndex.Evidence::ordinal))
            .toList();
    return new KnowledgeIndex.Hit(
        rank.key.id,
        rank.kind,
        rank.key.revision,
        rank.key.parent,
        rank.title,
        rank.locator,
        rank.body,
        "PARENT_CHILD",
        evidence);
  }
}
