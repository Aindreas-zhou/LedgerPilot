export type Worksheet = {
  number: number;
  name: string;
  kind: string;
  state: string;
  count: number;
  skipped: number;
  headerRow: number;
  headerLines: number;
  columns: { name: string; key: string }[];
  metadata: Record<string, string>;
  issues: { row: number; severity: string; message: string }[];
};

export type Preview = {
  id: string;
  title: string;
  sheet?: number | null;
  sheets?: Worksheet[];
  columns: string[];
  count: number;
  sample: string[][];
  sourceRows?: number[];
};

export const worksheetKinds: Record<string, string> = {
  TABLE: "业务数据",
  DICTIONARY: "字段字典",
  DESCRIPTION: "说明",
  REFERENCE: "规则与参考",
  UNKNOWN: "结构待识别",
  HIDDEN: "隐藏页",
  EMPTY: "空页",
};

export const worksheetStates: Record<string, string> = {
  READY: "可用",
  PARTIAL: "部分可用",
  NEEDS_REVIEW: "待管理员确认",
  EMPTY: "无内容",
  SKIPPED: "已跳过",
};
