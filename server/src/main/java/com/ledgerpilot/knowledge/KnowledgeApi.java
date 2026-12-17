package com.ledgerpilot.knowledge;

import com.ledgerpilot.common.*;
import com.ledgerpilot.files.KnowledgeAttachments;
import com.ledgerpilot.files.PublishedWorkbooks;
import com.ledgerpilot.security.Access;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Stream;
import org.springframework.http.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class KnowledgeApi {
  private final Documents docs;
  private final Access access;
  private final KnowledgeIndex index;
  private final KnowledgeIndexer indexer;
  private final KnowledgeAttachments attachments;
  private final PublishedWorkbooks workbooks;

  public KnowledgeApi(
      Documents docs,
      Access access,
      KnowledgeIndex index,
      KnowledgeIndexer indexer,
      KnowledgeAttachments attachments,
      PublishedWorkbooks workbooks) {
    this.workbooks = workbooks;
    this.indexer = indexer;
    this.attachments = attachments;
    this.index = index;
    this.docs = docs;
    this.access = access;
  }

  record Draft(
      String title,
      String content,
      String scope,
      LocalDate validFrom,
      LocalDate validTo,
      UUID attachmentId) {}

  record Review(String decision, String reason) {}

  public record Search(String question, LocalDate asOf) {}

  private String kind(String type) {
    return type.equals("experiences") ? "EXPERIENCE" : "KNOWLEDGE";
  }

  @PostMapping({"/{type:experiences|knowledge}/versions", "/{type:experiences}"})
  @Transactional
  public Documents.Item submit(@PathVariable String type, @RequestBody Draft draft) {
    boolean exp = type.equals("experiences");
    if (exp) access.detail();
    else access.require("KB");
    String org = Access.org(access.user());
    if (draft.scope == null
        || !Set.of("ALL", "SZ", "GZ").contains(draft.scope)
        || exp && !"ALL".equals(org) && !Set.of(org, "ALL").contains(draft.scope))
      throw Problem.denied();
    if (draft.title == null || draft.title.isBlank() || draft.title.length() > 200)
      throw Problem.invalid("请填写不超过 200 字的标题");
    if (exp && draft.attachmentId != null) throw Problem.invalid("共享经验仅支持正文");
    if (draft.content == null
        || draft.content.isBlank()
        || draft.content.length() > 20000
        || draft.validFrom == null
        || draft.validTo != null && !draft.validTo.isAfter(draft.validFrom))
      throw Problem.invalid("正文或有效期错误");
    if (exp && (draft.title + " " + draft.content).matches("(?is).*(\\d{8,}|密钥|sk-|密码).*"))
      throw Problem.invalid("经验必须先脱敏");
    var item =
        docs.create(
            kind(type), access.user(), draft.scope, "PENDING", draft.title, draft, exp ? 180 : 0);
    if (draft.attachmentId != null) attachments.bind(draft.attachmentId, access.user(), item.id());
    return item;
  }

  /** Conversation tool reuses the same validation and publishing workflow as the UI. */
  public Documents.Item proposeExperience(String title, String content) {
    access.detail();
    return submit(
        "experiences",
        new Draft(title, content, Access.org(access.user()), LocalDate.now(), null, null));
  }

  @GetMapping({"/{type:knowledge}/versions", "/{type:experiences}"})
  Object list(@PathVariable String type) {
    String k = kind(type);
    var union = new LinkedHashMap<UUID, Documents.Item>();
    docs.list(k, access.user()).forEach(x -> union.put(x.id(), x));
    if (access.user().equals("U-KB-REVIEW") || access.user().equals("U-KB")) {
      for (String org : List.of("SZ", "GZ"))
        for (String state : List.of("PUBLISHED", "PENDING")) {
          if ("PENDING".equals(state) && access.user().equals("U-KB")) continue;
          docs.shared(k, state, org).forEach(x -> union.put(x.id(), x));
        }
    } else {
      access.detail();
      available(k, LocalDate.now()).forEach(x -> union.put(x.id(), x));
    }
    var states = indexer.states(union.values());
    var sheets = workbooks.status();
    return union.values().stream()
        .map(
            item -> {
              var state = states.get(item.id());
              if (state == null) return item;
              var body = (com.fasterxml.jackson.databind.node.ObjectNode) item.body().deepCopy();
              body.put("indexState", state);
              if (sheets.containsKey(item.id()))
                body.put("workbookState", sheets.get(item.id()) ? "READY" : "QUEUED");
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
            })
        .toList();
  }

  @PostMapping({"/{type:knowledge}/versions/{id}/review", "/{type:experiences}/{id}/review"})
  @org.springframework.transaction.annotation.Transactional
  public Object review(
      @PathVariable String type,
      @PathVariable UUID id,
      @RequestHeader("If-Match") int rev,
      @RequestBody Review review) {
    access.require("KB-REVIEW");
    var m = docs.get(kind(type), id);
    if (m.owner().equals(access.user())) throw Problem.denied();
    if (m.rev() != rev) throw new Problem(412, "VERSION_MISMATCH", "稿件已修改");
    if (review.reason == null || review.reason.isBlank()) throw Problem.invalid("需要审核意见");
    if (!Set.of("PUBLISHED", "REJECTED", "REVOKED").contains(review.decision))
      throw Problem.invalid("审核状态错误");
    if (!m.state().equals(review.decision.equals("REVOKED") ? "PUBLISHED" : "PENDING"))
      throw Problem.conflict("审核状态不匹配");
    var body = m.body().deepCopy();
    ((com.fasterxml.jackson.databind.node.ObjectNode) body).put("review", review.reason);
    var result = docs.update(m, access.user(), m.title(), review.decision, body);
    indexer.onReview(result);
    if (result.state().equals("REVOKED")) workbooks.remove(id);
    return result;
  }

  private Stream<Documents.Item> available(String kind, LocalDate day) {
    return docs.shared(kind, "PUBLISHED", Access.org(access.user())).stream()
        .filter(item -> eligible(item, day));
  }

  private boolean eligible(Documents.Item item, LocalDate day) {
    var body = item.body();
    return item.state().equals("PUBLISHED")
        && (item.scope().equals("ALL") || item.scope().equals(Access.org(access.user())))
        && !day.isBefore(LocalDate.parse(body.path("validFrom").asText()))
        && (!body.hasNonNull("validTo")
            || day.isBefore(LocalDate.parse(body.get("validTo").asText())));
  }

  public Optional<Map<String, Object>> reference(
      String kind, UUID id, int rev, int ordinal, LocalDate day, boolean semantic) {
    if (!access.canReadDetail() || !Set.of("KNOWLEDGE", "EXPERIENCE").contains(kind))
      return Optional.empty();
    return index.reference(kind, id, rev, ordinal, Access.org(access.user()), day, semantic);
  }

  public Optional<Map<String, Object>> parentReference(
      String kind, UUID id, int rev, int ordinal, LocalDate day) {
    if (!access.canReadDetail() || !Set.of("KNOWLEDGE", "EXPERIENCE").contains(kind))
      return Optional.empty();
    return index.parentReference(kind, id, rev, ordinal, Access.org(access.user()), day);
  }

  public KnowledgeIndex.Result retrieve(String original, String query, LocalDate day) {
    return retrieve(original, query, day, null);
  }

  void requireDocument(UUID id, int revision, LocalDate day) {
    access.detail();
    var doc = docs.get("KNOWLEDGE", id);
    if (!eligible(doc, day)) throw Problem.missing();
    if (doc.rev() != revision) throw Problem.conflict("文档版本已变化，请刷新后重试");
  }

  KnowledgeIndex.Result retrieve(String original, String query, LocalDate day, UUID document) {
    access.detail();
    var hits = index.retrieve(original, query, day, Access.org(access.user()), document);
    if (!access.current(access.user(), access.epoch())) throw Problem.denied();
    return hits;
  }

  record RetrievalCheck(String question, LocalDate asOf, String mode) {}

  @PostMapping("/knowledge/retrieval-check")
  Object checkRetrieval(@RequestBody RetrievalCheck request) {
    access.require("HQ-INV");
    if (request.question() == null
        || request.question().isBlank()
        || request.question().length() > 500
        || !Set.of("FLAT", "PARENT_CHILD").contains(Objects.toString(request.mode(), "")))
      throw Problem.invalid("请指定检索问题和索引模式");
    LocalDate day = request.asOf() == null ? LocalDate.now() : request.asOf();
    long started = System.nanoTime();
    var result =
        index.compare(
            request.mode(), request.question(), request.question(), day, Access.org(access.user()));
    if (!access.current(access.user(), access.epoch())) throw Problem.denied();
    return Map.of(
        "mode",
        result.mode(),
        "ranker",
        result.ranker(),
        "hits",
        result.hits(),
        "elapsedMs",
        java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
  }

  @GetMapping("/knowledge/versions/{id}/attachment")
  public ResponseEntity<byte[]> download(@PathVariable UUID id) {
    var item = docs.get("KNOWLEDGE", id);
    boolean editor = access.user().equals("U-KB") && item.owner().equals(access.user());
    boolean reviewer = access.user().equals("U-KB-REVIEW");
    if (!editor && !reviewer) {
      access.detail();
      if (!eligible(item, LocalDate.now())) throw Problem.missing();
    }
    var original = attachments.download(id);
    // Full originals may contain multiple cities. Branches use scoped row queries only.
    if (!editor
        && !reviewer
        && !Access.org(access.user()).equals("ALL")
        && original.name().toLowerCase(Locale.ROOT).endsWith(".xlsx")) throw Problem.denied();
    if (!access.current(access.user(), access.epoch())) throw Problem.denied();
    return ResponseEntity.ok()
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment()
                .filename(original.name(), StandardCharsets.UTF_8)
                .build()
                .toString())
        .cacheControl(CacheControl.noStore())
        .contentType(MediaType.APPLICATION_OCTET_STREAM)
        .body(original.content());
  }

  @PostMapping("/knowledge/search")
  public List<Documents.Item> search(@RequestBody Search q) {
    access.detail();
    if (q.question == null || q.question.isBlank() || q.question.length() > 500)
      throw Problem.invalid("检索词为空或太长");
    LocalDate day = q.asOf == null ? LocalDate.now() : q.asOf;
    var results = index.search(q.question, day, Access.org(access.user()));
    if (!access.current(access.user(), access.epoch())) throw Problem.denied();
    return results;
  }
}
