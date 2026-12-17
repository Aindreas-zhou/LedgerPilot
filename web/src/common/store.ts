import { defineStore } from "pinia";
import { computed, ref } from "vue";
import { api, token } from "./http";
import { useAssistantSession } from "../modules/assistant/session";
export type Run = {
  id: string;
  scopeId: string;
  day: string;
  revision: number;
  verdict: string;
  count: number;
  state: string;
  affectedCount: number;
  affectedFen: string;
  dual?: boolean;
  DISBURSE?: string;
  REPAY?: string;
  INTEREST?: string;
  principal: string;
  fee: string;
  incoming: string;
  layers: {
    layer: string;
    status: string;
    passed: number;
    difference: number;
    unresolved: number;
  }[];
  comparison?: Record<string, string>;
  publishedAt: string;
};
type Session = { user: string; org: string; csrf: string };
export const useWorkspace = defineStore("workspace", () => {
  const session = ref<Session>();
  const monitorTarget = ref<{
    day: string;
    scope?: string;
    phase?: string;
    system?: string;
  }>();
  const page = ref("assistant"),
    activeTask = ref("");
  const runs = ref<Run[]>([]);
  const activeWorkbook = ref<{ assetId: string; sheetNo: number }>();
  const selected = ref("");
  const run = computed(() => runs.value.find((x) => x.id === selected.value));
  const who = computed(() => session.value?.user.replace(/^U-/, "") || "");
  const canRead = computed(() =>
    ["SZ", "GZ", "HQ-INV", "HQ-SUM"].includes(who.value),
  );
  const detail = computed(() => canRead.value && who.value !== "HQ-SUM");
  const canMonitor = computed(
    () => detail.value || ["OPS", "SOURCE"].includes(who.value),
  );
  function clear() {
    monitorTarget.value = undefined;
    useAssistantSession().reset();
    session.value = undefined;
    selected.value = "";
    activeTask.value = "";
    activeWorkbook.value = undefined;
    runs.value = [];
    token("");
  }
  async function refresh() {
    if (!canRead.value) return;
    const rows = await api<Run[]>("reconciliation/runs");
    runs.value = rows;
    if (!rows.some((x) => x.id === selected.value))
      selected.value = rows[0]?.id || "";
  }
  async function login(credentials?: unknown) {
    const user = await api<Session>("session", credentials);
    session.value = user;
    token(user.csrf);
    page.value = canRead.value
      ? "assistant"
      : (
          {
            SIM: "sim",
            EXAM: "sim",
            AUDIT: "audit",
            SOURCE: "monitor",
            OPS: "monitor",
            KB: "knowledge",
            "KB-REVIEW": "knowledge",
            DATA: "catalog",
            REVIEW: "catalog",
            AUTH: "permissions",
          } as Record<string, string>
        )[who.value] || "notices";
  }
  async function logout() {
    await api("session", undefined, "DELETE");
    clear();
  }
  return {
    session,
    who,
    page,
    activeTask,
    canMonitor,
    monitorTarget,
    activeWorkbook,
    runs,
    run,
    selected,
    canRead,
    detail,
    login,
    logout,
    refresh,
    clear,
  };
});
