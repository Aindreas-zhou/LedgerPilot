package com.ledgerpilot.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.common.Documents;
import java.util.*;

/** §5.6. Recent turns belong to the current, authorized conversation only. */
record ConversationContext(List<Turn> recent, String knowledgeQuestion, String resultType) {
  record Turn(String question, String answer, List<String> actions) {}

  static ConversationContext from(List<Documents.Item> history) {
    var recent =
        history.stream()
            .limit(4)
            .map(Documents.Item::body)
            .map(
                body ->
                    new Turn(
                        body.path("question").asText(),
                        shorten(body.path("answer").asText()),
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
        recent, knowledge, knowledge.isBlank() ? ResultContext.modelContext(history) : "KNOWLEDGE");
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
