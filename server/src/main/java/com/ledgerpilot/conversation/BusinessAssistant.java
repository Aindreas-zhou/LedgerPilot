package com.ledgerpilot.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerpilot.agent.AgentClient;
import com.ledgerpilot.common.Documents;
import com.ledgerpilot.common.Problem;
import com.ledgerpilot.files.LoanApplications;
import com.ledgerpilot.files.LoanRequest;
import com.ledgerpilot.files.WorkbookAssistant;
import com.ledgerpilot.knowledge.KnowledgeAnswer;
import com.ledgerpilot.memory.MemoryApi;
import com.ledgerpilot.memory.MemoryLearning;
import com.ledgerpilot.query.Published;
import com.ledgerpilot.query.RunStore;
import com.ledgerpilot.query.TraceService;
import com.ledgerpilot.security.Access;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * §5.6 and §5.7. The model routes the turn. Business services supply data and enforce permissions.
 */
@Service
final class BusinessAssistant {
  private static final Pattern ISO_DAY = Pattern.compile("(?<!\\d)\\d{4}-\\d{2}-\\d{2}(?!\\d)");
  private static final Pattern RELATIVE_DAY = Pattern.compile("今天|今日|昨天|昨日|前天");
  static final Pattern UNSUPPORTED_PERIOD =
      Pattern.compile("上周|本周|这周|上月|本月|个月|上季度|本季度|今年|去年|最近\\s*[0-9一二三四五六七八九十]+\\s*天");
  private static final Map<String, String> BRANCHES =
      Map.of("ALL", "授权全行", "SZ", "深圳分行", "GZ", "广州分行");

  private final Access access;
  private final MonitorQuestion monitor;
  private final RunStore runs;
  private final TraceService trace;
  private final AgentClient agent;
  private final KnowledgeAnswer knowledge;
  private final MemoryApi memory;
  private final InvestigationRequest investigation;
  private final AssistantMemory assistantMemory;
  private final ConversationReply replies;
  private final WorkbookAssistant workbook;
  private final LoanApplications loans;
  private final ReadOnlyAgent readAgent;
  private final ConversationMemory personal;
  private final MemoryLearning learning;

  BusinessAssistant(
      Access access,
      MonitorQuestion monitor,
      RunStore runs,
      TraceService trace,
      AgentClient agent,
      KnowledgeAnswer knowledge,
      MemoryApi memory,
      InvestigationRequest investigation,
      AssistantMemory assistantMemory,
      ConversationReply replies,
      WorkbookAssistant workbook,
      LoanApplications loans,
      ReadOnlyAgent readAgent,
      ConversationMemory personal,
      MemoryLearning learning) {
    this.monitor = monitor;
    this.learning = learning;
    this.personal = personal;
    this.readAgent = readAgent;
    this.loans = loans;
    this.workbook = workbook;
    this.access = access;
    this.runs = runs;
    this.trace = trace;
    this.agent = agent;
    this.knowledge = knowledge;
    this.memory = memory;
    this.investigation = investigation;
    this.assistantMemory = assistantMemory;
    this.replies = replies;
  }

  String answer(
      UUID chatId,
      String q,
      UUID requestedRun,
      String loanSelection,
      List<Documents.Item> history,
      Map<String, Object> body) {
    if (q.matches("^(?:请|帮我|请帮我)?(?:执行)?(?:重跑|补账|调账|重新过账).*"))
      return "需要重跑或调账时，请联系原业务系统专业人员。你可以用助手查询获授权的业务数据。";
    var direct = personal.direct(chatId, q, history, body);
    if (direct.isPresent()) return direct.get();
    history =
        personal.forContext(history.stream().map(loans::project).map(readAgent::project).toList());
    if (!history.isEmpty()
        && history.getFirst().body().path("choice").path("kind").asText().equals("identifier")
        && q.matches("(?:没有|不知道|不清楚|算了|没有其他信息|都不知道)[。！!]?"))
      return "已跳过本次查询。之后提供姓名、客户号或申请编号任一项就可以继续。";
    var context = ConversationContext.from(history, personal.profile(q, body));
    var plan = plan(q, context, body);
    var actions =
        context.pointsToChatExport(q) ? List.of(BusinessIntent.EXPORT_CHAT) : plan.actions();
    // §5.6. Only recover a grounded, read-only lookup if planning failed or asked unnecessarily.
    boolean uncertain =
        actions.size() == 1
            && (actions.contains(BusinessIntent.CLARIFY) || !body.containsKey("intentModel"));
    if (uncertain
        && (q.matches("(?i).*(?:LC[0-9]{3,}|先息后本|等额本金|等额本息|贷款合同).*")
            || (q.matches(".*(?:去查吧|没有|执行吧|继续查).*")
                && !history.isEmpty()
                && history.getFirst().body().path("question").asText().contains("合同")))) {
      actions = List.of(BusinessIntent.LOAN_CONTRACTS);
    }
    if (uncertain
        && Set.of(
                BusinessIntent.CLARIFY,
                BusinessIntent.DETAIL,
                BusinessIntent.CHAT,
                BusinessIntent.WORKBOOK_QUERY,
                BusinessIntent.KNOWLEDGE)
            .contains(actions.getFirst())
        && !q.matches(".*(?:个人文件|本人上传|刚上传|个人工作簿).*")
        && (LoanRequest.explicit(q)
            || LoanRequest.continues(q, history)
            || (actions.getFirst() == BusinessIntent.CLARIFY
                && q.matches(
                    ".*(?:帮我|我要|想|请)?(?:查|找|查看|查询|调出)(?:一下)?(?:贷款|借款|信贷)申请(?:资料|记录)?[。？?]?")))) {
      actions = List.of(BusinessIntent.LOAN_APPLICATIONS);
    }
    // If the model requests clarification about a prior result, offer the actual rows
    // from that conversation instead of asking the user to retype an identifier.
    if (actions.equals(List.of(BusinessIntent.CLARIFY))
        && !history.isEmpty()
        && q.matches(".*(?:这笔|那笔|该笔|这份|那份|上一笔|第一笔).*")
        && !history.getFirst().body().path("loanEvidence").isEmpty()) {
      actions =
          List.of(
              q.contains("合同") && !q.matches(".*(?:审批|申请|降额).*")
                  ? BusinessIntent.LOAN_CONTRACTS
                  : BusinessIntent.LOAN_APPLICATIONS);
    }
    actions = MonitorQuestion.route(q, context.resultType(), actions);
    // A policy question about a specific case must start with its authorized business record.
    if (access.canReadDetail()
        && Set.of(
                BusinessIntent.KNOWLEDGE,
                BusinessIntent.CLARIFY,
                BusinessIntent.LOAN_APPLICATIONS,
                BusinessIntent.LOAN_CONTRACTS,
                BusinessIntent.MONITOR,
                BusinessIntent.DIFFERENCES)
            .containsAll(actions)) {
      if (q.matches("(?is).*LC[0-9]{3,}.*")) actions = List.of(BusinessIntent.LOAN_CONTRACTS);
      else if (q.matches("(?is).*AP[0-9]{3,}.*"))
        actions = List.of(BusinessIntent.LOAN_APPLICATIONS);
      else if (actions.contains(BusinessIntent.KNOWLEDGE)
          && !history.isEmpty()
          && history.getFirst().body().has("loanEvidence")
          && q.matches("(?s).*(?:这笔|该笔|这份|上笔|这次审批|这次降额).*"))
        actions = List.of(BusinessIntent.LOAN_APPLICATIONS);
    }
    body.put("plannedActions", actions.stream().map(Enum::name).toList());
    if (actions.equals(List.of(BusinessIntent.RECALL))) return personal.recall(q, body);
    if (!actions.contains(BusinessIntent.SHARE) && !actions.contains(BusinessIntent.EXPORT_CHAT)) {
      var updates = learning.learn(chatId, q, "turn", body);
      if (actions.size() == 1
          && (actions.contains(BusinessIntent.PREFERENCE)
              || actions.contains(BusinessIntent.REMEMBER)
              || (actions.contains(BusinessIntent.CHAT) || actions.contains(BusinessIntent.CLARIFY))
                  && !updates.isEmpty()
                  && MemoryLearning.durable(q)
                  && !q.matches(".*(?:帮我查|查询|解释|比较|分析|如何|为什么|怎么|举例).*"))) {
        if (!updates.isEmpty()) {
          body.remove("usedMemories");
          body.put("toolSteps", List.of("归纳个人偏好并写入本人记忆"));
          return "已记住，后续对话会按这些偏好回答。你可以随时在「记忆与经验」修改或删除。";
        }
        if (!memory.automatic()) return "自动记忆已关闭，本次没有写入。你可以在「记忆与经验」重新开启。";
        if (MemoryLearning.temporary(q)) return "这次按你的要求处理，不改变长期偏好。";
        if (!BusinessIntent.explicitPreference(q) && !AssistantMemory.privateRequest(q))
          return "没有提取到可保存的个人偏好或经验，本轮没有写入记忆。";
      }
    }
    if ((actions.contains(BusinessIntent.MONITOR) || actions.contains(BusinessIntent.DIFFERENCES))
        && actions.stream()
            .allMatch(
                a ->
                    Set.of(
                                BusinessIntent.MONITOR,
                                BusinessIntent.DIFFERENCES,
                                BusinessIntent.KNOWLEDGE)
                            .contains(a)
                        && authorized(a))) {
      boolean fromMonitor =
          actions.contains(BusinessIntent.MONITOR)
              && (requestedRun == null || !actions.contains(BusinessIntent.DIFFERENCES));
      String accounting =
          fromMonitor
              ? null
              : businessData(BusinessIntent.DIFFERENCES, q, requestedRun, history, body);
      return readAgent.operations(actions, q, history, context, body, accounting);
    }
    if (actions.size() == 1) {
      var action = actions.getFirst();
      if (action == BusinessIntent.LOAN_APPLICATIONS || action == BusinessIntent.LOAN_CONTRACTS) {
        if (!authorized(action)) return "当前账号没有信贷明细查询权限。";
        if (q.matches(".*(?:不要查|别查|不用查|停止查询|取消查询).*")) return "已跳过查询。";
        return readAgent.answer(
            action == BusinessIntent.LOAN_CONTRACTS,
            q,
            plan.workbook(),
            history,
            loanSelection,
            context,
            body);
      }
      if (access.canReadData()
          && action == BusinessIntent.CLARIFY
          && q.matches(".*(?:手续费|交易金额|本金).*")) {
        body.put("replyMode", "CLARIFY");
        body.put(
            "choice",
            Map.of(
                "kind",
                "metric",
                "title",
                "选择查询口径",
                "options",
                q.contains("手续费")
                    ? List.of("收费总额", "退费总额", "手续费净额")
                    : List.of("转出本金", "转入本金", "净本金")));
        return "选择一项口径即可查询。";
      }
      if (action == BusinessIntent.EXPORT_CHAT)
        return replies.respond(
            ConversationReply.Mode.EXPORT_UNAVAILABLE,
            q,
            context,
            List.of(),
            "明白，你想导出刚才的对话。当前还没有会话下载功能，你可以选中并复制这段聊天。",
            body);
      if (action == BusinessIntent.HELP) {
        String ability = help();
        return replies.respond(
            ConversationReply.Mode.HELP, q, context, List.of(ability), ability, body);
      }
      if (action == BusinessIntent.CHAT)
        return replies.respond(
            ConversationReply.Mode.CHAT, q, context, List.of(), "我暂时无法生成对话回复。你可以继续提问或稍后重试。", body);
      if (action == BusinessIntent.CLARIFY
          || (action == BusinessIntent.DETAIL
              && ResultContext.reference(q).isEmpty()
              && ResultContext.recentResult(history).flatMap(ResultContext::singleKey).isEmpty())) {
        if (!history.isEmpty()
            && history.getFirst().body().has("choice")
            && q.matches(".*(?:不知道|不清楚|不记得|没有|算了).*")) return "可以先跳过。之前的选择仍保留在对话中，找到线索后可随时继续。";
        String clarification =
            replies.respond(
                ConversationReply.Mode.CLARIFY,
                q,
                context,
                List.of(),
                "告诉我你想查的记录或需要完成的操作即可。",
                body);
        if (clarification.matches("(?s).*[?？].*")
            && (history.isEmpty() || !history.getFirst().body().has("choice"))) {
          body.put("choice", Map.of("kind", "clarify", "title", "补充查询条件", "prompt", clarification));
        }
        return clarification;
      }
    }
    var answers = new ArrayList<String>();
    var steps = new ArrayList<String>();
    for (var action : actions) {
      if (!access.current(access.user(), access.epoch())) throw Problem.denied();
      if (!authorized(action)) {
        answers.add(
            action == BusinessIntent.MONITOR
                ? "当前账号没有业务系统运行监测权限，无法判断运行情况。"
                : "当前账号无权使用这项业务工具。你仍可以查看已授权的助手能力。");
        continue;
      }
      String result =
          switch (action) {
            case KNOWLEDGE ->
                knowledge(
                    q,
                    plan.search(),
                    history.stream().filter(ConversationContext::safeTurn).toList(),
                    context.memories(),
                    body);
            case MONITOR -> monitor.answer(q, history, body);
            case WORKBOOK_QUERY -> workbook.answer(q, plan.workbook(), body);
            default -> execute(action, q, requestedRun, history, body);
          };
      if (!result.isBlank()) answers.add(result);
      if (action.toolLabel() != null) steps.add(action.toolLabel());
    }
    if (!steps.isEmpty()) body.put("toolSteps", steps);
    String fallback = String.join("\n\n", answers);
    if (body.get("rag") instanceof Map<?, ?> rag && rag.get("model") instanceof String)
      return fallback;
    if (answers.isEmpty()) return fallback;
    return replies.respond(ConversationReply.Mode.FACTS, q, context, answers, fallback, body);
  }

  private boolean authorized(BusinessIntent action) {
    if (action == BusinessIntent.MONITOR) return access.canMonitor();
    if (action.needsDetail()) return access.canReadDetail();
    return !action.needsData() || access.canReadData();
  }

  private String execute(
      BusinessIntent intent,
      String q,
      UUID requestedRun,
      List<Documents.Item> history,
      Map<String, Object> body) {
    return switch (intent) {
      case HELP -> help();
      case PREFERENCE -> savePreference(q);
      case REMEMBER -> assistantMemory.remember(q);
      case RECALL -> personal.recall(q, body);
      case SHARE -> assistantMemory.share(q);
      case CLARIFY ->
          access.canReadData()
              ? "可以再明确一下想查的是单笔交易、汇总金额，还是对账结果吗？"
              : "可以再说具体一些吗？例如查看已确认的工作习惯，或记录一条个人经验。";
      default -> businessData(intent, q, requestedRun, history, body);
    };
  }

  private String businessData(
      BusinessIntent intent,
      String q,
      UUID requestedRun,
      List<Documents.Item> history,
      Map<String, Object> body) {
    access.data();
    var key = ResultContext.reference(q);
    if (intent == BusinessIntent.DETAIL && key.isEmpty())
      key = ResultContext.recentResult(history).flatMap(ResultContext::singleKey);
    var prior =
        switch (intent) {
          case ORDINAL -> ResultContext.ordinalResult(history);
          case DETAIL, INVESTIGATE -> key.flatMap(k -> ResultContext.resultFor(history, k));
          default -> Optional.<JsonNode>empty();
        };
    boolean askedBranch = q.contains("广州") || q.contains("深圳") || q.contains("全行");
    String org =
        q.contains("广州")
            ? "GZ"
            : q.contains("深圳")
                ? "SZ"
                : q.contains("全行")
                    ? "ALL"
                    : prior
                        .map(b -> b.path("org").asText())
                        .filter(BRANCHES::containsKey)
                        .orElse(Access.org(access.user()));
    access.orgScope(org);

    if (UNSUPPORTED_PERIOD.matcher(q).find()) return "账务对话一次查一个业务日。请告诉我具体日期，例如 2026-12-14。";
    LocalDate day;
    try {
      day = requestedDay(q);
    } catch (DateTimeParseException ex) {
      return "请提供一个有效的业务日期，例如 2026-12-14。";
    }
    UUID boundRun = requestedRun;
    if (boundRun == null && day == null && !askedBranch)
      boundRun =
          prior
              .map(b -> b.path("runId").asText())
              .filter(s -> !s.isBlank())
              .map(UUID::fromString)
              .orElse(null);
    var resolved = (UUID) body.get("runId");
    if (boundRun == null && prior.isEmpty() && resolved != null) boundRun = resolved;
    com.ledgerpilot.query.Published run;
    try {
      run = boundRun == null ? runs.latest(day).orElse(null) : runs.get(boundRun);
    } catch (com.ledgerpilot.common.Problem e) {
      if (e.status == 404 && requestedRun == null) return "先前引用的演练已清理，请选择新的业务日后查询。";
      throw e;
    }
    if (run == null) return day == null ? "当前还没有已发布的对账结果。有结果后我可以查询账务金额和差异。" : day + " 暂无已发布的对账结果。";
    body.put("runId", run.id());
    body.put("org", org);
    body.put("dataLabel", "业务日期 " + run.batch().day() + " · " + BRANCHES.get(org));
    return switch (intent) {
      case ORDINAL -> ResultContext.locate(history, run, q, access);
      case DETAIL -> detail(run, org, key.orElse(null), body);
      case INVESTIGATE -> investigation.handle(run, org, q, body);
      case DIFFERENCES -> differences(run, org, body);
      default -> metric(run, org, intent, q, body);
    };
  }

  private record Plan(List<BusinessIntent> actions, String search, JsonNode workbook) {}

  private Plan plan(String q, ConversationContext context, Map<String, Object> body) {
    boolean hasBusinessContext =
        Set.of("DIFFERENCES", "TRANSACTIONS", "DETAIL").contains(context.resultType());
    var fallback = BusinessIntent.offlinePlan(q, hasBusinessContext);
    var available = Arrays.stream(BusinessIntent.values()).filter(this::authorized).toList();
    try {
      var response =
          agent.request(
              "intent",
              Map.of(
                  "question",
                  q,
                  "context",
                  context.resultType(),
                  "allowed",
                  available.stream().map(Enum::name).toList(),
                  "previous",
                  context.knowledgeQuestion(),
                  "recent",
                  context.recent()));
      var actions =
          response
              .path("actions")
              .valueStream()
              .map(v -> BusinessIntent.fromModel(v.asText()))
              .toList();
      if (!actions.isEmpty()
          && actions.size() <= 3
          && new HashSet<>(actions).size() == actions.size()
          && actions.stream().allMatch(available::contains)
          && (actions.size() == 1 || actions.stream().noneMatch(BusinessIntent::exclusive))) {
        body.put("intentModel", response.path("model").asText());
        String intentRequestId = response.path("requestId").asText("");
        if (!intentRequestId.isBlank()) body.put("intentRequestId", intentRequestId);
        if (actions.equals(List.of(BusinessIntent.PREFERENCE))
            && !BusinessIntent.explicitPreference(q)
            && fallback.stream().allMatch(action -> action.label != null))
          return new Plan(fallback, q, null);
        if (!actions.equals(List.of(BusinessIntent.CLARIFY))) {
          String search = response.path("knowledge_query").asText();
          return new Plan(
              actions,
              search.isBlank() || search.length() > 500 ? q : search,
              response.path(
                  (actions.contains(BusinessIntent.LOAN_APPLICATIONS)
                          || actions.contains(BusinessIntent.LOAN_CONTRACTS))
                      ? "loan_query"
                      : "workbook_query"));
        }
      }
    } catch (Problem e) {
      if (e.status != 503) throw e;
    }
    return new Plan(fallback, q, null);
  }

  private String help() {
    var answer = new ArrayList<String>();
    if (access.canReadData())
      answer.addAll(
          List.of(
              "我可以帮你查账和看对账结果：", "• 查账务金额，例如转出本金、转入本金或扣除退费后的手续费。", "• 核对核心、贷款和总账的数据是否对齐，查看有多少项差异。"));
    else answer.add("我可以帮你整理个人工作习惯和经验。");
    if (access.canMonitor()) answer.add("• 查看核心、贷款和总账系统的日间、日终运行监测和告警。");
    if (access.canReadDetail())
      answer.addAll(
          List.of(
              "• 按业务编号查看异常或追溯交易、会计分录和总账凭证。",
              "• 按你的明确要求发起异常调查，整理证据和可能原因。",
              "• 查找已发布的制度和经验，提交脱敏共享经验供审核。",
              "• 按姓名、客户号或申请编号查贷款申请，结合审批记录说明核定金额，还可以按金额、还款方式查贷款合同。",
              "• 根据终审日期查找对应制度，或从运行告警追查同版对账结果和处置规定。",
              "• 统计个人空间里已导入的工作表。"));
    answer.add("• 回忆提问、自动归纳个人偏好与反复出现的习惯，整理工作摘要供你确认后跨会话使用。");
    return String.join("\n", answer);
  }

  private String savePreference(String q) {
    if (!BusinessIntent.explicitPreference(q) || displayUnit(q) == null)
      return "你可以说“以后默认用元显示金额”，我会按这句话保存显示偏好。";
    String unit = displayUnit(q);
    var saved = memory.rememberUnit(unit);
    if (saved == null) return "自动记忆已关闭。";
    if (saved.state().equals("PENDING")) return "已有金额显示偏好，请在个人记忆中确认这次修改。";
    return "已保存金额显示偏好，以后默认用" + unit + "显示。";
  }

  private String knowledge(
      String question,
      String search,
      List<Documents.Item> history,
      List<String> memories,
      Map<String, Object> body) {
    try {
      LocalDate day = requestedDay(question);
      return knowledge.answer(
          question,
          search,
          day == null ? LocalDate.now(ZoneId.of("Asia/Shanghai")) : day,
          history,
          memories,
          body);
    } catch (DateTimeParseException ex) {
      return "请提供一个有效的制度适用日期。";
    }
  }

  Documents.Item withEvidence(Documents.Item item) {
    return personal.project(loans.project(readAgent.project(knowledge.withEvidence(item))));
  }

  private String differences(Published run, String org, Map<String, Object> body) {
    var issues = run.issues(org);
    if (!summaryOnly())
      body.put(
          "issues",
          issues.stream()
              .limit(10)
              .map(f -> Map.of("key", f.key(), "code", f.code(), "rule", f.rule()))
              .toList());
    if (issues.isEmpty())
      return run.batch().independentProof()
          ? "这一批账务核对没有发现差异或待确认项。该结论仅限本批对账，系统运行情况需查看运行监测。"
          : "目前没有发现明确差异，部分归属仍缺少独立的核验依据。";
    return "核对发现 " + issues.size() + " 项差异或待确认事项。" + (summaryOnly() ? "" : "你可以回复列表里的业务编号查看详情。");
  }

  private String detail(Published run, String org, String key, Map<String, Object> body) {
    if (summaryOnly()) return "你的账号可以查看差异数量，查看交易和证据明细需要明细权限。";
    access.detail();
    if (key == null) return "告诉我想看哪笔业务即可，例如回复上面列表里的编号 A。";
    var issues =
        run.issues(org).stream()
            .filter(f -> key.equalsIgnoreCase(f.key()) || key.equalsIgnoreCase(f.root()))
            .limit(10)
            .toList();
    if (!issues.isEmpty()) {
      body.put("detailKey", key);
      body.put(
          "issues",
          issues.stream()
              .map(f -> Map.of("key", f.key(), "code", f.code(), "rule", f.rule()))
              .toList());
      return "业务 "
          + key
          + " 在对账中标记了 "
          + issues.size()
          + " 项异常或待确认事项。\n"
          + String.join(
              "\n",
              issues.stream()
                  .map(
                      f -> "• 核对规则 " + f.rule() + "，预期 " + f.expected() + "，实际 " + f.actual() + "。")
                  .toList())
          + "\n如果想查原因，可以说“调查 "
          + key
          + " 的原因”。";
    }
    return traceDetail(run, org, key, body);
  }

  private String traceDetail(Published run, String org, String key, Map<String, Object> body) {
    var event =
        run.batch().events().stream()
            .filter(e -> e.id().equalsIgnoreCase(key))
            .filter(e -> Published.visible(org, e.from()) || Published.visible(org, e.to()))
            .findFirst();
    if (event.isEmpty()) return "在本次业务日期和你可查看的范围内，没有找到编号 " + key + "。";
    var e = event.get();
    var linked = trace.trace(run, org, "event", e.id());
    body.put("detailKey", e.id());
    return "业务 "
        + e.id()
        + " 的交易金额是 "
        + BigDecimal.valueOf(e.amount(), 2)
        + " 元。"
        + "可追溯到 "
        + count(linked, "receives")
        + " 条分录接收记录、"
        + count(linked, "entries")
        + " 条会计分录、"
        + count(linked, "lines")
        + " 条总账凭证行。归属核验："
        + linked.get("proof")
        + "。";
  }

  private static int count(Map<String, Object> trace, String key) {
    return ((List<?>) trace.get(key)).size();
  }

  private String metric(
      Published run, String org, BusinessIntent intent, String q, Map<String, Object> body) {
    String unit = displayUnit(q);
    if (unit == null) unit = memory.unit();
    int scale = unit.equals("万元") ? 6 : unit.equals("元") ? 2 : 0;
    String result =
        intent.label
            + "为 "
            + BigDecimal.valueOf(run.metric(intent.name(), org), scale).toPlainString()
            + " "
            + unit
            + "。";
    if (!summaryOnly()
        && (intent == BusinessIntent.OUT_PRINCIPAL || intent == BusinessIntent.IN_PRINCIPAL)) {
      var ids = ResultContext.ids(run, org, intent.name());
      body.put("rowIds", ids);
      body.put("metric", intent.name());
      if (!ids.isEmpty()
          && (q.matches(".*(?:展开|详细|列出|明细).*")
              || (!q.matches(".*(?:简短|简洁|只要结论|只要金额).*") && !assistantMemory.prefersBriefAnswers())))
        result += "\n对应交易（按编号排序）" + String.join("、", ids);
    }
    return result;
  }

  private boolean summaryOnly() {
    return access.user().equals("U-HQ-SUM");
  }

  private static String displayUnit(String q) {
    if (q.contains("万元")) return "万元";
    if (q.matches(".*(?:用|以|按|默认|单位|显示|成|为)\\s*(?:人民币)?元.*")) return "元";
    if (q.matches(".*(?:用|以|按|默认|单位|显示|成|为)\\s*分(?:显示|展示|计算|统计|[。？?！!\\s]|$).*")) return "分";
    return null;
  }

  static LocalDate requestedDay(String q) {
    var iso = ISO_DAY.matcher(q);
    if (iso.find()) return LocalDate.parse(iso.group());
    var relative = RELATIVE_DAY.matcher(q);
    if (!relative.find()) return null;
    var today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    return switch (relative.group()) {
      case "前天" -> today.minusDays(2);
      case "昨天", "昨日" -> today.minusDays(1);
      default -> today;
    };
  }
}
