package com.ledgerpilot.reconciliation.model;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * V1.1 §5.2. Amounts are positive integer fen. Physical IDs and business keys are deliberately
 * separate: two accepts of one event are two facts.
 */
public final class Ledger {
  private Ledger() {}

  public enum Kind {
    TRANSFER,
    REVERSAL,
    CHARGE,
    REFUND,
    DISBURSE,
    REPAY,
    INTEREST
  }

  public enum State {
    SUCCESS,
    PROCESSING,
    FAILED
  }

  public enum Side {
    D,
    C;

    public Side opposite() {
      return this == D ? C : D;
    }
  }

  public enum Posting {
    IMPORTED,
    POSTED,
    FAILED
  }

  public enum Verdict {
    PASS,
    DIFFERENCE,
    PENDING,
    UNVERIFIABLE
  }

  public record Event(
      String id,
      Kind kind,
      String original,
      String parent,
      LocalDate day,
      String from,
      String to,
      String pair,
      long amount,
      long feeExpected,
      State state) {
    public Event {
      require(id, from, to);
      Objects.requireNonNull(day);
      Objects.requireNonNull(kind);
      Objects.requireNonNull(state);
      if (amount <= 0 || feeExpected < 0) throw new IllegalArgumentException("金额须为正，预期手续费不能为负");
      if (!from.equals(to)) require(pair);
      if (kind == Kind.REVERSAL || kind == Kind.REFUND) require(original);
      if (kind == Kind.CHARGE || kind == Kind.REFUND) require(parent);
    }

    public boolean success() {
      return state == State.SUCCESS;
    }

    public boolean reversed() {
      return kind == Kind.REVERSAL || kind == Kind.REFUND;
    }

    public boolean loan() {
      return kind == Kind.DISBURSE || kind == Kind.REPAY || kind == Kind.INTEREST;
    }

    public boolean fee() {
      return kind == Kind.CHARGE || kind == Kind.REFUND;
    }

    public boolean principal() {
      return kind == Kind.TRANSFER || kind == Kind.REVERSAL;
    }
  }

  public record Receive(String id, String eventId, String org, String status) {
    public Receive {
      require(id, eventId, org);
      if (!Set.of("ACCEPTED", "REJECTED", "PROCESSING").contains(status))
        throw new IllegalArgumentException("接收状态不在契约内");
    }

    public boolean accepted() {
      return "ACCEPTED".equals(status);
    }
  }

  public record Bucket(String org, String account, String peer, Side side, LocalDate day) {
    public Bucket {
      require(org, account);
      Objects.requireNonNull(day);
      Objects.requireNonNull(side);
    }

    public String key() {
      return String.join("/", org, account, peer == null ? "-" : peer, side.name(), day.toString());
    }
  }

  public record Entry(
      String id, String receiveId, String role, String pair, Bucket bucket, long fen) {
    public Entry {
      require(id, receiveId, role);
      positive(fen);
      Objects.requireNonNull(bucket);
    }
  }

  public record Line(
      String id, String journal, String token, Bucket bucket, long fen, Posting status) {
    public Line {
      require(id, journal, token);
      positive(fen);
      Objects.requireNonNull(bucket);
      Objects.requireNonNull(status);
    }
  }

  public record Allocation(String id, String entryId, int number, String target, long fen) {
    public Allocation {
      require(id, entryId, target);
      positive(fen);
      positive(number);
    }

    public String key() {
      return entryId + "/" + number;
    }
  }

  public record Batch(
      LocalDate day,
      List<Event> events,
      List<Receive> receives,
      List<Entry> entries,
      List<Line> lines,
      List<Allocation> expected,
      List<Allocation> actual,
      boolean independentProof,
      boolean historyCovered,
      boolean pastDeadline,
      boolean fresh) {
    public boolean dual() {
      return events.stream().anyMatch(Event::loan);
    }

    public Batch {
      Objects.requireNonNull(day);
      events = List.copyOf(events);
      receives = List.copyOf(receives);
      entries = List.copyOf(entries);
      lines = List.copyOf(lines);
      expected = List.copyOf(expected);
      actual = List.copyOf(actual);
    }
  }

  public record Finding(
      String rule,
      String code,
      String key,
      String org,
      String root,
      String expected,
      String actual,
      Verdict verdict,
      List<String> evidence) {
    public Finding {
      evidence = List.copyOf(evidence);
    }

    public String identity() {
      return rule + "|" + code + "|" + org + "|" + key;
    }
  }

  public record Report(
      List<Finding> findings, Set<String> passed, long affectedFen, int affectedCount) {
    public Report {
      findings = List.copyOf(findings);
      passed = Set.copyOf(passed);
    }

    public Verdict verdict() {
      for (var v : List.of(Verdict.DIFFERENCE, Verdict.UNVERIFIABLE, Verdict.PENDING))
        if (findings.stream().anyMatch(f -> f.verdict() == v)) return v;
      return Verdict.PASS;
    }
  }

  public static void require(String... values) {
    if (Stream.of(values).anyMatch(v -> v == null || !v.matches("[A-Za-z0-9_.:-]{1,128}")))
      throw new IllegalArgumentException("来源标识为空或超出格式限制");
  }

  private static void positive(long n) {
    if (n <= 0) throw new IllegalArgumentException("金额或序号必须大于零");
  }
}
