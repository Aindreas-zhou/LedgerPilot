package com.ledgerpilot.conversation;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ledgerpilot.common.*;
import com.ledgerpilot.knowledge.*;
import com.ledgerpilot.memory.MemoryGuard;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;

/** §5.8 Read policy evidence under the caller's existing publication and branch rules. */
@Service
final class PolicyTool {
  private final KnowledgeApi knowledge;

  PolicyTool(KnowledgeApi knowledge) {
    this.knowledge = knowledge;
  }

  record Citation(
      UUID id, int rev, int ordinal, boolean parent, LocalDate asOf, boolean referenceOnly) {}

  record Match(Citation citation, ObjectNode row) {}

  record Search(String summary, List<Match> matches, boolean referenceOnly) {}

  static LocalDate today() {
    return LocalDate.now(ZoneId.of("Asia/Shanghai"));
  }

  // No application, signing or disbursement date can stand in for a terminal decision.
  static LocalDate approvalDay(List<ObjectNode> approvals) {
    var terminal =
        approvals.stream()
            .filter(r -> r.path("node").asText().matches(".*(?:终审|最终审批|最终审定).*"))
            .toList();
    if (terminal.size() != 1) return null;
    var text = terminal.getFirst().path("time").asText("");
    try {
      return text.length() < 10 ? null : LocalDate.parse(text.substring(0, 10));
    } catch (java.time.format.DateTimeParseException invalid) {
      return null;
    }
  }

  static boolean validQuery(String query) {
    return !query.isBlank()
        && query.length() <= 160
        && !MemoryGuard.sensitive(query)
        && !MemoryGuard.unsafeInstruction(query)
        && !query.matches("(?is).*(?:AP|LC|C)[0-9]{3,}.*");
  }

  Search search(String query, LocalDate day, boolean approval) {
    if (!validQuery(query)) throw Problem.invalid("请使用不含个人信息的制度检索词");
    LocalDate now = today();
    var matches = day == null ? List.<Match>of() : lookup(query, day, false);
    boolean fallback = day == null || matches.isEmpty() && !day.equals(now);
    if (fallback) matches = lookup(query, now, true);
    String label = day == null ? "未确认终审日期" : day + " 未检索到当日有效制度";
    String summary =
        fallback && !matches.isEmpty()
            ? label + "，" + now + " 现行资料仅供参考。"
            : matches.isEmpty() ? label + "。" : day + " 当日有效的知识库资料。";
    if (matches.isEmpty()) summary += "没有检索到可引用的依据。";
    if (approval && (fallback || matches.isEmpty())) summary += "无法判断审批当日是否合规。";
    return new Search(summary, matches, fallback || matches.isEmpty());
  }

  private List<Match> lookup(String query, LocalDate day, boolean referenceOnly) {
    var found = new ArrayList<Match>();
    Set<Citation> seen = new HashSet<>();
    var result = knowledge.retrieve(query, query, day);
    for (var hit : result.hits()) {
      // Shared experience is not an authoritative policy.
      if (!"KNOWLEDGE".equals(hit.kind())) continue;
      boolean parent = hit.sourceIndex().equals("PARENT_CHILD");
      var ordinals =
          parent
              ? hit.units().stream().limit(3).map(KnowledgeIndex.Evidence::ordinal).toList()
              : List.of(hit.ordinal());
      for (int ordinal : ordinals) {
        var citation = new Citation(hit.id(), hit.revision(), ordinal, parent, day, referenceOnly);
        if (!seen.add(citation)) continue;
        evidence(citation).ifPresent(row -> found.add(new Match(citation, row)));
        if (found.size() >= 8) return found;
      }
    }
    return found;
  }

  private Optional<ObjectNode> evidence(Citation c) {
    var visible =
        c.parent()
            ? knowledge.parentReference("KNOWLEDGE", c.id(), c.rev(), c.ordinal(), c.asOf())
            : knowledge.reference("KNOWLEDGE", c.id(), c.rev(), c.ordinal(), c.asOf(), true);
    return visible.map(
        row ->
            Json.MAPPER
                .<ObjectNode>valueToTree(row)
                .put("asOf", c.asOf().toString())
                .put("referenceOnly", c.referenceOnly()));
  }

  // Store locators only. Re-authorize before presenting an answer or reusing it in later turns.
  Documents.Item project(Documents.Item item) {
    var refs = item.body().path("policyRefs");
    if (refs.isEmpty()) return item;
    ObjectNode body = item.body().deepCopy();
    var sources = body.putArray("knowledgeEvidence");
    var entries = refs.fields();
    while (entries.hasNext()) {
      var e = entries.next();
      var visible = evidence(Json.MAPPER.convertValue(e.getValue(), Citation.class));
      if (visible.isEmpty()) {
        body.remove("knowledgeEvidence");
        body.put("answer", "所引用的制度已失效或当前不可见，请重新核查。");
        break;
      }
      sources.add(visible.get().put("ref", e.getKey()));
    }
    body.remove("policyRefs");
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
}
