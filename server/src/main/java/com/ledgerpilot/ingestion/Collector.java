package com.ledgerpilot.ingestion;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@org.springframework.context.annotation.Profile("worker")
@Component
public class Collector {
  private final PacketSource source;
  private final Publisher publisher;
  private final JdbcTemplate db;
  private final CollectionQueue queue;
  private volatile String status = "UNKNOWN";
  private volatile Instant observedAt = Instant.EPOCH;

  Collector(PacketSource source, Publisher publisher, JdbcTemplate db, CollectionQueue queue) {
    this.queue = queue;
    this.source = source;
    this.publisher = publisher;
    this.db = db;
  }

  @Scheduled(fixedDelay = 5000, initialDelay = 1000)
  void collect() {
    try {
      if (!queue.enabled()) {
        status = "PAUSED";
        return;
      }
      queue.enqueue(source.changes(queue.position()));
      queue.detectFileChanges(source);
      var pending = queue.pending();
      if (!queue.enabled()) return;
      Map<UUID, String> stamps = new HashMap<>();
      for (var id : pending) stamps.put(id, source.fileStamp(id));
      var scopes = source.database(pending).stream().collect(Collectors.groupingBy(Packet::scope));
      status = "OBSERVED";
      observedAt = Instant.now();
      for (var group : scopes.entrySet()) {
        if (!queue.enabled()) return;
        try {
          var id = group.getKey();
          process(id, group.getValue());
          var stamp = stamps.get(id);
          if (stamp.equals(source.fileStamp(id)) && !"UNREADABLE".equals(stamp))
            queue.complete(id, stamp);
        } catch (RuntimeException ex) {
          queue.retry(group.getKey());
          status = "COLLECTOR_ERROR";
          LoggerFactory.getLogger(getClass())
              .warn("scope={} failed={}", group.getKey(), ex.getClass().getSimpleName());
        }
      }
    } catch (SQLException ex) {
      status = "UNKNOWN"; // Cannot observe the source; no assertion about upstream health.
    } catch (RuntimeException ex) {
      status = "COLLECTOR_ERROR";
      LoggerFactory.getLogger(getClass())
          .warn("collection failed: {}", ex.getClass().getSimpleName());
    } finally {
      db.update(
          "update collection_control set observed_at=?,status=? where source='SIM'",
          java.sql.Timestamp.from(observedAt),
          status);
    }
  }

  // 5.1.4. A verification channel never adds facts or amounts to the source of record.
  private String verification(Packet sourceOfRecord) {
    String policy = sourceOfRecord.observation().verification();
    if (policy == null) return "NONE";
    try {
      var verify =
          source.file(
              sourceOfRecord.scope(),
              sourceOfRecord.system(),
              sourceOfRecord.org(),
              sourceOfRecord.revision());
      if (verify.isPresent()) {
        var copy = verify.get();
        if (copy.valid()
            && copy.day().equals(sourceOfRecord.day())
            && copy.rows().equals(sourceOfRecord.rows())) return "MATCH";
      } else if ("REQUIRED".equals(policy)) return "WAITING_DATA";
    } catch (IOException | IllegalArgumentException ignored) {
      /* Invalid secondary source follows its own policy. */
    }
    return "OPTIONAL".equals(policy) ? "WARNING" : "BLOCKED_INPUT";
  }

  private void process(UUID id, List<Packet> rows) {
    if (rows.getFirst().dual()) {
      // A correction may arrive before collection of v1. Never collapse the original evidence.
      var versions = new TreeMap<Integer, Map<String, Packet>>();
      for (var p : rows)
        versions.computeIfAbsent(p.revision(), n -> new TreeMap<>()).put(p.key(), p);
      for (var version : versions.values())
        publisher.accept(version.values().iterator().next(), version, "NONE");
      return;
    }
    var all = new TreeMap<String, Packet>();
    for (Packet p : rows) all.merge(p.key(), p, (a, b) -> a.revision() > b.revision() ? a : b);
    var seed = rows.getFirst();
    try {
      for (var org : Gate.ORGS) {
        if ("ACC".equals(seed.system())) {
          for (String system : List.of("CORE", "GL"))
            source.file(id, system, org, 1).ifPresent(p -> all.put(p.key(), p));
        } else {
          var next = source.file(id, "ACC", org, 2);
          if (next.isEmpty()) next = source.file(id, "ACC", org, 1);
          next.ifPresent(p -> all.put(p.key(), p));
        }
      }
      var head = all.getOrDefault("CORE/SZ", seed);
      String verification = verification(head);
      publisher.accept(head, all, verification);

    } catch (IOException | IllegalArgumentException | ArithmeticException ex) {

      db.update(
          "insert into scope(id,day,scenario,state) values(?,?,?,'PLANNED') on conflict do nothing",
          id,
          seed.day(),
          seed.scenario());
      publisher.blocked(id, "BLOCKED_INPUT", List.of("载体或标识不合法"));
    }
  }
}
