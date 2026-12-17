package com.ledgerpilot.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ledgerpilot.agent.AgentClient;
import com.ledgerpilot.common.Documents;
import com.ledgerpilot.common.Json;
import com.ledgerpilot.common.Problem;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** §5.8. Generate from authorized passages and revalidate citations whenever a chat is read. */
@Service
public class KnowledgeAnswer {
  private record Reference(
      UUID id,
      String kind,
      int rev,
      int ordinal,
      boolean semantic,
      String ref,
      String sourceIndex) {}

  private record Claim(String text, List<String> sources, String style) {}

  private record PreviousTurn(String question, String answer) {}

  private final KnowledgeApi knowledge;
  private final AgentClient agent;

  KnowledgeAnswer(KnowledgeApi knowledge, AgentClient agent) {
    this.knowledge = knowledge;
    this.agent = agent;
  }

  public String answer(
      String question,
      String search,
      LocalDate day,
      List<Documents.Item> history,
      List<String> memories,
      Map<String, Object> message) {
    return generate(question, search, day, history, memories, message, null);
  }

  ObjectNode forDocument(UUID id, String question, LocalDate day) {
    var message = new LinkedHashMap<String, Object>();
    var text = generate(question, question, day, List.of(), List.of(), message, id);
    message.put("answer", text);
    ObjectNode body = Json.MAPPER.valueToTree(message);
    projectEvidence(body);
    body.remove("knowledgeRefs");
    return body;
  }

  private String generate(
      String question,
      String search,
      LocalDate day,
      List<Documents.Item> history,
      List<String> memories,
      Map<String, Object> message,
      UUID document) {
    var rag = new LinkedHashMap<String, Object>();
    rag.put("query", search);
    rag.put("asOf", day.toString());
    message.put("rag", rag);
    long retrieveStarted = System.nanoTime();
    var retrieved =
        document == null
            ? knowledge.retrieve(question, search, day)
            : knowledge.retrieve(question, search, day, document);
    var hits = retrieved.hits();
    rag.put("retrievalMs", elapsed(retrieveStarted));
    rag.put("retrievalMode", retrieved.mode());
    rag.put("ranker", retrieved.ranker());
    rag.put("evidenceCount", 0);
    if (hits.isEmpty()) {
      rag.put("status", "NO_EVIDENCE");
      return "在当前权限和适用日期内没有检索到制度依据。可以补充制度名称、产品或办理环节。";
    }

    var references = new ArrayList<Reference>();
    var passages = new ArrayList<Map<String, String>>();
    var parents = new ArrayList<Map<String, String>>();
    for (var hit : hits) {
      if (hit.sourceIndex().equals("PARENT_CHILD")) {
        String parent = "P" + (parents.size() + 1);
        int before = references.size();
        for (var unit : hit.units())
          addPassage(hit, unit.ordinal(), parent, day, references, passages);
        // Only add a parent when its referenced version was still visible.
        if (references.size() > before)
          parents.add(
              Map.of(
                  "ref",
                  parent,
                  "title",
                  hit.title(),
                  "locator",
                  hit.locator(),
                  "excerpt",
                  hit.excerpt()));
      } else addPassage(hit, hit.ordinal(), null, day, references, passages);
    }
    if (passages.isEmpty()) {
      rag.put("status", "NO_EVIDENCE");
      return "当前没有可引用的制度片段。可以补充制度名称或办理环节。";
    }
    message.put("knowledgeRefs", references);
    var recent = generationHistory(history);
    rag.put("evidenceCount", passages.size());
    rag.put("parentCount", parents.size());
    rag.put("contextTurns", recent.size());

    long generationStarted = System.nanoTime();
    try {
      var generated =
          agent.request(
              "knowledge/answer",
              Map.of(
                  "document_only",
                  document != null,
                  "question",
                  question,
                  "search_query",
                  search,
                  "sources",
                  passages,
                  "parents",
                  parents,
                  "recent",
                  recent,
                  "memories",
                  memories));
      var claims =
          claims(generated, references.stream().map(Reference::ref).collect(Collectors.toSet()));
      rag.put("generationMs", elapsed(generationStarted));
      rag.put("model", generated.path("model").asText());
      for (String tag : List.of("requestId", "providerModel")) {
        String returned = generated.path(tag).asText("");
        if (!returned.isBlank()) rag.put(tag, returned);
      }
      if (generated.path("totalTokens").canConvertToInt())
        rag.put("totalTokens", generated.path("totalTokens").asInt());
      rag.put("status", claims.isEmpty() ? "INSUFFICIENT" : "ANSWERED");
      rag.put("claims", claims);
      rag.put("missing", generated.path("missing").asText());
      return "";
    } catch (Problem unavailable) {
      if (unavailable.status != 503) throw unavailable;
      rag.put("generationMs", elapsed(generationStarted));
      rag.put("status", "MODEL_UNAVAILABLE");
      return "已找到相关制度片段，答案整理暂不可用。你可以展开查看原文来源。";
    }
  }

  private void addPassage(
      KnowledgeIndex.Hit hit,
      int ordinal,
      String parent,
      LocalDate day,
      List<Reference> references,
      List<Map<String, String>> passages) {
    boolean hierarchical = hit.sourceIndex().equals("PARENT_CHILD");
    var visible =
        hierarchical
            ? knowledge.parentReference(hit.kind(), hit.id(), hit.revision(), ordinal, day)
            : knowledge.reference(hit.kind(), hit.id(), hit.revision(), ordinal, day, true);
    if (visible.isEmpty()) return;
    String ref = "K" + (references.size() + 1);
    references.add(
        new Reference(
            hit.id(), hit.kind(), hit.revision(), ordinal, !hierarchical, ref, hit.sourceIndex()));
    var row = visible.get();
    var passage = new LinkedHashMap<String, String>();
    passage.put("ref", ref);
    passage.put("title", row.get("title").toString());
    passage.put("locator", row.get("locator").toString());
    passage.put("excerpt", row.get("excerpt").toString());
    if (parent != null) passage.put("parent", parent);
    passages.add(passage);
  }

  /** Answers in retained chat history are re-projected before they are sent as context. */
  private List<PreviousTurn> generationHistory(List<Documents.Item> recent) {
    return recent.stream()
        .limit(4)
        .map(this::withEvidence)
        .map(Documents.Item::body)
        .map(
            body ->
                new PreviousTurn(
                    body.path("question").asText(), excerpt(body.path("answer").asText(), 900)))
        .toList()
        .reversed();
  }

  private static String excerpt(String value, int maxLength) {
    if (value.length() <= maxLength) return value;
    int end = Character.isLowSurrogate(value.charAt(maxLength)) ? maxLength - 1 : maxLength;
    return value.substring(0, end);
  }

  private static List<Claim> claims(JsonNode generated, Set<String> allowed) {
    var rows = generated.path("claims");
    if (!rows.isArray() || rows.size() > 8) throw invalidAnswer();
    var result = new ArrayList<Claim>();
    for (var row : rows) {
      String text = row.path("text").asText().strip();
      var refs = row.path("sources").valueStream().map(JsonNode::asText).distinct().toList();
      if (text.isEmpty() || text.length() > 700 || refs.isEmpty() || !allowed.containsAll(refs))
        throw invalidAnswer();
      result.add(new Claim(text, refs, row.path("style").asText()));
    }
    return result;
  }

  private static Problem invalidAnswer() {
    return new Problem(503, "KNOWLEDGE_ANSWER_UNVERIFIED", "知识答案的来源暂不可核对");
  }

  private static long elapsed(long started) {
    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
  }

  public Documents.Item withEvidence(Documents.Item item) {
    var sources = item.body().path("knowledgeRefs");
    if (sources.isEmpty()) return item;
    var body = (ObjectNode) item.body().deepCopy();
    projectEvidence(body);
    return new Documents.Item(
        item.id(),
        item.kind(),
        item.owner(),
        item.scope(),
        item.state(),
        item.title(),
        body,
        item.rev(),
        item.updatedAt());
  }

  private void projectEvidence(ObjectNode body) {
    var sources = body.path("knowledgeRefs");
    if (sources.isEmpty()) return;
    var evidence = body.putArray("knowledgeEvidence");
    var rag = body.path("rag");
    var day = rag.hasNonNull("asOf") ? LocalDate.parse(rag.path("asOf").asText()) : LocalDate.now();
    Set<String> active = new HashSet<>();
    int ordinal = 0;
    for (var source : sources) {
      String ref = source.path("ref").asText("K" + (++ordinal));
      String kind = source.path("kind").asText();
      UUID id = UUID.fromString(source.path("id").asText());
      int revision = source.path("rev").asInt();
      int unit = source.path("ordinal").asInt();
      var visible =
          source.path("sourceIndex").asText().equals("PARENT_CHILD")
              ? knowledge.parentReference(kind, id, revision, unit, day)
              : knowledge.reference(
                  kind, id, revision, unit, day, source.path("semantic").asBoolean());
      if (visible.isEmpty()) evidence.addObject().put("title", "来源已失效或不可见").put("ref", ref);
      else {
        active.add(ref);
        var row = (ObjectNode) Json.MAPPER.valueToTree(visible.get());
        row.put("ref", ref);
        evidence.add(row);
      }
    }
    if (rag instanceof ObjectNode trace) {
      String answer = projectAnswer(trace, active, sources.size());
      String base = body.path("answer").asText();
      if (!answer.isEmpty()) body.put("answer", base.isBlank() ? answer : answer + "\n\n" + base);
      trace.remove(List.of("claims", "missing"));
    }
  }

  private String projectAnswer(ObjectNode trace, Set<String> active, int count) {
    if (!Set.of("ANSWERED", "INSUFFICIENT").contains(trace.path("status").asText())) return "";
    var lines = new ArrayList<String>();
    for (var claim : trace.path("claims")) {
      var refs = claim.path("sources").valueStream().map(JsonNode::asText).toList();
      if (!refs.isEmpty() && active.containsAll(refs))
        lines.add(
            (claim.path("style").asText().equals("bullet") ? "• " : "")
                + claim.path("text").asText()
                + " "
                + refs.stream()
                    .map(ref -> "[" + ref.substring(1) + "]")
                    .collect(Collectors.joining(" ")));
    }
    if (active.size() != count) lines.add("部分制度依据已失效或不可见，请重新查询现行资料。");
    else {
      String missing = trace.path("missing").asText();
      if (!missing.isBlank()) lines.add(missing);
      if (lines.isEmpty()) lines.add("找到的片段不足以回答。请补充制度名称、产品或适用场景。");
    }
    return String.join("\n\n", lines);
  }
}
