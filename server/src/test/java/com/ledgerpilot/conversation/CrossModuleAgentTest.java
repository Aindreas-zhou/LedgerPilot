package com.ledgerpilot.conversation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.agent.AgentClient;
import com.ledgerpilot.common.*;
import com.ledgerpilot.files.CreditTools;
import com.ledgerpilot.knowledge.*;
import com.ledgerpilot.security.Access;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;

class CrossModuleAgentTest {
  private final Access auth = mock(Access.class);
  private final AgentClient model = mock(AgentClient.class);
  private final CreditTools credit = mock(CreditTools.class);
  private final KnowledgeApi kb = mock(KnowledgeApi.class);
  private final OperationalTools ops = mock(OperationalTools.class);
  private final ReadOnlyAgent service =
      new ReadOnlyAgent(model, credit, auth, new PolicyTool(kb), ops);
  private final ConversationContext context =
      new ConversationContext(List.of(), "", "NONE", List.of());
  private final Map<String, Object> body = new HashMap<>();
  private final LocalDate day = LocalDate.of(2026, 10, 17);
  private final UUID doc = UUID.randomUUID();
  private final String q = "合同 LC000041 为什么降额，是否符合制度？";

  @BeforeEach
  void setup() {
    when(auth.current(anyString(), anyLong())).thenReturn(true);
    when(auth.user()).thenReturn("U-HQ-INV");
    when(auth.canReadDetail()).thenReturn(true);
    when(auth.canReadData()).thenReturn(true);
    when(auth.canMonitor()).thenReturn(true);
  }

  private CreditTools.Result row(String key, String value) {
    return new CreditTools.Result(
        "查到一条",
        1,
        List.of(
            Json.MAPPER
                .createObjectNode()
                .put("application", "AP000041")
                .put("version", "v2")
                .put(key, value)));
  }

  private void loan() {
    when(credit.lookup(eq(true), eq(q), isNull(), anyList(), isNull(), anyMap()))
        .thenReturn(row("contract", "LC000041"));
    when(credit.follow(eq("applications"), any())).thenReturn(row("approved", "33500"));
    var terminal = row("node", "审批终审");
    terminal.rows().getFirst().put("time", day + " 08:54:00");
    when(credit.follow(eq("approvals"), any())).thenReturn(terminal);
  }

  private void policy(LocalDate date) {
    var hit =
        new KnowledgeIndex.Hit(
            doc,
            "KNOWLEDGE",
            2,
            1,
            "制度",
            "第一条",
            "条款",
            "PARENT_CHILD",
            List.of(new KnowledgeIndex.Evidence(1, "第一条", "条款")));
    when(kb.retrieve(anyString(), anyString(), eq(date)))
        .thenReturn(new KnowledgeIndex.Result(List.of(hit), "PARENT_CHILD", "RRF"));
    when(kb.parentReference("KNOWLEDGE", doc, 2, 1, date))
        .thenReturn(
            Optional.of(Map.of("title", "制度", "version", 2, "locator", "第一条", "excerpt", "条款")));
  }

  private JsonNode call(String action, String target) {
    return Json.MAPPER
        .createObjectNode()
        .put("action", action)
        .put("requestId", "id-" + action)
        .put("target", target)
        .put("query", action.equals("knowledge") ? "降额审批规则" : "");
  }

  private JsonNode finish(String answer, String... refs) {
    return Json.MAPPER.valueToTree(
        Map.of("action", "finish", "answer", answer, "refs", refs, "requestId", "reply"));
  }

  private String runLoan(String answer) {
    loan();
    when(model.request(eq("conversation/step"), any()))
        .thenReturn(
            call("applications", "E1"),
            call("approvals", "E2"),
            call("knowledge", "E2"),
            finish(answer, "E1", "E2", "E3", "E4"));
    return service.answer(true, q, null, List.of(), null, context, body);
  }

  private Documents.Item project() {
    return service.project(
        new Documents.Item(
            UUID.randomUUID(),
            "CHAT",
            "U-HQ-INV",
            "SELF",
            "ACTIVE",
            "title",
            Json.MAPPER.valueToTree(body),
            1,
            Instant.now()));
  }

  @Test
  void resolvesTerminalDateAndRechecksReferences() {
    policy(day);
    assertEquals("有审批意见和制度依据", runLoan("有审批意见和制度依据"));
    verify(kb, times(1)).retrieve(anyString(), anyString(), eq(day));
    verify(kb, never()).retrieve(anyString(), anyString(), eq(PolicyTool.today()));
    assertEquals(4, ((List<?>) body.get("reactSteps")).size());
    assertEquals(3, ((List<?>) body.get("loanEvidence")).size());
    var result = project().body();
    assertFalse(result.has("policyRefs"));
    assertEquals(day.toString(), result.at("/knowledgeEvidence/0/asOf").asText());
    assertEquals("E4", result.at("/knowledgeEvidence/0/ref").asText());
    when(kb.parentReference("KNOWLEDGE", doc, 2, 1, day)).thenReturn(Optional.empty());
    assertTrue(project().body().path("answer").asText().contains("不可见"));
    assertFalse(project().body().has("knowledgeEvidence"));
  }

  @Test
  void todayIsNeverHistoricalProof() {
    var now = PolicyTool.today();
    policy(now);
    when(kb.retrieve(anyString(), anyString(), eq(day)))
        .thenReturn(new KnowledgeIndex.Result(List.of(), "PARENT_CHILD", "RRF"));
    var text = runLoan("仅见现行资料。");
    assertTrue(text.contains("无法判断审批当日是否合规"));
    assertTrue(project().body().at("/knowledgeEvidence/0/referenceOnly").asBoolean());
    assertEquals(now.toString(), project().body().at("/knowledgeEvidence/0/asOf").asText());
  }

  @Test
  void rejectsDefinitiveVerdictWithoutHistoricalPolicy() {
    policy(PolicyTool.today());
    when(kb.retrieve(anyString(), anyString(), eq(day)))
        .thenReturn(new KnowledgeIndex.Result(List.of(), "PARENT_CHILD", "RRF"));
    var answer = runLoan("审批符合当时的制度。");
    assertFalse(answer.contains("审批符合当时"));
    assertTrue(answer.contains("无法判断审批当日是否合规"));
  }

  @Test
  void refinedSearchRequiresTheApplicableCitationForThatApplication() {
    var turn = new AgentTurn(body, q);
    turn.credit("applications", row("name", "模拟甲"), "intent");
    assertTrue(turn.containsCustomerName("模拟甲 降额"));
    assertFalse(turn.containsCustomerName("负债偏高 降额"));
    policy(PolicyTool.today());
    var policies = new PolicyTool(kb);
    turn.policy("E1", policies.search("额度", null, true), "first");
    policy(day);
    turn.policy("E1", policies.search("额度审批", day, true), "second");
    assertTrue(turn.notices.isEmpty());
    assertFalse(turn.citesPolicies(List.of("E1", "E2")));
    assertTrue(turn.citesPolicies(List.of("E1", "E3")));
  }

  @Test
  void combinedQuestionKeepsApprovalDateSeparateFromOperations() {
    loan();
    String ask = q + "再查今天总账运行告警和对账结果";
    var first = credit.lookup(true, q, null, List.of(), null, body);
    when(credit.lookup(eq(true), eq(ask), isNull(), anyList(), isNull(), anyMap()))
        .thenReturn(first);
    var versions = Map.of(UUID.randomUUID(), 1);
    var reading = new OperationalTools.Reading("告警", 1, PolicyTool.today(), "ALL", versions);
    when(ops.monitor(eq(ask), anyList(), anyMap(), isNull())).thenReturn(reading);
    when(ops.reconcile(reading))
        .thenReturn(new OperationalTools.Reading("无差异", 0, reading.day(), "ALL", versions));
    policy(day);
    when(model.request(eq("conversation/step"), any()))
        .thenReturn(
            call("monitor", "E1"),
            call("applications", "E1"),
            call("approvals", "E3"),
            call("knowledge", "E3"),
            call("reconcile", "E2"),
            finish("审批有制度依据，运行有告警。", "E1", "E2", "E3", "E4", "E5", "E6"));
    var result = service.answer(true, ask, null, List.of(), null, context, body);
    assertTrue(result.contains("无法据此认定该笔贷款已入账"));
    assertEquals(day.toString(), project().body().at("/knowledgeEvidence/0/asOf").asText());
    assertEquals(6, ((List<?>) body.get("reactSteps")).size());
  }

  @Test
  void unknownTerminalDateDoesNotBorrowApplicationDate() {
    var other = row("node", "人工复核").rows().getFirst().put("time", "2026-10-16");
    assertNull(PolicyTool.approvalDay(List.of(other)));
    var terminal = other.deepCopy().put("node", "审批终审");
    assertNull(PolicyTool.approvalDay(List.of(terminal, terminal)));
    policy(PolicyTool.today());
    assertTrue(new PolicyTool(kb).search("审批额度", null, true).referenceOnly());
  }

  @Test
  void unrelatedPolicyCanBeDeclinedWithoutLosingVerifiedFacts() {
    String ask = "系统运行异常按制度如何处理？";
    var reading =
        new OperationalTools.Reading("日间分录漏发", 1, day, "SZ", Map.of(UUID.randomUUID(), 1));
    when(ops.monitor(eq(ask), anyList(), anyMap(), isNull())).thenReturn(reading);
    policy(day);
    var abstain = (com.fasterxml.jackson.databind.node.ObjectNode) finish("无依据的处置建议", "E1");
    abstain.put("policyMissing", true);
    when(model.request(eq("conversation/step"), any()))
        .thenReturn(call("knowledge", "E1"), abstain);
    var answer =
        service.operations(List.of(BusinessIntent.MONITOR), ask, List.of(), context, body, null);
    assertTrue(answer.contains("日间分录漏发"));
    assertTrue(answer.contains("未找到直接适用的处置条款"));
    assertFalse(answer.contains("无依据的处置建议"));
    assertFalse(body.containsKey("policyRefs"));
  }

  @Test
  void pendingRevisionHasNoPublishedDifferenceCount() {
    var runs = mock(com.ledgerpilot.query.RunStore.class);
    var versions = Map.of(UUID.randomUUID(), 2);
    when(runs.observed(versions)).thenReturn(List.of());
    var reading = new OperationalTools.Reading("有告警", 1, day, "SZ", versions);
    var result = new OperationalTools(null, runs, auth).reconcile(reading);
    verify(auth).orgScope("SZ");
    assertTrue(result.text().contains("未发布"));
    assertFalse(result.text().contains("0 项"));
  }

  @Test
  void oneLoopCanConsultPolicyThenReconcile() {
    String ask = "业务系统告警按制度如何处理，有账务差异吗？";
    var sameVersion = Map.of(UUID.randomUUID(), 2);
    var observed = new OperationalTools.Reading("发现告警", 1, day, "SZ", sameVersion);
    when(ops.monitor(eq(ask), anyList(), anyMap(), isNull())).thenReturn(observed);
    when(ops.reconcile(observed))
        .thenReturn(new OperationalTools.Reading("同版结果未发布", 0, day, "SZ", sameVersion));
    policy(day);
    when(model.request(eq("conversation/step"), any()))
        .thenReturn(
            call("knowledge", "E1"),
            call("reconcile", "E1"),
            finish("有告警，对账结果未发布。", "E1", "E2", "E3"));
    var answer =
        service.operations(List.of(BusinessIntent.MONITOR), ask, List.of(), context, body, null);
    assertEquals("有告警，对账结果未发布。", answer);
    assertEquals(List.of("发现告警", "同版结果未发布"), body.get("operationEvidence"));
    verify(ops).reconcile(same(observed));
    verifyNoInteractions(credit);
  }

  @Test
  void selectedReconciliationCanAskForItsOwnMonitoring() {
    var run = UUID.randomUUID();
    body.put("runId", run);
    body.put("org", "GZ");
    var selected =
        new OperationalTools.Reading("未发现差异", 0, day, "GZ", Map.of(UUID.randomUUID(), 1));
    when(ops.selected(run, "GZ", "核对")).thenReturn(selected);
    when(ops.monitor(anyString(), anyList(), anyMap(), same(selected)))
        .thenReturn(new OperationalTools.Reading("发生过告警", 1, day, "GZ", selected.versions()));
    when(model.request(eq("conversation/step"), any()))
        .thenReturn(call("monitor", "E1"), finish("运行有告警，账务未发现差异", "E1", "E2"));
    assertEquals(
        "运行有告警，账务未发现差异",
        service.operations(
            List.of(BusinessIntent.DIFFERENCES), "这批对账对应的运行异常呢？", List.of(), context, body, "核对"));
  }

  @Test
  void refusesFabricatedTargetsAndRevokedAccess() {
    loan();
    when(model.request(eq("conversation/step"), any()))
        .thenReturn(call("knowledge", "E99"), finish("伪造", "E1"));
    assertTrue(service.answer(true, q, null, List.of(), null, context, body).contains("未完成"));
    verifyNoInteractions(kb);
    when(auth.current(anyString(), anyLong())).thenReturn(true, false);
    assertThrows(
        Problem.class,
        () -> service.answer(true, q, null, List.of(), null, context, new HashMap<>()));
    verifyNoInteractions(kb);
  }

  @Test
  void monitoringOnlyRoleCannotEscalate() {
    when(auth.canReadDetail()).thenReturn(false);
    when(auth.canReadData()).thenReturn(false);
    var turn = new AgentTurn(body, "查制度和账务");
    turn.operation(
        "monitor",
        new OperationalTools.Reading("有告警", 1, day, "ALL", Map.of(UUID.randomUUID(), 1)),
        "id");
    assertTrue(turn.available(auth).isEmpty());
  }
}
