package com.ledgerpilot.agent;

import com.ledgerpilot.common.*;
import com.ledgerpilot.query.RunStore;
import com.ledgerpilot.security.Access;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@org.springframework.context.annotation.Profile("worker")
@Component
class AgentWorker {
  private final JdbcTemplate db;
  private final com.ledgerpilot.monitor.MonitorStore monitor;
  private final Access auth;
  private final RunStore runs;
  private final Delegations tickets;
  private final AgentClient client;
  private final ExecutorService executor = Executors.newFixedThreadPool(3);
  private final Semaphore slots = new Semaphore(3);

  AgentWorker(
      JdbcTemplate db,
      Access auth,
      RunStore runs,
      Delegations tickets,
      AgentClient client,
      com.ledgerpilot.monitor.MonitorStore monitor) {
    this.monitor = monitor;
    this.db = db;
    this.auth = auth;
    this.runs = runs;
    this.tickets = tickets;
    this.client = client;
  }

  @Scheduled(fixedDelay = 1500)
  void dispatch() {
    if (!slots.tryAcquire()) return;
    boolean submitted = false;
    try {
      var candidates =
          db.queryForList(
              """
update ai_task set state='RUNNING',lease_until=now()+interval '180 seconds',attempt=attempt+1
where id=(select id from ai_task where state='CREATED' or (state='RUNNING' and lease_until<now())
order by created_at limit 1 for update skip locked) returning *
""");
      if (candidates.isEmpty()) return;
      executor.submit(
          () -> {
            try {
              execute(candidates.getFirst());
            } finally {
              slots.release();
            }
          });
      submitted = true;
    } finally {
      if (!submitted) slots.release();
    }
  }

  private void execute(Map<String, Object> row) {
    UUID task = (UUID) row.get("id"), runId = (UUID) row.get("run_id");
    String owner = (String) row.get("owner"), target = (String) row.get("target");
    int attempt = (Integer) row.get("attempt");
    long epoch = (Long) row.get("epoch");
    String ticket = null;
    try {
      ticket = tickets.issue(task, attempt);
      var run = runs.get(runId);
      var f =
          run.issues(Access.org(owner)).stream()
              .filter(x -> x.identity().equals(target))
              .findFirst()
              .orElseThrow(Problem::missing);
      if (attempt > 4 || !auth.current(owner, epoch)) throw Problem.denied();
      if (run.batch().dual()) {
        var analysis = monitor.investigate(run, owner, target, (String) row.get("question"));
        if (!auth.current(owner, epoch)) throw Problem.denied();
        save(task, attempt, "PARTIAL", Map.of("fact", f, "analysis", analysis));
        return;
      }
      var result =
          client.request(
              "tasks",
              Map.of(
                  "taskId",
                  task,
                  "question",
                  row.get("question"),
                  "category",
                  f.code(),
                  "delegation",
                  ticket));
      if (!auth.current(owner, epoch) || !result.path("statement").asText().equals(f.code()))
        throw Problem.denied();
      // §5.7.3 Business facts come only from the frozen rule result.
      var safe = Map.of("fact", f, "analysis", result);
      boolean confirmed = "已证实".equals(result.path("grade").asText());
      if (confirmed
          && !Boolean.TRUE.equals(
              db.queryForObject(
                  """
select exists(select 1 from ai_event where task_id=? and payload->>'tool'='search_operation_logs'
and payload->'result'->>'proof' in ('RETRY_ACCEPTED','SKIPPED'))
""",
                  Boolean.class,
                  task))) throw Problem.denied();
      save(task, attempt, confirmed ? "COMPLETED" : "PARTIAL", safe);
    } catch (RuntimeException ex) {
      save(task, attempt, "FAILED", Map.of("message", "授权或调查依赖不可用，未发布未经核实的结果"));
    } finally {
      if (ticket != null) tickets.revoke(ticket);
    }
  }

  private void save(UUID id, int attempt, String state, Object result) {
    db.update(
        "update ai_task set state=?,result=?::jsonb where id=? and state='RUNNING' and attempt=?"
            + " and lease_until>now()",
        state,
        Json.write(result),
        id,
        attempt);
  }

  @jakarta.annotation.PreDestroy
  void close() {
    executor.shutdownNow();
  }
}
