<script setup lang="ts">
import { ref, onMounted, computed, onErrorCaptured } from "vue";
import {
  ChatDotRound,
  Files,
  Reading,
  Collection,
  Monitor,
  Bell,
  DocumentChecked,
  SwitchButton,
  Refresh,
  Operation,
  User,
  ArrowLeft,
} from "@element-plus/icons-vue";
import { useWorkspace } from "./common/store";
import { label, notifyError } from "./common/format";
import Login from "./modules/auth/Login.vue";
import Reconcile from "./modules/reconciliation/Reconcile.vue";
import MonitorView from "./modules/monitor/Monitor.vue";
import Assistant from "./modules/assistant/Assistant.vue";
import Knowledge from "./modules/knowledge/Knowledge.vue";
import Memory from "./modules/memory/Memory.vue";
import FilesView from "./modules/files/FilesView.vue";
import WorkbookReview from "./modules/files/WorkbookReview.vue";
import Admin from "./modules/admin/Admin.vue";
import Sim from "./modules/simulation/Sim.vue";
import Notices from "./modules/personal/Personal.vue";

const store = useWorkspace(),
  ready = ref(false),
  version = ref(0);
onErrorCaptured((e) => {
  notifyError(e);
  return false;
});

// Keep business navigation separate from role-specific administration and linked evidence.
const mainPages = computed(
  () =>
    [
      ["assistant", "AI 智能问答", ChatDotRound, Assistant, true],
      ["monitor", "业务系统运行监测", Monitor, MonitorView, store.canMonitor],
      [
        "knowledge",
        "企业知识库",
        Reading,
        Knowledge,
        store.detail || ["KB", "KB-REVIEW"].includes(store.who),
      ],
      ["memory", "长期记忆与经验学习", Collection, Memory, true],
    ] as const,
);
const tools = [
  ["sim", "模拟演练", Operation, Sim, ["SIM", "EXAM"]],
  ["files", "知识文件导入", Files, FilesView, ["KB"]],
  ["catalog", "数据目录", Collection, Admin, ["DATA", "REVIEW"]],
  [
    "workbook-review",
    "表格识别复核",
    DocumentChecked,
    WorkbookReview,
    ["DATA"],
  ],
  ["permissions", "权限管理", User, Admin, ["AUTH", "AUDIT"]],
  ["audit", "安全审计", DocumentChecked, Admin, ["AUDIT"]],
] as const;
const visible = computed(() => [
  ...mainPages.value.filter((p) => p[4]),
  ...tools.filter((p) => (p[4] as readonly string[]).includes(store.who)),
]);
const linked = [
  ["investigate", "调查进度与证据", Reconcile, "assistant"],
  ["recon", "同版账务核对", Reconcile, "monitor"],
  ["files", "工作表来源", FilesView, "assistant"],
] as const;
const current = computed(() => {
  if (store.page === "notices")
    return { title: "消息中心", view: Notices, parent: "" };
  const detail = store.detail && linked.find((p) => p[0] === store.page);
  if (detail) return { title: detail[1], view: detail[2], parent: detail[3] };
  const page =
    visible.value.find((p) => p[0] === store.page) || visible.value[0];
  return { title: page[1], view: page[3], parent: "" };
});
onMounted(async () => {
  window.addEventListener("expired", store.clear);
  try {
    await store.login();
  } catch {
    store.clear();
  } finally {
    ready.value = true;
  }
});
async function refresh() {
  if (["recon", "investigate"].includes(store.page)) await store.refresh();
  version.value++;
}
</script>
<template>
  <Login v-if="ready && !store.session" />
  <div v-else-if="ready && store.session" class="shell">
    <aside>
      <div class="brand"><b class="mark"></b>LedgerPilot</div>
      <div class="workspace">SIM <span>模拟业务环境</span></div>
      <nav aria-label="工作台">
        <button
          v-for="[code, title, icon] in visible"
          :key="code"
          :class="{ active: (current.parent || store.page) === code }"
          @click="store.page = code"
        >
          <component :is="icon" />{{ title }}
        </button>
      </nav>
      <div class="profile">
        <b>{{ store.who[0] }}</b
        ><span
          >{{ store.session.user
          }}<small>{{ label(store.session.org) }}</small></span
        >
        <button title="退出登录" @click="store.logout"><SwitchButton /></button>
      </div>
    </aside>
    <main>
      <header>
        <span
          >LedgerPilot <em>/</em> <strong>{{ current.title }}</strong></span
        >
        <div class="row">
          <button title="刷新" @click="refresh"><Refresh /></button>
          <button title="消息" @click="store.page = 'notices'"><Bell /></button>
        </div>
      </header>
      <div class="page">
        <div class="heading">
          <h1>{{ current.title }}</h1>
          <button
            v-if="current.parent"
            class="link"
            @click="store.page = current.parent"
          >
            <ArrowLeft />返回{{
              current.parent === "monitor" ? "运行监测" : "智能问答"
            }}
          </button>
        </div>
        <component :is="current.view" :key="store.page + '-' + version" />
      </div>
    </main>
  </div>
</template>
