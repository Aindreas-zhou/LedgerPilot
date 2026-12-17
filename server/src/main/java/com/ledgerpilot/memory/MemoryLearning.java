package com.ledgerpilot.memory;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.agent.AgentClient;
import com.ledgerpilot.common.*;
import com.ledgerpilot.security.Access;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;

@Service
public class MemoryLearning {
  private final MemoryApi memory;
  private final Access access;
  private final JdbcTemplate db;
  private final AgentClient agent;

  public MemoryLearning(MemoryApi memory, Access access, JdbcTemplate db, AgentClient agent) {
    this.memory = memory;
    this.access = access;
    this.db = db;
    this.agent = agent;
  }

  public record Entry(UUID chat, String question, UUID message) {}

  public record Change(
      UUID id,
      int rev,
      String state,
      String title,
      String category,
      String content,
      String origin) {}

  public static Change view(Documents.Item item) {
    var b = item.body();
    return new Change(
        item.id(),
        item.rev(),
        item.state(),
        item.title(),
        b.path("category").asText("personal"),
        b.path("content").asText(),
        b.path("origin").asText());
  }

  /**
   * A deleted conversation or a different authorization epoch is never eligible. Exclude only the
   * supporting messages of forgotten memories, preserving unrelated user history.
   */
  private List<Entry> questions(UUID chat, boolean others, boolean learning, int limit) {
    return db
        .query(
            """
select c.id,m.body->>'question',m.id
from resource c join resource m on m.kind='CHAT:'||c.id::text and m.owner=c.owner
where c.kind='CHAT' and c.owner=? and c.body->>'epoch'=? and c.state='ACTIVE' and m.state='ACTIVE'
 and (c.expires_at is null or c.expires_at>now()) and (m.expires_at is null or m.expires_at>now())
 and (?::uuid is null or (c.id<>?)=?)
 and (not ? or (
  not exists (select from resource x where x.kind='MEMORY' and x.owner=c.owner and x.state='DELETED'
    and (jsonb_exists(x.body->'excludedMessages',m.id::text) or jsonb_exists(m.body->'memoryChanges',x.id::text)))
  and coalesce(m.body->>'learningDisabled','false')<>'true'
  and coalesce(m.body->'plannedActions'->>0,'') not in ('RECALL','HISTORY','SUMMARY','SHARE')))
order by m.created_at desc,m.id desc limit ?
""",
            (r, n) ->
                new Entry(r.getObject(1, UUID.class), r.getString(2), r.getObject(3, UUID.class)),
            access.user(),
            String.valueOf(access.epoch()),
            chat,
            chat,
            others,
            learning,
            limit)
        .stream()
        .filter(
            e ->
                e.question != null
                    && !e.question.isBlank()
                    && !MemoryGuard.sensitive(e.question)
                    && !MemoryGuard.unsafeInstruction(e.question))
        .toList();
  }

  public List<Entry> past(UUID chat, int limit) {
    return questions(chat, true, false, limit);
  }

  public static boolean temporary(String q) {
    return q.matches(
        "(?s).*(?:这次|本次|本轮|这一次|这回|仅此|临时|暂时|先别记|仅限这|这条回复|不要记|别记|不用记|不保存|不要保存|无需保存|假设|比如说|打个比方|举例说明).*");
  }

  public static boolean durable(String text) {
    return !temporary(text)
        && text.matches(
            "(?s).*(?:以后|今后|从现在|平时|习惯|喜欢|希望你|我希望|偏好|一般都|通常|请一直|默认|记住|记下|每次|总是|往后|务必|尽量|都要|优先|我更|我常|长期|每逢|我倾向|我爱|我要求|回答时|我用惯|总要|一直用).*");
  }

  public static boolean summaryRequest(String q) {
    return q.matches("(?s).*(?:会话|这段对话|本次对话|聊天|工作摘要|本次工作|今天的工作|刚才的工作|刚才的对话).*")
        && q.matches("(?s).*(?:总结|整理|归纳|保存|记住|生成|形成).*")
        && q.matches("(?s).*(?:长期记忆|工作摘要|记住|摘要|存到记忆).*")
        && !q.matches(".*(?:不要|别|取消).*");
  }

  public List<Change> learn(UUID id, String q, String mode, Map<String, Object> body) {
    boolean summary = mode.equals("summary"), turn = mode.equals("turn");
    if (!summary && !memory.automatic()) {
      body.put("learningDisabled", true);
      return List.of();
    }
    if (turn && (temporary(q) || MemoryGuard.unsafeInstruction(q) || MemoryGuard.sensitive(q))) {
      body.put("learningDisabled", true);
      return List.of();
    }
    var lines = new ArrayList<Entry>();
    if (turn) lines.add(new Entry(id, q, null));
    lines.addAll(questions(summary ? id : null, false, !summary, turn ? 12 : 80));
    lines.removeIf(
        e ->
            summary
                ? summaryRequest(e.question) || e.question.matches(".*(?:别记|不要记|不要保存|不保存).*")
                : temporary(e.question));
    if (lines.isEmpty()) return List.of();
    // Reopening history without new questions must not generate duplicate, paraphrased memories.
    if (mode.equals("review") && lines.getFirst().message() != null) {
      var prior =
          memory.live().stream()
              .filter(
                  m ->
                      "历史对话总结".equals(m.body().path("origin").asText())
                          && Set.of("ACTIVE", "PENDING").contains(m.state())
                          && lines
                              .getFirst()
                              .message()
                              .toString()
                              .equals(m.body().path("sourceMessages").path(0).asText()))
              .findFirst();
      if (prior.isPresent()) {
        body.put("unchanged", true);
        return List.of(view(prior.get()));
      }
    }
    JsonNode response;
    try {
      response =
          agent.request(
              "memory/extract",
              Map.of("mode", mode, "questions", lines.stream().map(Entry::question).toList()));
    } catch (Problem ex) {
      if (ex.status != 503) throw ex;
      body.put("learningUnavailable", true);
      return List.of();
    }
    if (!access.current(access.user(), access.epoch())) throw Problem.denied();
    body.put("memoryModel", response.path("model").asText());
    body.put("memoryRequestId", response.path("requestId").asText());
    var changes = new ArrayList<Change>();
    Set<String> titles = new HashSet<>();
    for (var item : response.path("items")) {
      var refs = item.path("sources").valueStream().map(JsonNode::asInt).distinct().toList();
      if (refs.isEmpty()
          || turn && !refs.contains(1)
          || refs.stream().anyMatch(n -> n < 1 || n > lines.size())) continue;
      String type = item.path("type").asText(),
          title = item.path("title").asText().strip(),
          content = item.path("content").asText().strip();
      if (MemoryGuard.sensitive(title + content)
          || MemoryGuard.unsafeInstruction(title + content)
          || (title + content)
              .matches("(?is).*(?:\\b(?:AP|LC|C|AL)\\d{3,}|\\d[\\d,.]*\\s*元|账户明细|客户姓名).*"))
        continue;
      if (summary && !type.equals("summary") || turn && type.equals("summary")) continue;
      var evidence = refs.stream().map(n -> lines.get(n - 1)).toList();
      if (type.equals("preference")
          && (turn ? !durable(q) : evidence.stream().noneMatch(e -> durable(e.question)))) {
        if (refs.size() < 2) continue;
        type = "habit";
      }
      if (type.equals("personal")
          && evidence.stream().noneMatch(e -> e.question.matches(".*(?:记住|记下|保存|记录).*"))) continue;
      if (type.equals("habit") && refs.size() < 2) continue;
      if (type.equals("summary"))
        title = summary ? "工作摘要 · " + id.toString().substring(0, 8) : "工作摘要 · 历史会话";
      String origin =
          switch (type) {
            case "preference" -> "对话明确偏好";
            case "habit" -> "从多次对话归纳";
            case "summary" -> summary ? "会话总结" : "历史对话总结";
            default -> "本人要求记住";
          };
      if (!titles.add(title)) continue;
      UUID source =
          evidence.stream().map(Entry::chat).distinct().count() == 1
              ? evidence.getFirst().chat
              : null;
      boolean isSummary = type.equals("summary");
      var support =
          lines.stream()
              .filter(
                  line ->
                      isSummary
                          || evidence.stream().anyMatch(e -> e.question.equals(line.question)))
              .map(Entry::message)
              .filter(Objects::nonNull)
              .distinct()
              .toList();
      var saved = memory.learn(type, title, content, origin, source, refs.size(), summary, support);
      if (saved != null) changes.add(view(saved));
    }
    if (!changes.isEmpty()) body.put("memoryChanges", changes.stream().map(Change::id).toList());
    return changes;
  }
}
