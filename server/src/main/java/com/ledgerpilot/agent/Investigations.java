package com.ledgerpilot.agent;

import com.ledgerpilot.common.*;
import com.ledgerpilot.query.RunStore;
import com.ledgerpilot.security.Access;
import java.io.IOException;
import java.util.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1")
public class Investigations {
  private final JdbcTemplate db;
  private final Access access;
  private final RunStore runs;
  private final AgentClient agent;

  Investigations(JdbcTemplate db, Access access, RunStore runs, AgentClient agent) {
    this.agent = agent;
    this.db = db;
    this.access = access;
    this.runs = runs;
  }

  @GetMapping("/agent/health")
  Object health() {
    access.data();
    try {
      return agent.request("health", null);
    } catch (Problem e) {
      return Map.of("configured", false, "offline", true);
    }
  }

  record Input(UUID runId, String target, String question) {}

  record Start(UUID intentId) {}

  @Transactional
  public UUID startFromChat(UUID runId, String target, String question) {
    var intent = intent(new Input(runId, target, question));
    return (UUID) launch(new Start((UUID) intent.get("intentId"))).get("id");
  }

  @PostMapping("/investigation-intents")
  public Map<String, Object> intent(@RequestBody Input input) {
    access.detail();
    if (input.question() == null
        || input.question().isBlank()
        || input.question().length() > 2000
        || input.runId() == null) throw Problem.invalid("请选择差异并填写调查问题");
    if (runs.get(input.runId()).issues(Access.org(access.user())).stream()
        .noneMatch(f -> f.identity().equals(input.target()))) throw Problem.missing();
    UUID id = UUID.randomUUID();
    db.update(
        "insert into investigation_intent values(?,?,?,?,?,now()+interval '5 minutes',null,?)",
        id,
        access.user(),
        input.runId(),
        input.target(),
        input.question(),
        access.epoch());
    return Map.of("intentId", id);
  }

  @PostMapping("/investigations")
  @ResponseStatus(HttpStatus.ACCEPTED)
  @Transactional
  public Map<String, Object> launch(@RequestBody Start input) {
    access.detail();
    var user = access.user();
    var intent = input.intentId();
    var ids =
        db.queryForList(
            """
select id from investigation_intent where id=? and owner=? and expires_at>now() and auth_epoch=? for update
""",
            UUID.class,
            intent,
            user,
            access.epoch());
    if (ids.isEmpty()) throw Problem.missing();
    db.update(
        """
insert into ai_task(id,owner,intent_id,run_id,target,question,epoch,state)
select gen_random_uuid(),owner,id,run_id,target,question,?,'CREATED' from investigation_intent
where id=? and used_at is null on conflict do nothing
""",
        access.epoch(),
        intent);
    db.update("update investigation_intent set used_at=coalesce(used_at,now()) where id=?", intent);
    return db.queryForMap(
        "select id,state from ai_task where intent_id=? and owner=? and epoch=?",
        intent,
        user,
        access.epoch());
  }

  @GetMapping("/agent/tasks")
  Object tasks() {
    access.detail();
    return db.queryForList(
        "select id,run_id,question,state,created_at from ai_task where owner=? and epoch=? order by"
            + " created_at desc limit 50",
        access.user(),
        access.epoch());
  }

  @GetMapping("/agent/tasks/{id}")
  Map<String, Object> get(@PathVariable UUID id) {
    access.detail();
    var list =
        db.queryForList(
            "select id,run_id,question,state,result::text from ai_task where id=? and owner=? and"
                + " epoch=?",
            id,
            access.user(),
            access.epoch());
    if (list.isEmpty()) throw Problem.missing();
    var obj = list.getFirst();
    obj.put(
        "steps",
        db.queryForList(
            """
            select seq,created_at,payload->>'tool' as tool,payload->'result'->>'ref' as reference
            from ai_event where task_id=? order by seq
            """,
            id));
    if (obj.get("result") != null) obj.put("result", Json.parse(obj.get("result").toString()));
    return obj;
  }

  @PostMapping("/agent/tasks/{id}/cancel")
  public Object cancel(@PathVariable UUID id) {
    get(id);
    db.update(
        "update ai_task set state='CANCELLED' where id=? and owner=? and state in"
            + " ('CREATED','RUNNING')",
        id,
        access.user());
    return get(id);
  }

  @GetMapping(value = "/agent/tasks/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  SseEmitter stream(
      @PathVariable UUID id,
      @RequestHeader(value = "Last-Event-ID", defaultValue = "0") long last) {
    get(id);
    String user = access.user();
    long epoch = access.epoch();
    var out = new SseEmitter(185000L);
    Thread.startVirtualThread(() -> watch(id, out, last, user, epoch));
    return out;
  }

  private void watch(UUID id, SseEmitter out, long last, String user, long epoch) {
    try {
      for (int poll = 0; poll < 360 && access.current(user, epoch); poll++) {
        var state =
            db.queryForObject(
                "select state from ai_task where id=? and owner=?", String.class, id, user);
        var events =
            db.queryForList(
                "select seq,kind,payload::text from ai_event where task_id=? and seq>? order by"
                    + " seq",
                id,
                last);
        for (var e : events) {
          last = ((Number) e.get("seq")).longValue();
          out.send(SseEmitter.event().id("" + last).name("tool.completed").data(e.get("payload")));
        }
        if (!Set.of("CREATED", "RUNNING").contains(state)) {
          out.send(SseEmitter.event().name("task." + state.toLowerCase(Locale.ROOT)).data(state));
          break;
        }
        if (poll % 30 == 0) out.send(SseEmitter.event().comment("keep-alive"));
        Thread.sleep(500);
      }
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
    } catch (IOException | IllegalStateException ex) {
      /* Browser disconnected; task remains resumable. */
    } finally {
      out.complete();
    }
  }
}
