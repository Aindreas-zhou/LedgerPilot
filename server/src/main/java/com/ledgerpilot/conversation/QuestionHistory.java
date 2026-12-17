package com.ledgerpilot.conversation;

import com.ledgerpilot.common.Documents;
import java.util.*;
import java.util.regex.Pattern;

/** §5.6. Positional requests are database lookups. Never ask the LLM to reconstruct a quote. */
final class QuestionHistory {
  private QuestionHistory() {}

  private static final Pattern LAST =
      Pattern.compile(
          "^(?:请问|请|帮我|告诉我|还记得|你还记得|你记得|你知道|回忆一下|说一下|重复一下)*(?:我|我的)?(?:刚才|刚刚|上上?个?|前一个|前一|上一|上上一)(?:一|个|次|条|句|轮|回|我|的|向你|对你|跟你|和你|提|说|问|过|了|你|是|什么|啥|问题|提问|内容|消息|哪|吗|呢|来着|话|在|还记得|能记得|记得|不|么)+$");

  static int offset(String q) {
    var text = q.replaceAll("[\\s，,？?。！!：:「」“”]", "");
    if (!LAST.matcher(text).matches() || !text.matches(".*(?:问题|问|说|一句|上句|消息|内容).*")) return -1;
    return text.contains("上上") ? 1 : 0;
  }

  static String recall(int index, List<Documents.Item> history, Map<String, Object> body) {
    body.put("plannedActions", List.of("HISTORY"));
    body.put("toolSteps", List.of("读取当前会话中的用户原话"));
    if (index >= history.size()) return "当前会话没有更早的这条提问。";
    var previous = history.get(index);
    body.put("historySource", previous.id());
    return "你"
        + (index == 0 ? "上" : "上上")
        + "个问题是「"
        + previous.body().path("question").asText()
        + "」。";
  }
}
