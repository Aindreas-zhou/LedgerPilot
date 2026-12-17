package com.ledgerpilot.monitor;

import com.ledgerpilot.agent.AgentClient;
import com.ledgerpilot.common.Json;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * §5.9 Analyze after commit. An unavailable model cannot hold the collector or a database
 * transaction.
 */
@Component
@Profile("worker")
class AnalysisWorker {
  private final JdbcTemplate db;
  private final AgentClient agent;
  private final ExecutorService pool = Executors.newFixedThreadPool(2);
  private final Semaphore capacity = new Semaphore(2);

  AnalysisWorker(JdbcTemplate db, AgentClient agent) {
    this.db = db;
    this.agent = agent;
  }

  @Scheduled(fixedDelay = 1000)
  void dispatch() {
    if (!capacity.tryAcquire()) return;
    boolean launched = false;
    try {
      var rows =
          db.queryForList(
              """
update monitor_incident set state='RUNNING', attempts=attempts+1, available_at=now()+interval '60 seconds'
where id=(select id from monitor_incident where state in ('QUEUED','RUNNING') and available_at<=now()
order by available_at,id limit 1 for update skip locked) returning id,evidence::text,attempts
""");
      if (rows.isEmpty()) return;
      var row = rows.getFirst();
      pool.submit(
          () -> {
            try {
              analyze(
                  (UUID) row.get("id"), (String) row.get("evidence"), (int) row.get("attempts"));
            } finally {
              capacity.release();
            }
          });
      launched = true;
    } finally {
      if (!launched) capacity.release();
    }
  }

  private void analyze(UUID id, String evidence, int attempt) {
    try {
      if (attempt > 3) throw new IllegalStateException();
      var answer = agent.request("monitor/analyze", Map.of("evidence", Json.parse(evidence)));
      db.update(
          """
          update monitor_incident set state='COMPLETED',analysis=?::jsonb,analyzed_at=now()
          where id=? and state='RUNNING' and attempts=?
          """,
          Json.write(answer),
          id,
          attempt);
    } catch (RuntimeException unavailable) {
      db.update(
          """
          update monitor_incident set state=?,available_at=now()+interval '20 seconds'
          where id=? and state='RUNNING' and attempts=?
          """,
          attempt >= 3 ? "FAILED" : "QUEUED",
          id,
          attempt);
    }
  }

  @jakarta.annotation.PreDestroy
  void close() {
    pool.shutdownNow();
  }
}
