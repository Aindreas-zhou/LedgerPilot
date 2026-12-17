package com.ledgerpilot.monitor;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.ingestion.Packet;
import com.ledgerpilot.reconciliation.model.Ledger.Finding;
import java.util.*;

/**
 * §5.9.1 SIM-R2. Use the business clock, not collection time. No scenario names in detection rules.
 */
public final class BusinessChecks {
  public record Fault(
      String code, String name, String key, String expected, String actual, List<String> records) {}

  public record Frame(
      String system,
      String org,
      String phase,
      int second,
      Map<String, Object> facts,
      List<Fault> faults) {}

  public static final int DAY = 15 * 3600, END = 25 * 3600;
  private final int threshold;

  public BusinessChecks(int seconds) {
    if (seconds <= 0) throw new IllegalArgumentException("接收时限必须为正数");
    threshold = seconds;
  }

  private static List<JsonNode> rows(Packet p, String name) {
    return p.rows().path(name).valueStream().toList();
  }

  private static List<JsonNode> before(Packet p, String name, String event) {
    return rows(p, name).stream()
        .filter(
            r ->
                event.equals(r.path("event").asText())
                    && r.path("at").asInt(Integer.MAX_VALUE) <= DAY)
        .sorted(Comparator.comparingInt(r -> r.path("at").asInt()))
        .toList();
  }

  private static String stamp(JsonNode row) {
    return "%s %02d:%02d:%02d %s"
        .formatted(
            row.path("id").asText(),
            row.path("at").asInt() / 3600,
            row.path("at").asInt() / 60 % 60,
            row.path("at").asInt() % 60,
            row.path("code").asText(""))
        .strip();
  }

  private static List<String> trace(Packet src, Packet gl, String key) {
    var result = new ArrayList<String>();
    for (var table : List.of("logs", "sends"))
      before(src, table, key).forEach(row -> result.add(stamp(row)));
    for (var table : List.of("acks", "logs"))
      before(gl, table, key).forEach(row -> result.add(stamp(row)));
    return result;
  }

  public List<Frame> intraday(Packet core, Packet loan, Packet gl) {
    var frames = new ArrayList<Frame>();
    var glFaults = new ArrayList<Fault>();
    int sent = 0;
    for (var src : List.of(core, loan)) {
      var faults = new ArrayList<Fault>();
      var events = rows(src, "events");
      int sentCount = 0, failed = 0;
      for (var e : events) {
        String key = e.path("id").asText();
        var logs = trace(src, gl, key);
        if (e.path("state").asText().equals("FAILED")) {
          failed++;
          faults.add(
              new Fault(
                  "PROCESS_FAILED",
                  "业务处理失败",
                  key,
                  "业务成功",
                  e.path("kind").asText() + " · FAILED",
                  logs));
          continue;
        }
        var sends = before(src, "sends", key);
        if (sends.isEmpty()) {
          faults.add(new Fault("NO_SEND", "分录漏发", key, "成功业务应发送一组分录", "截至 15:00 没有发送记录", logs));
          continue;
        }
        sentCount += sends.size();
        if (sends.size() > 1)
          faults.add(
              new Fault("DUP_SEND", "分录重复发送", key, "发送 1 次", "发送 " + sends.size() + " 次", logs));
        var acks = before(gl, "acks", key);
        if (acks.stream().anyMatch(a -> "REJECTED".equals(a.path("status").asText()))) {
          glFaults.add(
              new Fault("GL_REJECT", "总账拒收", key, src.system() + " 分录应接收", "总账返回拒收回执", logs));
          continue;
        }
        int start = sends.getFirst().path("at").asInt();
        Integer ack =
            acks.stream()
                .filter(a -> a.path("status").asText().equals("ACCEPTED"))
                .map(a -> a.path("at").asInt())
                .findFirst()
                .orElse(null);
        if (late(start, ack, DAY, threshold))
          glFaults.add(
              new Fault(
                  "GL_DELAY",
                  "总账接收延迟",
                  key,
                  src.system() + " 发送后 " + threshold + " 秒内接收",
                  ack == null
                      ? "已等待 " + (DAY - start) + " 秒，未收到回执"
                      : "接收耗时 " + (ack - start) + " 秒",
                  logs));
      }
      sent += sentCount;
      frames.add(
          new Frame(
              src.system(),
              src.org(),
              "DAY",
              DAY,
              Map.of(
                  "business",
                  events.size(),
                  "failed",
                  failed,
                  "entries",
                  rows(src, "entries").size(),
                  "sent",
                  sentCount),
              faults));
    }
    long accepted =
        rows(gl, "acks").stream()
            .filter(
                r -> r.path("at").asInt() <= DAY && "ACCEPTED".equals(r.path("status").asText()))
            .count();
    frames.add(
        new Frame(
            "GL",
            gl.org(),
            "DAY",
            DAY,
            Map.of("sent", sent, "accepted", accepted, "threshold", threshold),
            glFaults));
    return frames;
  }

  public static boolean late(int start, Integer received, int observed, int threshold) {
    return received == null ? observed - start >= threshold : received - start > threshold;
  }

  public Frame closing(Packet packet) {
    boolean gl = "GL".equals(packet.system());
    var rows = rows(packet, gl ? "lines" : "entries");
    var closing =
        rows(packet, "close").stream()
            .filter(r -> r.path("at").asInt(Integer.MAX_VALUE) <= END)
            .toList();
    String key = packet.system() + "-" + packet.org();
    var faults = new ArrayList<Fault>();
    String status = "MISSING";
    var metrics = new LinkedHashMap<String, Object>();
    if (closing.isEmpty()) {
      faults.add(
          new Fault("MISSING_CLOSE", "日终交付未到", key, "应到 1 份清单", "截至次日 01:00 未到", List.of(key)));
    } else {
      var close = closing.getFirst();
      status = close.path("status").asText();
      metrics.put("batchAt", stamp(close));
      if (!"DONE".equals(status))
        faults.add(new Fault("BATCH_FAILED", "日终批次失败", key, "批次成功", status, List.of(stamp(close))));
      if (closing.size() != 1 || close.path("count").asInt(-1) != rows.size()) {
        status = "INVALID";
        faults.add(
            new Fault(
                "CONTROL",
                "交付控制数不符",
                key,
                "1 份清单，声明 " + close.path("count").asText() + " 行",
                closing.size() + " 份清单，实到 " + rows.size() + " 行",
                List.of(stamp(close))));
      }
    }
    metrics.put("batch", status);
    metrics.put("entries", rows.size());
    for (String side : List.of("D", "C")) {
      long fen =
          rows.stream()
              .filter(r -> side.equals(r.path("bucket").path("side").asText()))
              .mapToLong(r -> r.path("fen").asLong())
              .reduce(0, Math::addExact);
      metrics.put(side, Long.toString(fen));
    }
    if (gl) {
      metrics.put(
          "accepted",
          rows(packet, "receives").stream()
              .filter(r -> "ACCEPTED".equals(r.path("status").asText()))
              .count());
      metrics.put(
          "posted", rows.stream().filter(r -> "POSTED".equals(r.path("status").asText())).count());
    } else
      metrics.put(
          "sent",
          rows(packet, "sends").stream().map(r -> r.path("event").asText()).distinct().count());
    return new Frame(packet.system(), packet.org(), "END", END, metrics, faults);
  }

  public static String locate(Finding f, Map<String, Packet> packets) {
    if (Set.of("R01", "R02", "R11", "R12", "R13").contains(f.rule())
        || f.key().startsWith(f.org() + "/")) return "GL";
    var loan = packets.get("LOAN/" + f.org());
    if (loan != null
        && rows(loan, "events").stream().anyMatch(e -> e.path("id").asText().equals(f.root())))
      return "LOAN";
    return "CORE";
  }

  public static String explain(String code) {
    return switch (code) {
      case "GL_RECEIPT_MISSING" -> "总账接收遗漏";
      case "DUP_RECEIVE" -> "总账重复接收";
      case "ORPHAN_LEG" -> "来源分录缺少总账回执";
      case "UNBALANCED" -> "借贷不平";
      case "AMOUNT" -> "分录金额不符";
      case "POST_OVERDUE" -> "总账过账超期";
      case "POST_FAILED" -> "总账过账失败";
      case "GL_AMOUNT" -> "总账金额差异";
      case "GL_BUCKET_MISSING" -> "总账缺少汇总项";
      case "REF_MISSING" -> "过账缺少来源引用";
      case "REF_AMOUNT" -> "分录与凭证分摊金额不符";
      default -> "账务核对差异 · " + code;
    };
  }
}
