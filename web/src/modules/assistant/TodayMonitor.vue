<script setup lang="ts">
import { ref, computed, onMounted } from "vue";
import { ArrowRight, Refresh, Monitor } from "@element-plus/icons-vue";
import { api } from "../../common/http";
import { label } from "../../common/format";
import { useWorkspace } from "../../common/store";

type Status = {
  system: string;
  frames: number;
  daytime: number;
  closing: number;
  scope?: string;
  phase?: string;
};
type Summary = { day: string; org: string; scopes: number; systems: Status[] };
const store = useWorkspace();
const emit = defineEmits<{ ask: [question: string] }>();
const summary = ref<Summary>();
const loading = ref(false);
type Exercise = { id: string; version: number; alerts: number };
const showing = ref(false);
const exercises = ref<Exercise[]>();
async function toggleDetails() {
  if (!summary.value) return;
  if (!count.value) {
    details();
    return;
  }
  showing.value = !showing.value;
  if (!showing.value || exercises.value) return;
  const source = summary.value;
  try {
    const list = await api<Exercise[]>("monitor/business?day=" + source.day);
    if (summary.value === source)
      exercises.value = list.filter((s) => s.alerts > 0);
  } catch {
    showing.value = false;
  }
}
const systems = { CORE: "核心系统", LOAN: "贷款系统", GL: "总账系统" };
const rows = computed(() =>
  Object.entries(systems).map(([code, name]) => {
    const data = summary.value?.systems.find((s) => s.system === code);
    const total = data ? data.daytime + data.closing : 0;
    const expected =
      (summary.value?.scopes || 0) * (summary.value?.org === "ALL" ? 4 : 2);
    const partial = !!data && data.frames < expected;
    const state = !data
      ? "暂无观测"
      : total
        ? total + " 条异常"
        : partial
          ? "观测不全"
          : "未发现异常";
    return { code, name, data, total, partial, state };
  }),
);
const count = computed(() => rows.value.reduce((n, r) => n + r.total, 0));
async function load() {
  if (loading.value) return;
  loading.value = true;
  showing.value = false;
  exercises.value = undefined;
  try {
    summary.value = await api<Summary>("monitor/business/today");
  } catch {
    summary.value = undefined;
  } finally {
    loading.value = false;
  }
}
function details(row?: Partial<Status>) {
  if (!summary.value) return;
  store.monitorTarget = {
    day: summary.value.day,
    scope: row?.scope,
    phase: row?.phase,
    system: row?.scope ? row.system : undefined,
  };
  store.page = "monitor";
}
onMounted(load);
</script>
<template>
  <section class="today" aria-label="今日业务运行情况">
    <div class="between">
      <strong><Monitor class="icon" />今日业务运行情况</strong>
      <button
        class="link"
        title="刷新运行摘要"
        aria-label="刷新运行摘要"
        :disabled="loading"
        @click="load"
      >
        <Refresh />
      </button>
    </div>
    <p v-if="loading" role="status">正在读取今日监测…</p>
    <p v-else-if="!summary">暂时无法获取监测数据，请刷新重试。</p>
    <template v-else>
      <small
        >{{ summary.day }} · {{ label(summary.org)
        }}<template v-if="summary.scopes">
          · {{ summary.scopes }} 次演练的最新版本</template
        ></small
      >
      <p v-if="!summary.scopes" class="no-data">
        今天暂无监测数据，暂时无法判断系统运行情况。
      </p>
      <div v-else class="system-list">
        <div v-for="r in rows" :key="r.code" class="system-row">
          <span>{{ r.name }}</span>
          <small v-if="r.data"
            >日间 {{ r.data.daytime }} · 日终 {{ r.data.closing }}
            {{ r.partial ? " · 观测不全" : "" }}</small
          >
          <button
            v-if="r.total"
            class="link alert"
            :aria-label="'查看' + r.name + '异常详情'"
            @click="details(r.data)"
          >
            {{ r.state }}<ArrowRight />
          </button>
          <span v-else :class="{ ok: r.data && !r.partial }" class="status">{{
            r.state
          }}</span>
        </div>
      </div>
      <div class="row actions">
        <button
          v-if="count && store.who !== 'SOURCE'"
          class="primary"
          @click="
            emit('ask', summary.day + ' 业务系统有哪些异常？请分析原因。')
          "
        >
          分析今日异常（{{ count }}）
        </button>
        <button @click="toggleDetails" :aria-expanded="showing">
          {{ showing ? "收起异常详情" : count ? "查看异常详情" : "查看运行监测"
          }}<ArrowRight />
        </button>
      </div>
      <div v-if="showing" class="system-list">
        <p v-if="!exercises" role="status">正在读取异常演练…</p>
        <template v-else>
          <small v-if="exercises.reduce((n, e) => n + e.alerts, 0) !== count"
            >当前列表与摘要不一致，请刷新摘要。列表最多显示最近 100
            次演练。</small
          >
          <div v-for="item in exercises" :key="item.id" class="system-row">
            <span>演练 {{ item.id.slice(0, 8) }}</span>
            <small>v{{ item.version }}</small>
            <button class="link alert" @click="details({ scope: item.id })">
              {{ item.alerts }} 条异常<ArrowRight />
            </button>
          </div>
        </template>
      </div>
    </template>
  </section>
</template>
<style scoped>
.today {
  background: #f4faf9;
  border: 1px solid #cee4e0;
  border-radius: 12px;
  padding: 12px 18px 17px;
}
strong {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 16px;
}
.icon,
.ok {
  color: #087267;
}
.system-list {
  margin: 12px 0 0;
}
.system-row {
  min-height: 44px;
  display: grid;
  grid-template-columns: 1fr auto auto;
  gap: 18px;
  align-items: center;
  border-top: 1px solid #dcece9;
}
.system-row .alert {
  color: #a44228;
  font-weight: 600;
}
.status,
.alert {
  min-width: 96px;
  text-align: right;
  justify-content: flex-end;
  font-size: 13px;
}
.actions,
.no-data {
  margin-top: 14px;
}
@media (max-width: 1050px) {
  .system-row {
    grid-template-columns: 1fr auto;
    gap: 2px;
    padding: 6px 0;
  }
  .system-row small {
    grid-column: 1;
    grid-row: 2;
  }
  .status,
  .alert {
    grid-column: 2;
    grid-row: 1/3;
  }
}
</style>
