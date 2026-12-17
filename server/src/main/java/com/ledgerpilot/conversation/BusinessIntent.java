package com.ledgerpilot.conversation;

import java.util.*;
import java.util.regex.Pattern;

/** §5.6. The model selects an intent from this list. Actions are authorized separately. */
enum BusinessIntent {
  HELP,
  MONITOR,
  DIFFERENCES,
  DETAIL,
  INVESTIGATE,
  ORDINAL,
  KNOWLEDGE,
  PREFERENCE,
  REMEMBER,
  RECALL,
  SHARE,
  CLARIFY,
  CHAT,
  EXPORT_CHAT,
  WORKBOOK_QUERY,
  LOAN_APPLICATIONS,
  LOAN_CONTRACTS,
  OUT_PRINCIPAL("转出本金"),
  IN_PRINCIPAL("转入本金"),
  NET_PRINCIPAL("净本金"),
  FEE_GROSS("收费总额"),
  FEE_RETURN("退费总额"),
  FEE_NET("手续费净额");

  final String label;

  BusinessIntent() {
    this(null);
  }

  BusinessIntent(String label) {
    this.label = label;
  }

  private static final Map<String, BusinessIntent> NAMED_METRICS =
      Map.of(
          "转出本金", OUT_PRINCIPAL,
          "转出的本金", OUT_PRINCIPAL,
          "转入本金", IN_PRINCIPAL,
          "转入的本金", IN_PRINCIPAL,
          "净本金", NET_PRINCIPAL,
          "收费总额", FEE_GROSS,
          "退费总额", FEE_RETURN,
          "手续费净额", FEE_NET);

  private static final Pattern PREFERENCE_REQUEST =
      Pattern.compile("^(?:请)?(?:帮我)?(?:记住[，：: ]*)?(?:以后|今后|默认).*(?:元|分).*");
  private static final Pattern NEGATED_PREFERENCE =
      Pattern.compile("不要|不用|不必|别[用记]|取消|停止|假设|如果|是否|怎么|如何|[？?]");

  static boolean explicitPreference(String question) {
    return PREFERENCE_REQUEST.matcher(question).matches()
        && !NEGATED_PREFERENCE.matcher(question).find();
  }

  static BusinessIntent fromModel(String value) {
    try {
      return valueOf(value);
    } catch (IllegalArgumentException ignored) {
      return null;
    }
  }

  static List<BusinessIntent> offlinePlan(String question, boolean hasContext) {
    var route = fallback(question, hasContext);
    if (route.label == null) return List.of(route);
    return NAMED_METRICS.entrySet().stream()
        .filter(entry -> question.contains(entry.getKey()))
        .sorted(Comparator.comparingInt(entry -> question.indexOf(entry.getKey())))
        .map(Map.Entry::getValue)
        .distinct()
        .limit(3)
        .toList();
  }

  boolean needsData() {
    return label != null || Set.of(DIFFERENCES, DETAIL, ORDINAL, INVESTIGATE).contains(this);
  }

  boolean needsDetail() {
    return Set.of(
            DETAIL,
            ORDINAL,
            INVESTIGATE,
            KNOWLEDGE,
            SHARE,
            WORKBOOK_QUERY,
            LOAN_APPLICATIONS,
            LOAN_CONTRACTS)
        .contains(this);
  }

  boolean exclusive() {
    return Set.of(
            HELP,
            PREFERENCE,
            REMEMBER,
            INVESTIGATE,
            SHARE,
            CLARIFY,
            CHAT,
            EXPORT_CHAT,
            LOAN_APPLICATIONS,
            LOAN_CONTRACTS)
        .contains(this);
  }

  String toolLabel() {
    if (label != null) return "查询" + label;
    return switch (this) {
      case MONITOR -> "读取业务系统运行监测，按演练最新版本汇总";
      case DIFFERENCES -> "读取账务核对结果";
      case DETAIL -> "定位业务来源及证据";
      case ORDINAL -> "定位上一次查询的明细";
      case INVESTIGATE -> "发起只读取证调查";
      case KNOWLEDGE -> "检索已发布的制度和经验";
      case LOAN_CONTRACTS -> "按授权机构查询贷款合同";
      case LOAN_APPLICATIONS -> "按授权机构检索企业知识库中的贷款申请";
      case WORKBOOK_QUERY -> "查询本人导入的工作表";
      case PREFERENCE -> "处理金额展示偏好";
      case REMEMBER -> "生成个人记忆";
      case RECALL -> "读取已确认的个人记忆";
      case SHARE -> "提交共享经验审核";
      default -> null;
    };
  }

  static boolean directChatExport(String q) {
    if (q.matches("(?s).*(?:不要|不用|别|不需要|取消|停止).{0,10}(?:导出|下载|保存|打包).*")) return false;
    return q.matches("(?s).*(?:导出|下载|保存|打包).*(?:聊天|对话|会话).*")
        || q.matches("(?s).*(?:聊天|对话|会话).*(?:导出|下载|保存为文件).*");
  }

  static BusinessIntent fallback(String question, boolean hasContext) {
    if (directChatExport(question)) return EXPORT_CHAT;
    if (question.matches(".*(?:工作簿|刚上传|刚导入|文件里的).*(?:多少条|多少笔|有几条|行数|记录数).*")) return WORKBOOK_QUERY;
    if (question.matches(".*(谢谢|感谢|早上好|晚上好|明白了|知道了).*")) return CHAT;
    if (question.matches(".*(能.*做什么|能.*帮.*什么|会做什么|什么功能|有哪些功能|怎么用|如何使用|介绍.*助手|你是谁|你会什么).*")
        || question.matches("(?:你好|您好|嗨)[！!。？?]*")) return HELP;
    if (explicitPreference(question)) return PREFERENCE;
    if (AssistantMemory.privateRequest(question)) return REMEMBER;
    if (AssistantMemory.sharedRequest(question)) return SHARE;
    if (question.matches(".*(?:查看|记得|记住了|有哪些|什么).*(?:我的工作习惯|个人记忆|个人经验|我的偏好).*")) return RECALL;
    if (MonitorQuestion.direct(question)) return MONITOR;
    if (ResultContext.followUp(question)) return ORDINAL;
    if (hasContext
        && (ResultContext.bareReference(question) || question.matches(".*(?:这笔|这条|那笔|那条).*")))
      return DETAIL;
    if (question.matches(".*(制度|知识库|规范|手册|指引|操作流程|政策|准入|办理材料).*")) return KNOWLEDGE;
    if (question.matches(".*(调查|查明|核查原因|查原因).*")) return INVESTIGATE;
    if (question.matches(".*(追溯|交易明细|凭证明细|查一下|看一下).*")
        && ResultContext.reference(question).isPresent()) return DETAIL;
    var named =
        NAMED_METRICS.entrySet().stream()
            .filter(e -> question.contains(e.getKey()))
            .map(Map.Entry::getValue)
            .distinct()
            .toList();
    if (!named.isEmpty()) return named.getFirst();
    if (question.matches(".*(差异|异常|一致|对齐|核对|对不上|对得上).*")) return DIFFERENCES;
    return CLARIFY;
  }
}
