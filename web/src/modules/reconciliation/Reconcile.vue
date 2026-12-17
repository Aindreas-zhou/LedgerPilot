<script setup lang="ts">
import IncidentDetail from "../monitor/IncidentDetail.vue";
import { computed, ref, watch, onUnmounted, onMounted } from "vue";
import { api, download } from "../../common/http";
import { label, amount, time } from "../../common/format";
import { useWorkspace } from "../../common/store";
import Badge from "../../common/Badge.vue";
const store = useWorkspace(),
  issues = ref<any[]>([]),
  focus = ref<any>(),
  task = ref<any>(),
  tasks = ref<any[]>([]),
  steps = ref<string[]>([]);
const question = ref("请核查这项差异的来源、可能原因和建议处理方向。"),
  busy = ref(false);
const monitored = ref<any[]>([]),
  picked = ref("");
const automatic = computed(
  () =>
    monitored.value.find((i) => i.id === picked.value) || monitored.value[0],
);
let timer: number;
async function readMonitor() {
  const run = store.run;
  if (!run?.dual || !store.detail) return;
  const detail = await api(
    "monitor/business/" + run.scopeId + "/" + run.revision,
  );
  if (run.id === store.selected) monitored.value = detail.incidents;
}
let stream: EventSource | undefined;
watch(
  () => store.selected,
  async (id) => {
    stream?.close();
    task.value = null;
    monitored.value = [];
    picked.value = "";
    if (store.page === "investigate") void readMonitor();
    issues.value = [];
    focus.value = null;
    if (!id || !store.detail) return;
    const rows = await api("differences?runId=" + id);
    if (store.selected === id) {
      issues.value = rows;
      focus.value = rows[0];
    }
  },
  { immediate: true },
);
async function loadTasks() {
  if (store.detail) tasks.value = await api("agent/tasks");
}
async function openTask(id: string) {
  stream?.close();
  task.value = await api("agent/tasks/" + id);
  steps.value = [];
  if (!["CREATED", "RUNNING"].includes(task.value.state)) return;
  stream = new EventSource("/api/v1/agent/tasks/" + id + "/events");
  stream.addEventListener("tool.completed", (e) => {
    steps.value.push(JSON.parse((e as MessageEvent).data).tool);
  });
  for (const state of ["partial", "completed", "cancelled", "failed"]) {
    stream.addEventListener("task." + state, async () => {
      stream?.close();
      await openTask(id);
      await loadTasks();
    });
  }
}
async function investigate() {
  const f = focus.value;
  busy.value = true;
  try {
    const target = [f.rule, f.code, f.org, f.key].join("|");
    const intent = await api("investigation-intents", {
      runId: store.selected,
      target,
      question: question.value,
    });
    const task = await api("investigations", intent);
    await openTask(task.id);
    await loadTasks();
  } finally {
    busy.value = false;
  }
}
onMounted(async () => {
  await loadTasks();
  timer = window.setInterval(() => {
    if (
      store.page === "investigate" &&
      monitored.value.some((i) => ["QUEUED", "RUNNING"].includes(i.state))
    )
      void readMonitor();
  }, 5000);
  if (store.activeTask) {
    const id = store.activeTask;
    store.activeTask = "";
    await openTask(id);
  }
});
onUnmounted(() => {
  clearInterval(timer);
  stream?.close();
});
</script>
<template>
  <div class="stack" v-if="store.run">
    <section class="card stack">
      <div class="between">
        <div class="row">
          <h2>P-ALL · {{ store.run.day }}</h2>
          <Badge :value="store.run.verdict" /><Badge :value="store.run.state" />
        </div>
        <button
          @click="
            download(store.selected, store.detail ? 'DIFF' : 'SUMMARY', 'XLSX')
          "
        >
          导出 Excel
        </button>
      </div>
      <p class="muted">
        <span v-if="store.run.dual"
          >核心 + 贷款 → 总账　·　放款 {{ amount(store.run.DISBURSE) }} 元　还本
          {{ amount(store.run.REPAY) }} 元　付息
          {{ amount(store.run.INTEREST) }} 元<br
        /></span>
        发布时间 {{ time(store.run.publishedAt) }}　·　受影响
        {{ store.run.affectedCount }} 笔　·　涉及本金
        {{ amount(store.run.affectedFen) }} 元
      </p>
      <div class="grid">
        <div
          v-for="(layer, n) in store.run.layers"
          :key="layer.layer"
          class="inset"
        >
          <div class="between">
            <strong
              >{{ layer.layer }} ·
              {{ ["业务接收", "会计分录", "总账凭证", "来源归属"][n] }}</strong
            ><Badge :value="layer.status" />
          </div>
          <small
            >通过 {{ layer.passed }} · 差异 {{ layer.difference }} · 待确认
            {{ layer.unresolved }}</small
          >
        </div>
      </div>
      <div class="inset" v-if="Object.keys(store.run.comparison || {}).length">
        <strong>复对变化</strong>
        <p v-for="(value, key) in store.run.comparison" :key="key">
          {{ key }}　{{ label(value) }}
        </p>
      </div>
    </section>
    <div class="split" v-if="store.page === 'investigate' && automatic">
      <div class="card stack">
        <h2>已自动发起的异常分析</h2>
        <button
          v-for="i in monitored"
          :key="i.id"
          :class="{ primary: automatic.id === i.id }"
          @click="picked = i.id"
        >
          {{ i.evidence.phase === "DAY" ? "日间" : "日终" }} ·
          {{ i.evidence.system }} · {{ i.evidence.fault.name }} ·
          {{ i.evidence.fault.key }}
        </button>
      </div>
      <IncidentDetail
        :key="automatic.id"
        :item="automatic"
        :scope="store.run.scopeId"
        :rev="store.run.revision"
      />
    </div>
    <div class="split" v-if="store.detail && issues.length">
      <section class="card">
        <h2 class="tabletitle">核对差异</h2>
        <div class="scroll">
          <table>
            <thead>
              <tr>
                <th>规则</th>
                <th>差异类别</th>
                <th>定位键</th>
                <th>机构</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="f in issues"
                :class="{ chosen: focus === f }"
                :key="f.rule + f.code + f.key"
              >
                <td>{{ f.rule }}</td>
                <td>{{ label(f.code) }}</td>
                <td>{{ f.key }}</td>
                <td>{{ f.org }}</td>
                <td><button class="link" @click="focus = f">查看</button></td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
      <section class="card stack" v-if="focus">
        <h2>{{ label(focus.code) }}</h2>
        <div class="inset">
          预期　{{ focus.expected }}<br />实际　{{ focus.actual }}<br />依据　{{
            focus.evidence.join("、") || "缺少独立记录"
          }}
        </div>
        <textarea
          v-model="question"
          :maxlength="store.run.dual ? 500 : 2000"
        /><button
          class="primary"
          :disabled="busy || !question.trim()"
          @click="investigate"
        >
          {{ store.run.dual ? "补充调查" : "确认发起调查" }}
        </button>
        <small>仅查询当前快照和授权证据，无法执行上游操作。</small>
      </section>
    </div>
    <section v-else class="card empty">
      {{
        store.detail
          ? "当前授权范围内没有需关注的核对项。"
          : "当前身份仅可查看汇总。"
      }}
    </section>
    <section class="card stack" v-if="task">
      <div class="between">
        <h2>调查记录 · {{ task.id.slice(0, 8) }}</h2>
        <Badge :value="task.state" />
      </div>
      <p>{{ task.question }} · 来源快照 {{ task.run_id.slice(0, 8) }}</p>
      <p v-if="task.run_id !== store.selected" class="inset">
        这份调查使用历史快照，未随当前选择改变。
      </p>
      <details v-if="task.result && task.steps?.length">
        <summary>查看取证步骤（只读）</summary>
        <div v-for="step in task.steps" :key="step.seq" class="list-row">
          <small>{{ time(step.created_at) }}</small
          ><span>{{ step.tool }}</span
          ><span>{{ step.reference || "没有独立依据" }}</span>
        </div>
      </details>
      <div class="row" v-if="!task.result && task.state !== 'CANCELLED'">
        <span v-for="s in steps" :key="s" class="step">{{ s }}</span
        ><button @click="api('agent/tasks/' + task.id + '/cancel', {})">
          取消调查
        </button>
      </div>
      <template v-if="task.result?.analysis"
        ><div class="inset">
          {{ label(task.result.fact.code) }} · {{ task.result.fact.key
          }}<br />{{ task.result.analysis.suggested }}<br />{{
            task.result.analysis.limits.join(" ")
          }}
        </div>
        <div class="row">
          <span
            class="step"
            v-for="e in task.result.analysis.evidence"
            :key="e"
            >{{ e }}</span
          >
        </div>
        <small
          >根因判定　{{ task.result.analysis.grade }}　·　{{
            task.result.analysis.model
          }}</small
        ></template
      >
      <p v-else>{{ task.result?.message }}</p>
    </section>
    <section class="card" v-if="store.detail">
      <h2>我的调查记录</h2>
      <div class="list-row" v-for="t in tasks" :key="t.id">
        <Badge :value="t.state" /><span class="grow">{{ t.question }}</span
        ><small>{{ time(t.created_at) }}</small
        ><button @click="openTask(t.id)">查看</button>
      </div>
      <div v-if="!tasks.length" class="empty">尚无个人补充调查记录</div>
    </section>
  </div>
  <div v-else class="card empty">等待数据就绪</div>
</template>
