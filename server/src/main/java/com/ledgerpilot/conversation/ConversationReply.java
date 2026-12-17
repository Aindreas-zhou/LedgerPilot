package com.ledgerpilot.conversation;

import com.ledgerpilot.agent.AgentClient;
import com.ledgerpilot.common.Problem;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** §5.6. The model writes the reply. Verified tool facts are inserted verbatim. */
@Service
final class ConversationReply {
  enum Mode {
    CHAT,
    HELP,
    CLARIFY,
    FACTS,
    EXPORT_UNAVAILABLE
  }

  private static final Pattern FACT = Pattern.compile("\\[\\[F[1-3]\\]\\]");
  private final AgentClient agent;

  ConversationReply(AgentClient agent) {
    this.agent = agent;
  }

  String respond(
      Mode mode,
      String question,
      ConversationContext context,
      List<String> facts,
      String fallback,
      Map<String, Object> message) {
    message.put("replyMode", mode.name());
    try {
      var result =
          agent.request(
              "conversation/reply",
              Map.of(
                  "mode",
                  mode.name(),
                  "question",
                  question,
                  "recent",
                  context.recent(),
                  "memories",
                  context.memories(),
                  "facts",
                  facts));
      String reply = result.path("reply").asText().strip();
      if (!reply.isBlank()) {
        if (mode == Mode.FACTS) {
          var tokens = FACT.matcher(reply).results().map(m -> m.group()).sorted().toList();
          var expected =
              java.util.stream.IntStream.rangeClosed(1, facts.size())
                  .mapToObj(i -> "[[F" + i + "]]")
                  .toList();
          if (!tokens.equals(expected)) return fallback;
          for (int i = 0; i < facts.size(); i++)
            reply = reply.replace(expected.get(i), facts.get(i));
        }
        message.put("replyModel", result.path("model").asText());
        return reply;
      }
    } catch (Problem e) {
      if (e.status != 503) throw e;
    }
    return fallback;
  }
}
