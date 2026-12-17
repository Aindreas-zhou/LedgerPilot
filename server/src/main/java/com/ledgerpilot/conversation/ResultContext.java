package com.ledgerpilot.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.common.Documents;
import com.ledgerpilot.query.Published;
import com.ledgerpilot.reconciliation.model.Ledger.Event;
import com.ledgerpilot.reconciliation.model.Ledger.Kind;
import com.ledgerpilot.security.Access;
import java.util.*;
import java.util.regex.Pattern;

/** 5.6.2. Resolve an ordinal only inside the saved ordered list, never against a newer query. */
final class ResultContext {
  private ResultContext() {}

  private static final Pattern ORDINAL = Pattern.compile("第([一二三四五六七八九十]|[1-9][0-9]{0,2})笔");

  private static final Pattern REFERENCE =
      Pattern.compile("(?<![a-zA-Z0-9_.:-])[a-zA-Z0-9][a-zA-Z0-9_.:-]{0,63}(?![a-zA-Z0-9_.:-])");

  static boolean bareReference(String question) {
    return REFERENCE.matcher(question.replaceFirst("[。？?！!]+$", "").strip()).matches();
  }

  static Optional<String> reference(String question) {
    var keys =
        REFERENCE
            .matcher(question)
            .results()
            .map(m -> m.group())
            .filter(s -> !s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))
            .filter(s -> !Set.of("SZ", "GZ", "ALL").contains(s.toUpperCase(Locale.ROOT)))
            .distinct()
            .toList();
    return keys.size() == 1 ? Optional.of(keys.getFirst()) : Optional.empty();
  }

  static Optional<JsonNode> recentResult(List<Documents.Item> history) {
    return history.stream()
        .map(Documents.Item::body)
        .filter(b -> b.has("issues") || b.has("rowIds") || b.has("detailKey"))
        .findFirst();
  }

  static String modelContext(List<Documents.Item> history) {
    if (!history.isEmpty() && history.getFirst().body().has("monitor")) return "MONITOR";
    return recentResult(history)
        .map(b -> b.has("issues") ? "DIFFERENCES" : b.has("rowIds") ? "TRANSACTIONS" : "DETAIL")
        .orElse("NONE");
  }

  static Optional<JsonNode> ordinalResult(List<Documents.Item> history) {
    return history.stream().map(Documents.Item::body).filter(b -> b.has("rowIds")).findFirst();
  }

  static Optional<JsonNode> resultFor(List<Documents.Item> history, String key) {
    return history.stream()
        .map(Documents.Item::body)
        .filter(
            b ->
                b.path("detailKey").asText().equalsIgnoreCase(key)
                    || b.path("rowIds")
                        .valueStream()
                        .anyMatch(id -> id.asText().equalsIgnoreCase(key))
                    || b.path("issues")
                        .valueStream()
                        .anyMatch(i -> i.path("key").asText().equalsIgnoreCase(key)))
        .findFirst();
  }

  static Optional<String> singleKey(JsonNode result) {
    if (result.has("detailKey")) return Optional.of(result.path("detailKey").asText());
    var values = result.path(result.has("issues") ? "issues" : "rowIds");
    if (values.size() != 1) return Optional.empty();
    return Optional.of(
        result.has("issues") ? values.get(0).path("key").asText() : values.get(0).asText());
  }

  static boolean followUp(String text) {
    return ORDINAL.matcher(text).find();
  }

  static List<String> ids(Published run, String org, String metric) {
    return run.batch().events().stream()
        .filter(e -> e.day().equals(run.batch().day()) && e.success())
        .filter(e -> e.kind() == Kind.TRANSFER)
        .filter(e -> Published.visible(org, metric.equals("IN_PRINCIPAL") ? e.to() : e.from()))
        .map(Event::id)
        .sorted()
        .limit(100)
        .toList();
  }

  static String locate(List<Documents.Item> messages, Published run, String q, Access access) {
    access.detail();
    var matcher = ORDINAL.matcher(q);
    if (!matcher.find()) return "请指定结果序号。";
    String ordinal = matcher.group(1);
    int n = "一二三四五六七八九十".indexOf(ordinal) + 1;
    if (n == 0) n = Integer.parseInt(ordinal);
    var prior = ordinalResult(messages);
    if (prior.isEmpty()) return "请先查询转出本金或转入本金的明细列表。";
    var previous = prior.get();
    if (!run.id().toString().equals(previous.path("runId").asText())) return "快照已切换，请重新选择结果列表。";
    var org = previous.path("org").asText();
    access.orgScope(org);
    var ids = previous.path("rowIds");
    if (n > ids.size()) return "原结果只有 " + ids.size() + " 笔，无法定位指定序号。";
    String id = ids.get(n - 1).asText();
    if (!ids(run, org, previous.path("metric").asText()).contains(id)) return "明细范围已变化，请重新查询。";
    var event =
        run.batch().events().stream().filter(e -> e.id().equals(id)).findFirst().orElseThrow();
    return "原列表第 "
        + n
        + " 笔 · "
        + event.id()
        + " · "
        + event.day()
        + " · "
        + event.from()
        + " → "
        + event.to()
        + " · "
        + event.amount()
        + " 分。";
  }
}
