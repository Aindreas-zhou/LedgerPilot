export const amount = (fen: unknown) =>
  fen == null
    ? "—"
    : (Number(fen) / 100).toLocaleString("zh-CN", {
        minimumFractionDigits: 2,
        maximumFractionDigits: 2,
      });
export const time = (v: string) =>
  v
    ? new Date(v).toLocaleString("zh-CN", {
        timeZone: "Asia/Shanghai",
        hour12: false,
      })
    : "—";
export const labels: Record<string, string> = {
  NOT_APPLICABLE: "无适用断言",
  PUBLISHED: "已发布",
  HISTORICAL: "历史版本",
  ACTIVE: "运行中",
  PAUSED: "已暂停",
  FINISHED: "已完成",
  CANCELLED: "已取消",
  PENDING: "待确认",
  DIFFERENCE: "存在差异",
  PASS: "核对一致",
  UNVERIFIABLE: "无法验证",
  BLOCKED_INPUT: "载体异常",
  WAITING_DATA: "等待交付",
  WAITING_DEPENDENCY: "依赖未齐",
  COMPLETED: "已完成",
  PARTIAL: "部分结论",
  REJECTED: "未通过",
  FAILED: "失败",
  RUNNING: "执行中",
  MISSING_RECEIVE: "接口遗漏",
  DUP_RECEIVE: "重复接收",
  UNBALANCED: "借贷不平",
  INTERBRANCH: "往来错配",
  ACCOUNT: "科目不符",
  DIRECTION: "方向错误",
  GL_AMOUNT: "汇总金额差异",
  REF_MISSING: "来源缺失",
  REF_DUP: "重复引用",
  REF_AMOUNT: "分摊不一致",
  REF_TARGET: "引用目标错误",
  POST_OVERDUE: "过账超期",
  REFUND_MISSING: "手续费未退",
  REVERSAL_DUP: "重复冲正",
  NO_ANCHOR: "无独立依据",
  AMOUNT: "金额不符",
  DISBURSE: "贷款放款",
  REPAY: "贷款还本",
  INTEREST: "贷款付息",
  REVERSAL: "全额冲正",
  REFUND: "手续费退回",
  GL_RECEIPT_MISSING: "总账接收遗漏",
  ORPHAN_LEG: "分录缺少总账回执",
  GL_BUCKET_MISSING: "总账缺少汇总项",
  POST_FAILED: "总账过账失败",
  TRANSFER: "本金转账",
  CHARGE: "手续费",
  SUCCESS: "成功",
  SZ: "深圳分行",
  GZ: "广州分行",
  ALL: "授权全行",
  NONE: "管理空间",
  SUPERSEDED: "已替代",
  CREATED: "已创建",
  CLEARED: "已消除",
  PERSISTING: "持续存在",
  INCOMPARABLE: "不可比较",
  NEW: "新发现",
  REVOKED: "已撤回",
  ONLY_LEFT: "仅左侧",
  ONLY_RIGHT: "仅右侧",
  DIFFERENT: "值不同",
  DUPLICATE: "重复键",
  OBSERVED: "已连接",
  UNKNOWN: "状态未知",
};
export const label = (v: string) => labels[v] || v || "—";
export const names: Record<string, string> = {
  principal: "转出本金",
  incoming: "转入本金",
  fee: "净手续费",
  affectedFen: "涉及本金",
};
export function notifyError(error: unknown) {
  console.warn(error instanceof Error ? error.message : "请求失败");
}
