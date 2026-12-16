<script setup lang="ts">
import { ref, onMounted, computed, onErrorCaptured } from "vue";
import {
  House,
  DataAnalysis,
  Connection,
  ChatDotRound,
  Files,
  Reading,
  Collection,
  Clock,
  Monitor,
  Bell,
  DocumentChecked,
  SwitchButton,
  Refresh,
  Operation,
  Search,
  User,
} from "@element-plus/icons-vue";
import { useWorkspace } from "./common/store";
import { label, notifyError } from "./common/format";
import Login from "./modules/auth/Login.vue";
import Overview from "./modules/overview/Overview.vue";
import Reconcile from "./modules/reconciliation/Reconcile.vue";
import MonitorView from "./modules/monitor/Monitor.vue";
import DataView from "./modules/query/DataView.vue";
import Assistant from "./modules/assistant/Assistant.vue";
import Knowledge from "./modules/knowledge/Knowledge.vue";
import Personal from "./modules/personal/Personal.vue";
import FilesView from "./modules/files/FilesView.vue";
import WorkbookReview from "./modules/files/WorkbookReview.vue";
import Admin from "./modules/admin/Admin.vue";
import Sim from "./modules/simulation/Sim.vue";
const store = useWorkspace(),
  ready = ref(false),
  version = ref(0);
onErrorCaptured((e) => {
  notifyError(e);
  return false;
});
const pages = [
  ["overview", "业务总览", House, Overview],
  ["assistant", "智能助手", ChatDotRound, Assistant],
  ["monitor", "运行监测", Monitor, MonitorView],
  ["recon", "账务核对", DocumentChecked, Reconcile],
  ["query", "数据追溯", Connection, DataView],
  ["analysis", "指标分析", DataAnalysis, DataView],
  ["investigate", "异常调查", Search, Reconcile],
  ["knowledge", "企业知识", Reading, Knowledge],
  ["memory", "记忆与经验", Collection, Knowledge],
  ["reports", "报告中心", Files, Personal],
  ["tasks", "个人任务", Clock, Personal],
  ["files", "文件分析", Files, FilesView],
  ["sim", "模拟演练", Operation, Sim],
  ["catalog", "数据目录", Collection, Admin],
  ["workbook-review", "表格识别复核", DocumentChecked, WorkbookReview],
  ["permissions", "权限管理", User, Admin],
  ["audit", "安全审计", DocumentChecked, Admin],
  ["notices", "消息中心", Bell, Personal],
] as const;
const visible = computed(() =>
  pages.filter(([code]) => {
    if (code === "notices" || code === "assistant") return true;
    if (code === "memory") return true;
    if (code === "workbook-review") return store.who === "DATA";
    if (store.canRead)
      return (
        !["audit", "sim", "permissions", "catalog"].includes(code) &&
        (store.detail ||
          !["investigate", "query", "files", "monitor", "knowledge"].includes(
            code,
          ))
      );
    return (
      {
        SIM: ["sim"],
        EXAM: ["sim"],
        KB: ["knowledge", "files"],
        "KB-REVIEW": ["knowledge", "memory"],
        SOURCE: ["monitor"],
        OPS: ["monitor"],
        DATA: ["catalog"],
        REVIEW: ["catalog"],
        AUDIT: ["audit", "permissions"],
        AUTH: ["permissions"],
      } as Record<string, string[]>
    )[store.who]?.includes(code);
  }),
);
const current = computed(
  () => visible.value.find((x) => x[0] === store.page) || visible.value[0],
);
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
  await store.refresh();
  version.value++;
}
</script>
<template>
  <Login v-if="ready && !store.session" />
  <div v-else-if="ready && store.session && current" class="shell">
    <aside>
      <div class="brand"><b class="mark"></b>LedgerPilot</div>
      <div class="workspace">SIM <span>模拟账务环境</span></div>
      <nav>
        <template v-for="[code, title, icon] in visible" :key="code">
          <small
            v-if="
              code === 'overview' || code === 'monitor' || code === 'knowledge'
            "
            >{{
              code === "overview"
                ? "工作台"
                : code === "monitor"
                  ? "账务运营"
                  : "知识与协作"
            }}</small
          >
          <button
            :class="{ active: store.page === code }"
            @click="store.page = code"
          >
            <component :is="icon" />{{ title }}
          </button>
        </template>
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
          >LedgerPilot <em>/</em> <strong>{{ current[1] }}</strong></span
        >
        <div class="row">
          <select
            v-if="current[0] !== 'assistant' && store.runs.length"
            v-model="store.selected"
            aria-label="选择快照"
          >
            <option v-for="r in store.runs" :key="r.id" :value="r.id">
              {{ r.day }} · v{{ r.revision }} · {{ r.id.slice(0, 6) }} ·
              {{ label(r.verdict) }}
            </option>
          </select>
          <button title="刷新" @click="refresh"><Refresh /></button>
          <button title="消息" @click="store.page = 'notices'"><Bell /></button>
        </div>
      </header>
      <div class="page">
        <div class="heading">
          <h1>{{ current[1] }}</h1>
          <span v-if="current[0] !== 'assistant' && store.run" class="muted"
            >{{ label(store.session.org) }} / 快照
            {{ store.selected.slice(0, 8) }}</span
          >
        </div>
        <component :is="current[3]" :key="store.page + '-' + version" />
      </div>
    </main>
  </div>
</template>
