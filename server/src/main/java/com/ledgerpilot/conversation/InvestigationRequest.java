package com.ledgerpilot.conversation;

import com.ledgerpilot.agent.Investigations;
import com.ledgerpilot.query.Published;
import com.ledgerpilot.security.Access;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** 5.7.1. Only the authenticated user's own affirmative text can request a new investigation. */
@Service
final class InvestigationRequest {
  private static final Pattern REQUEST =
      Pattern.compile("^(?:请|帮我|请帮我)?(?:发起调查|调查|查明|核查原因|查原因)\\s*(.+)$");
  private static final Pattern KEY =
      Pattern.compile("(?<![a-zA-Z0-9_.:-])[A-Za-z0-9_.:-]+(?![a-zA-Z0-9_.:-])");
  private static final Pattern UNCERTAIN =
      Pattern.compile("不要|不必|不用|取消|停止|如果|假设|示例|是否|怎么调查|如何调查|[“”‘’「」\\x22\\x27\\n]");
  private final Investigations tasks;
  private final Access access;

  InvestigationRequest(Investigations tasks, Access access) {
    this.tasks = tasks;
    this.access = access;
  }

  static boolean explicit(String question) {
    return REQUEST.matcher(question.strip()).matches() && !UNCERTAIN.matcher(question).find();
  }

  String handle(Published run, String org, String question, Map<String, Object> body) {
    if (access.user().equals("U-HQ-SUM")) return "当前仅有汇总权限，无法发起调查。";
    String clarification = "请指定一项可见差异，例如“调查 A 为什么重复”，也可以在账务核对页选择。";
    var form = REQUEST.matcher(question.strip());
    if (!explicit(question) || !form.matches()) return clarification;
    var keys =
        KEY.matcher(form.group(1))
            .results()
            .map(x -> x.group().toUpperCase(Locale.ROOT))
            .distinct()
            .toList();
    if (keys.size() != 1) return clarification;
    var candidates =
        run.issues(org).stream()
            .filter(f -> keys.contains(f.key()) || keys.contains(f.root() == null ? "" : f.root()))
            .filter(f -> !question.contains("重复") || f.code().contains("DUP"))
            .filter(f -> !question.contains("遗漏") || f.code().contains("MISSING"))
            .toList();
    if (candidates.size() != 1) return clarification;
    var match = candidates.getFirst();
    var task = tasks.startFromChat(run.id(), match.identity(), question);
    body.put("taskId", task);
    body.put("intent", "INVESTIGATE");
    return "已按你的请求发起调查。目标 " + match.key() + "，对应的核对规则为 " + match.rule() + "。";
  }
}
