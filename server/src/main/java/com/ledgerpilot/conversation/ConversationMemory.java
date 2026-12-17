package com.ledgerpilot.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ledgerpilot.common.*;
import com.ledgerpilot.memory.*;
import java.util.*;
import org.springframework.stereotype.Service;

/**
 * §5.6, §5.9. Keep a conversation's own turns separate from reviewed summaries and personal
 * settings.
 */
@Service
final class ConversationMemory {
  private final MemoryApi memory;
  private final MemoryLearning learning;

  ConversationMemory(MemoryApi memory, MemoryLearning learning) {
    this.memory = memory;
    this.learning = learning;
  }

  Optional<String> direct(
      UUID chat, String q, List<Documents.Item> history, Map<String, Object> body) {
    int index = QuestionHistory.offset(q);
    boolean across =
        q.matches(
                ".*(?:其他会话|上次会话|上一个会话|上个会话|跨会话|之前的会话|上次聊天|历史会话|以前的会话|以前的对话|上次对话).*(?:问|聊|说|提过|内容).*")
            || q.matches(".*(?:我之前|我上次|我以前|我过去).*(?:问过|问了|提过|聊过).*");
    if (index >= 0 && !history.isEmpty() && !across)
      return Optional.of(QuestionHistory.recall(index, history, body));
    if (across || index >= 0) {
      body.put("plannedActions", List.of("HISTORY"));
      body.put("toolSteps", List.of("读取本人当前授权下的历史提问"));
      var past = learning.past(chat, 80);
      if (past.isEmpty()) return Optional.of("没有可见的更早会话提问。");
      var first = past.getFirst().chat();
      boolean multiple = q.matches(".*(?:其他会话|跨会话|之前|以前|过去|历史会话).*");
      var matching = past.stream().filter(e -> multiple || e.chat().equals(first)).toList();
      int offset = Math.max(index, 0);
      if (offset >= matching.size()) return Optional.of("上一会话没有更早的这条提问。");
      int limit = q.matches(".*(?:哪些|什么问题|问过什么|都问|都聊|内容|列出).*") && index < 0 ? 5 : 1;
      var selected = matching.stream().skip(offset).limit(limit).toList();
      var lines = selected.stream().map(e -> "「" + e.question() + "」").toList();
      body.put("pastChat", first);
      body.put(
          "sourceChats", selected.stream().map(MemoryLearning.Entry::chat).distinct().toList());
      return Optional.of(
          (multiple ? "你在历史会话中最近的提问是" : "你在上一个会话中最近的提问是") + String.join("\n", lines));
    }
    if (MemoryLearning.summaryRequest(q)) {
      body.put("plannedActions", List.of("SUMMARY"));
      body.put("toolSteps", List.of("归纳当前会话，等待本人确认"));
      var changes = learning.learn(chat, q, "summary", body);
      if (changes.isEmpty())
        return Optional.of(
            body.containsKey("learningUnavailable") ? "总结服务暂不可用，未保存摘要。" : "没有足够的有效对话可供总结。");
      return Optional.of(
          changes.getFirst().state().equals("ACTIVE") ? "这份工作摘要已经确认。" : "已整理工作摘要，请核对后再加入长期记忆。");
    }
    if (q.matches("(?:查看|回忆|列出)?(?:我的)?(?:个人记忆|长期记忆|个人偏好|偏好|工作习惯)[？?。]?"))
      return Optional.of(recall(q, body));
    if (q.matches(
            ".*(?:你有记住|还记得|记住了|记得我|我的偏好|有哪些记忆|记忆里|查看我的|我的个人记忆|我的长期记忆|我的工作习惯).*(?:偏好|习惯|记忆|经验|什么|哪些|吗|么|？|\\?).*")
        && !q.matches(".*(?:记住我的.{0,8}[：:]|以后|改成|删除|更新|请记住|帮我记|不再|不要|保存为).*"))
      return Optional.of(recall(q, body));
    return Optional.empty();
  }

  String recall(String q, Map<String, Object> body) {
    body.put("plannedActions", List.of("RECALL"));
    body.put("toolSteps", List.of("核对个人记忆与已确认的工作摘要"));
    var items =
        memory.confirmed().stream()
            .filter(
                m -> {
                  boolean summary = m.body().path("category").asText().equals("summary");
                  if (q.matches(".*(?:长期记忆|工作摘要).*")) return summary;
                  if (q.matches(".*(?:习惯|偏好).*")) return !summary;
                  return true;
                })
            .limit(20)
            .toList();
    body.put("recalledMemories", items.stream().map(Documents.Item::id).toList());
    // Keep private text out of the persisted answer. Resolve it from currently active IDs on read.
    return items.isEmpty() ? "还没有符合条件的生效记忆。你可以说明偏好，或者在「记忆与经验」中查看待确认的摘要。" : "已读取当时可用的记忆。";
  }

  // §5.9. Keep business references for follow-up questions, but never send a reply
  // conditioned on a removed memory back as personalized context.
  List<Documents.Item> forContext(List<Documents.Item> history) {
    if (history.stream().noneMatch(m -> m.body().has("usedMemories"))) return history;
    var active = new HashSet<String>();
    memory.confirmed().forEach(m -> active.add(m.id().toString()));
    return history.stream()
        .map(
            item -> {
              if (item.body()
                  .path("usedMemories")
                  .valueStream()
                  .allMatch(id -> active.contains(id.asText()))) return item;
              var copy = (ObjectNode) item.body().deepCopy();
              copy.put("answer", "");
              return new Documents.Item(
                  item.id(),
                  item.kind(),
                  item.owner(),
                  item.scope(),
                  item.state(),
                  item.title(),
                  copy,
                  item.rev(),
                  item.updatedAt());
            })
        .toList();
  }

  List<String> profile(String question, Map<String, Object> body) {
    var items =
        memory.confirmed().stream()
            .filter(
                m -> !MemoryGuard.sensitive(m.title() + " " + m.body().path("content").asText()))
            .filter(
                m ->
                    !MemoryGuard.unsafeInstruction(
                        m.title() + " " + m.body().path("content").asText()))
            .filter(m -> relevant(question, m))
            .limit(10)
            .toList();
    if (!items.isEmpty()) body.put("usedMemories", items.stream().map(Documents.Item::id).toList());
    return items.stream().map(ConversationMemory::line).toList();
  }

  private static boolean relevant(String q, Documents.Item m) {
    String category = m.body().path("category").asText();
    if (category.equals("preference") || m.title().matches(".*(?:偏好|回答|格式|语言|展示|工作习惯).*"))
      return true;
    if (q.matches(".*(?:按我|我的习惯|延续|继续上次|上次的工作|上次的任务|之前的工作|工作摘要|上次的经验).*")) return true;
    String words = m.title() + m.body().path("content").asText();
    for (int i = 0; i + 2 <= q.length(); i++)
      if (words.contains(q.substring(i, i + 2))) return true;
    return false;
  }

  private static String line(Documents.Item m) {
    return m.title() + "：" + m.body().path("content").asText();
  }

  public Documents.Item project(Documents.Item item) {
    var original = item.body();
    if (!original.has("memoryChanges")
        && !original.has("recalledMemories")
        && !original.has("pastChat")
        && !original.has("usedMemories")) return item;
    var body = (ObjectNode) original.deepCopy();
    if (original.has("pastChat")
        && (!memory.chatVisible(UUID.fromString(original.path("pastChat").asText()))
            || original
                .path("sourceChats")
                .valueStream()
                .anyMatch(id -> !memory.chatVisible(UUID.fromString(id.asText())))))
      body.put("answer", "来源会话已删除或不再可见。");
    var live = memory.live();
    if (original.has("recalledMemories") && !original.path("recalledMemories").isEmpty()) {
      var list =
          live.stream()
              .filter(m -> matches(original, "recalledMemories", m) && m.state().equals("ACTIVE"))
              .map(m -> "• " + line(m))
              .toList();
      body.put(
          "answer", list.isEmpty() ? "这次引用的记忆已停用或删除。" : "我记得这些内容：\n" + String.join("\n", list));
    }
    if (original.has("memoryChanges")) {
      var changes = body.putArray("memoryUpdates");
      live.stream()
          .filter(m -> matches(original, "memoryChanges", m) && !m.state().equals("SUPERSEDED"))
          .map(MemoryLearning::view)
          .forEach(changes::addPOJO);
    }
    if (original.has("usedMemories")) {
      var used = body.putArray("memoryTitles");
      live.stream()
          .filter(m -> matches(original, "usedMemories", m) && m.state().equals("ACTIVE"))
          .forEach(m -> used.add(m.title()));
    }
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

  private boolean matches(JsonNode body, String key, Documents.Item item) {
    return body.path(key).valueStream().anyMatch(id -> item.id().toString().equals(id.asText()));
  }
}
