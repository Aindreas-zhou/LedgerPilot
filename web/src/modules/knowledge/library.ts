export type DocumentRow = {
  id: string;
  title: string;
  scope: string;
  rev: number;
  updatedAt: string;
  state: string;
  owner: string;
  kind: string;
  body: {
    content: string;
    validFrom: string;
    validTo?: string;
    attachmentId?: string;
    review?: string;
    indexState?: string;
    workbookState?: string;
    locator?: string;
    excerpt?: string;
  };
};
export type Citation = {
  ref: string;
  locator?: string;
  excerpt?: string;
  title: string;
};
export type DocumentAnswer = {
  answer: string;
  knowledgeEvidence?: Citation[];
  rag: { status: string; model?: string };
};
export const stateNames: Record<string, string> = {
  PUBLISHED: "已发布",
  PENDING: "待审核",
  REJECTED: "已驳回",
  REVOKED: "已撤销",
};
export const scopeNames: Record<string, string> = {
  ALL: "全行共享",
  SZ: "深圳分行",
  GZ: "广州分行",
};
export const indexNames: Record<string, string> = {
  READY: "索引可用",
  QUEUED: "等待索引",
  RUNNING: "建立索引中",
  FAILED: "索引待重试",
};
export const today = () =>
  new Intl.DateTimeFormat("sv-SE", { timeZone: "Asia/Shanghai" }).format(
    new Date(),
  );
export function formatOf(d: DocumentRow) {
  if (d.kind === "EXPERIENCE") return "经验";
  return /\.(xlsx|csv|docx|pdf)$/i.exec(d.title)?.[1].toUpperCase() || "文本";
}
export const displayTitle = (d: DocumentRow) =>
  d.title.replace(/\.(xlsx|csv|docx|pdf)$/i, "");
export const isSheet = (d: DocumentRow) =>
  ["CSV", "XLSX"].includes(formatOf(d)) || !!d.body.workbookState;
export const heading = (s: string) =>
  /^(#{1,5}\s|[一二三四五六七八九十百]+、|第[一二三四五六七八九十百0-9]+[章节篇]|[0-9]+[.、]\s)/.test(
    s.trim(),
  ) && s.length <= 90;
export function snippet(d: DocumentRow) {
  const lines = (d.body.excerpt || d.body.content)
    .split(/\r?\n/)
    .map((s) => s.trim())
    .filter(Boolean);
  return (
    lines.find((s) => !heading(s) && s.length > 25 && !s.startsWith("（")) ||
    lines[0] ||
    ""
  ).slice(0, 105);
}
export function matchingLine(
  lines: string[],
  excerpt?: string,
  locator?: string,
) {
  const pos = Number(/第\s*(\d+)\s*段/.exec(locator || "")?.[1]) - 1;
  const fragment = excerpt
    ?.split("\n")
    .map((s) => s.trim())
    .find((s) => s.length > 5);
  if (fragment) {
    const needle = fragment.replace(/\s+/g, "").slice(0, 48);
    const matches = lines
      .map((line, n) => (line.replace(/\s+/g, "").includes(needle) ? n : -1))
      .filter((n) => n >= 0);
    if (matches.length) return matches.includes(pos) ? pos : matches[0];
  }
  return pos >= 0 && pos < lines.length ? pos : -1;
}
