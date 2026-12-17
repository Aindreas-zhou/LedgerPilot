package com.ledgerpilot.conversation;

import com.ledgerpilot.common.*;
import com.ledgerpilot.security.Access;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
// Auth.Guard authenticates all /api routes; each business tool checks its own grant.
@RequestMapping("/api/v1/conversations")
class ConversationApi {
  private final Documents docs;
  private final Access access;
  private final BusinessAssistant assistant;
  private final com.ledgerpilot.memory.MemoryLearning learning;

  ConversationApi(
      Documents docs,
      Access access,
      BusinessAssistant assistant,
      com.ledgerpilot.memory.MemoryLearning learning) {
    this.learning = learning;
    this.docs = docs;
    this.access = access;
    this.assistant = assistant;
  }

  @PostMapping("/memory-review")
  public Object reviewOwnHistory() {
    var result = new LinkedHashMap<String, Object>();
    result.put("items", learning.learn(null, "", "review", result));
    return result;
  }

  record Message(String text, UUID runId, String loanSelection) {}

  @PostMapping
  Object create() {
    return docs.create(
        "CHAT", access.user(), "SELF", "ACTIVE", "新会话", Map.of("epoch", access.epoch()), 0);
  }

  @GetMapping
  Object all() {
    return docs.list("CHAT", access.user()).stream()
        .filter(m -> m.body().path("epoch").asLong() == access.epoch())
        .toList();
  }

  record Change(String title, Boolean favorite) {}

  @PatchMapping("/{id}")
  Object change(
      @PathVariable UUID id, @RequestHeader("If-Match") int version, @RequestBody Change change) {
    var chat = check(id);
    if (chat.rev() != version) throw new Problem(412, "VERSION_MISMATCH", "会话已改变");
    var body = (com.fasterxml.jackson.databind.node.ObjectNode) chat.body().deepCopy();
    if (change.favorite != null) body.put("favorite", change.favorite);
    return docs.update(
        chat, access.user(), change.title == null ? chat.title() : change.title, "ACTIVE", body);
  }

  @GetMapping("/{id}")
  Object history(@PathVariable UUID id) {
    check(id);
    var list = new ArrayList<>(docs.list("CHAT:" + id, access.user()));
    Collections.reverse(list);
    return list.stream().map(assistant::withEvidence).toList();
  }

  @org.springframework.transaction.annotation.Transactional
  @DeleteMapping("/{id}")
  public void delete(@PathVariable UUID id) {
    var chat = check(id);
    List<Documents.Item> page;
    do {
      page = docs.list("CHAT:" + id, access.user());
      for (var msg : page) docs.delete(msg, access.user());
    } while (page.size() == 100);
    docs.delete(chat, access.user());
  }

  private Documents.Item check(UUID id) {
    var chat = docs.own("CHAT", id, access.user());
    if (chat.body().path("epoch").asLong() != access.epoch()) throw Problem.denied();
    return chat;
  }

  @PostMapping("/{id}/messages")
  public Object message(@PathVariable UUID id, @RequestBody Message msg) {
    var chat = check(id);
    String q = msg.text;
    if (q == null || q.isBlank() || q.length() > 500) throw Problem.invalid("请输入1–500字问题");
    if (com.ledgerpilot.memory.MemoryGuard.sensitive(q))
      throw Problem.invalid("请先移除凭据、联系方式或完整个人识别号码再提问");
    var body = new LinkedHashMap<String, Object>();
    body.put("question", q);
    body.put(
        "answer",
        assistant.answer(
            id,
            q.strip(),
            msg.runId,
            msg.loanSelection,
            docs.list("CHAT:" + id, access.user()),
            body));
    if (!access.current(access.user(), access.epoch())) throw Problem.denied();
    if ("新会话".equals(chat.title()))
      docs.update(
          chat, access.user(), q.substring(0, Math.min(24, q.length())), "ACTIVE", chat.body());
    return assistant.withEvidence(
        docs.create(
            "CHAT:" + id,
            access.user(),
            "SELF",
            "ACTIVE",
            q.substring(0, Math.min(180, q.length())),
            body,
            0));
  }
}
