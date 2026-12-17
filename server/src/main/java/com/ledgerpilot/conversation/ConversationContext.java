package com.ledgerpilot.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.common.Documents;
import java.util.*;

/** §5.6. Recent turns belong to the current, authorized conversation only. */
record ConversationContext(
    List<Turn> recent, String knowledgeQuestion, String resultType, List<String> memories) {
  record Turn(String question, String answer, List<String> actions) {}

  static ConversationContext from(List<Documents.Item> history, List<String> memories) {
    var recent =
        history.stream()
            .filter(ConversationContext::safeTurn)
            .limit(8)
            .map(Documents.Item::body)
            .map(
                body ->
                    new Turn(
                        body.path("question").asText(),
                        shorten(withReferences(body)),
                        body.path("plannedActions")
                            .valueStream()
                            .map(JsonNode::asText)
                            .limit(3)
                            .toList()))
            .toList();
    var knowledge =
        history.stream()
            .limit(1)
            .map(Documents.Item::body)
            .filter(b -> b.has("rag") || b.has("knowledgeRefs"))
            .map(b -> b.path("question").asText())
            .findFirst()
            .orElse("");
    return new ConversationContext(
        recent,
        knowledge,
        knowledge.isBlank() ? ResultContext.modelContext(history) : "KNOWLEDGE",
        memories);
  }

  static boolean safeTurn(Documents.Item item) {
    var b = item.body();
    return (!b.has("memoryChanges")
            || b.has("loanEvidence")
            || b.has("applications")
            || b.has("knowledgeRefs")
            || b.has("rag")
            || b.has("monitor")
            || b.has("runId"))
        && !b.has("recalledMemories")
        && !b.has("pastChat")
        && !Set.of("HISTORY", "PREFERENCE", "RECALL", "REMEMBER", "SUMMARY", "SHARE")
            .contains(b.path("plannedActions").path(0).asText())
        && !com.ledgerpilot.memory.MemoryGuard.sensitive(b.path("question").asText())
        && !com.ledgerpilot.memory.MemoryGuard.sensitive(b.path("answer").asText());
  }

  private static String withReferences(JsonNode body) {
    var rows = body.has("applications") ? body.path("applications") : body.path("loanEvidence");
    var refs =
        rows.valueStream()
            .filter(r -> r.path("tool").asText().equals(rows.path(0).path("tool").asText()))
            .limit(20)
            .map(
                r ->
                    r.path("application").asText("")
                        + " "
                        + r.path("contract").asText("")
                        + " "
                        + r.path("customer").asText(""))
            .toList();
    String prefix = refs.isEmpty() ? "" : "可引用记录（从1开始）" + String.join("、", refs) + "。";
    return prefix + body.path("answer").asText();
  }

  private static String shorten(String text) {
    return text.length() <= 900 ? text : text.substring(0, 900);
  }

  boolean pointsToChatExport(String question) {
    if (BusinessIntent.directChatExport(question)) return true;
    if (recent.isEmpty()
        || !question.matches(".*(?:刚才|上面|之前|刚刚|本次|这次|当前|那份|那段|这段).*(?:对话|聊天|记录).*")) return false;
    var latest = recent.getFirst();
    return latest.actions().contains("EXPORT_CHAT")
        || BusinessIntent.directChatExport(latest.question());
  }
}
