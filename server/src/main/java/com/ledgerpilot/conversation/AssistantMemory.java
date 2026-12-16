package com.ledgerpilot.conversation;

import com.ledgerpilot.common.Problem;
import com.ledgerpilot.knowledge.KnowledgeApi;
import com.ledgerpilot.memory.MemoryApi;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * §5.8–5.9. Chat can propose memory; personal confirmation and enterprise review remain separate.
 */
@Service
final class AssistantMemory {
  private static final Pattern PRIVATE_REQUEST =
      Pattern.compile("^(?:请)?(?:帮我)?(?:记住|记下|保存|记录)(?:我的|这条)?(工作习惯|个人经验|个人记忆|个人偏好)[：:]\\s*(.+)$");
  private static final Pattern SHARED_REQUEST =
      Pattern.compile("^(?:请)?(?:帮我)?(?:提交|分享|保存为)(?:这条)?共享经验[：:]\\s*(.+)$");

  private final MemoryApi memory;
  private final KnowledgeApi knowledge;

  AssistantMemory(MemoryApi memory, KnowledgeApi knowledge) {
    this.memory = memory;
    this.knowledge = knowledge;
  }

  static boolean privateRequest(String q) {
    return PRIVATE_REQUEST.matcher(q).matches();
  }

  static boolean sharedRequest(String q) {
    return SHARED_REQUEST.matcher(q).matches();
  }

  String remember(String q) {
    var request = PRIVATE_REQUEST.matcher(q);
    if (!request.matches()) return "告诉我你想记住的内容，例如“记住我的工作习惯：优先说结论，回答简短”。";
    try {
      String title = request.group(1).equals("个人偏好") ? "工作习惯" : request.group(1);
      memory.propose(new MemoryApi.Candidate(title, request.group(2)));
    } catch (Problem e) {
      if (e.status != 422) throw e;
      return e.getMessage();
    }
    return "已保存为个人记忆草稿。请到「记忆与经验 → 个人记忆」核对并确认，确认后我可以引用。";
  }

  String recall() {
    var items = memory.confirmed();
    if (items.isEmpty()) return "当前没有已确认的个人记忆。你可以记录工作习惯或个人经验，再到「记忆与经验」确认。";
    return "我记得以下已确认的工作习惯和个人经验：\n"
        + items.stream()
            .limit(10)
            .map(m -> "• " + m.title() + "：" + m.body().path("content").asText())
            .collect(Collectors.joining("\n"));
  }

  String share(String q) {
    var request = SHARED_REQUEST.matcher(q);
    if (!request.matches()) return "请提供一段准备共享的脱敏经验，例如“提交共享经验：先查接口接收，再核对重试记录”。";
    String content = request.group(1);
    if (content.length() > 450) return "请把共享经验整理到 450 字以内，保留检查步骤和适用条件。";
    try {
      knowledge.proposeExperience("助手提交的共享经验", content);
    } catch (Problem e) {
      if (e.status != 422) throw e;
      return e.getMessage();
    }
    return "共享经验已提交审核。审核发布后，有权限的员工可以在知识检索中找到它。";
  }

  boolean prefersBriefAnswers() {
    return memory.confirmed().stream()
        .filter(m -> m.title().equals("工作习惯"))
        .map(m -> m.body().path("content").asText())
        .anyMatch(
            s ->
                !s.matches(".*(?:不要|不用|不必|别).{0,8}(?:简短|简洁|精简).*")
                    && s.matches(".*(?:简短|简洁|精简).*"));
  }
}
