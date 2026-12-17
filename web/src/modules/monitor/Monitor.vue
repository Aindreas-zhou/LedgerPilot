<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from "vue";
import { api } from "../../common/http";
import { amount, label, time } from "../../common/format";
import { useWorkspace } from "../../common/store";
import IncidentDetail from "./IncidentDetail.vue";
const store = useWorkspace();
const systems: Record<string, string> = {
  CORE: "核心系统",
  LOAN: "贷款系统",
  GL: "总账系统",
};
const target = store.monitorTarget;
store.monitorTarget = undefined;
const day = ref(target?.day || ""),
  scope = ref(""),
  rev = ref(1),
  org = ref(""),
  system = ref(""),
  focus = ref(""),
  phase = ref("DAY");
const options = ref<any[]>([]),
  snapshot = ref<any>(),
  health = ref<any>(),
  packets = ref<any[]>([]);
const current = computed(() => options.value.find((s) => s.id === scope.value));
const phases = computed(() =>
  snapshot.value?.frames.some((f: any) => f.phase === "DAY")
    ? ["DAY", "END"]
    : ["END"],
);
const inOrg = (o: string) => !org.value || org.value === o;
const frames = computed<any[]>(
  () =>
    snapshot.value?.frames.filter(
      (f: any) => f.phase === phase.value && inOrg(f.org),
    ) || [],
);
const issues = computed<any[]>(
  () =>
    snapshot.value?.incidents.filter((i: any) => inOrg(i.evidence.org)) || [],
);
const visible = computed(() =>
  issues.value.filter(
    (i) =>
      i.evidence.phase === phase.value &&
      (!system.value || system.value === i.evidence.system),
  ),
);
const active = computed(
  () => visible.value.find((i) => i.id === focus.value) || visible.value[0],
);
const blocked = computed(
  () => phase.value === "END" && !snapshot.value?.run && store.detail,
);
const count = (p: string, s?: string) =>
  issues.value.filter(
    (i) => i.evidence.phase === p && (!s || i.evidence.system === s),
  ).length;
let timer: number,
  seq = 0;
async function refresh(reset = false, initial = false) {
  const stamp = ++seq;
  const [list, signals] = await Promise.all([
    api("monitor/business" + (day.value ? "?day=" + day.value : "")),
    api("monitor/signals"),
  ]);
  if (stamp !== seq) return;
  options.value = list;
  health.value = signals.health;
  if (reset || !current.value) {
    const linked =
      initial && target && list.find((item: any) => item.id === target.scope);
    const selected = linked || list[0];
    scope.value = selected?.id || "";
    rev.value = selected?.version || 1;
    phase.value = rev.value > 1 ? "END" : "DAY";
    focus.value = system.value = "";
    if (linked && target) {
      phase.value = target.phase || phase.value;
      system.value = target.system || "";
    }
    snapshot.value = undefined;
  }
  if (scope.value) await detail(initial && !!target?.scope);
}
async function detail(landing = false) {
  const stamp = ++seq;
  const [d, p] = await Promise.all([
    api("monitor/business/" + scope.value + "/" + rev.value),
    store.detail || store.who === "OPS"
      ? api("deliveries?scopeId=" + scope.value)
      : Promise.resolve([]),
  ]);
  if (stamp !== seq) return;
  snapshot.value = d;
  if (landing) {
    const matching = issues.value.find(
      (i) => !system.value || system.value === i.evidence.system,
    );
    if (matching) phase.value = matching.evidence.phase;
    else if (!phases.value.includes(phase.value)) phase.value = phases.value[0];
  }
  packets.value = p.filter((x: any) => x.revision === rev.value);
}
function select(version: number) {
  rev.value = version;
  phase.value = version > 1 ? "END" : "DAY";
  system.value = focus.value = "";
  snapshot.value = undefined;
  void detail();
}
async function changeCollection() {
  const stop = health.value.status !== "PAUSED";
  const reason = window.prompt(
    stop ? "填写暂停后续模拟采集的原因" : "填写恢复模拟采集的原因",
  );
  if (!reason?.trim()) return;
  await api("sources/SIM/" + (stop ? "pause" : "enable"), { reason });
  await refresh();
}
async function reconcile() {
  const run = snapshot.value.run;
  await store.refresh();
  if (store.page !== "monitor" || snapshot.value?.run !== run) return;
  if (store.runs.some((r) => r.id === run)) {
    store.selected = run;
    store.page = "recon";
  } else
    window.alert("该版本已超出最近核对列表范围，仍可在运行监测查看原始观测。");
}
function metrics(f: any) {
  const x = f.facts;
  if (f.phase === "DAY") {
    if (f.system === "GL")
      return [
        "上游发送 " + x.sent + " 次",
        "成功接收 " + x.accepted + " 组",
        "接收时限 " + x.threshold + " 秒",
      ];
    return [
      "业务 " + x.business + " 笔 · 失败 " + x.failed + " 笔",
      "分录 " + x.entries + " 行 · 发送 " + x.sent + " 次",
    ];
  }
  const batch = (
    {
      DONE: "批次完成",
      FAILED: "批次失败",
      MISSING: "清单未到",
      INVALID: "清单无效",
    } as Record<string, string>
  )[x.batch];
  if (x.batch !== "DONE") return [batch, "日终数据待补齐"];
  return [
    batch + " · " + x.entries + " 行",
    f.system === "GL"
      ? "接收 " + x.accepted + " 组 · 已过账 " + x.posted + " 行"
      : "发送 " + x.sent + " 组",
    "借 " + amount(x.D) + " 元 · 贷 " + amount(x.C) + " 元",
  ];
}
onMounted(() => {
  void refresh(true, true);
  timer = window.setInterval(() => refresh(), 6000);
});
onUnmounted(() => {
  seq++;
  clearInterval(timer);
});
</script>
<template>
  <div class="stack">
    <section class="banner between">
      <div>
        <h2>核心与贷款分录流向总账</h2>
        <p>按演练业务日查看两段观测 · {{ label(store.session?.org || "") }}</p>
      </div>
      <div v-if="health">
        <div>采集通道 · {{ label(health.status) }}</div>
        <p>{{ time(health.observedAt) }}</p>
        <button v-if="store.who === 'OPS'" @click="changeCollection">
          {{ health.status === "PAUSED" ? "恢复采集" : "暂停采集" }}
        </button>
      </div>
    </section>
    <div class="card row">
      <input
        type="date"
        aria-label="业务日"
        v-model="day"
        @change="refresh(true)"
      />
      <select
        v-if="options.length"
        class="grow"
        aria-label="演练编号"
        v-model="scope"
        @change="select(current.version)"
      >
        <option v-for="s in options" :key="s.id" :value="s.id">
          {{ s.day }} · {{ s.id.slice(0, 8) }} · {{ label(s.state) }} · 最新版
          {{ s.alerts }} 项异常
        </option>
      </select>
      <select
        v-if="current?.version > 1"
        aria-label="版本"
        :value="rev"
        @change="select(Number(($event.target as HTMLSelectElement).value))"
      >
        <option v-for="v in current.version" :key="v" :value="v">
          v{{ v }} {{ v === 1 ? "原始观测" : "更正交付" }}
        </option>
      </select>
      <select
        v-if="!['SZ', 'GZ'].includes(store.who)"
        v-model="org"
        aria-label="机构"
      >
        <option value="">全部机构</option>
        <option value="SZ">深圳分行</option>
        <option value="GZ">广州分行</option>
      </select>
      <button
        v-if="day"
        @click="
          day = '';
          refresh(true);
        "
      >
        全部日期
      </button>
    </div>
    <section class="card empty" v-if="!current">
      {{
        health
          ? "当前没有可查看的演练数据。请使用演练账号生成指定业务日的场景，采集完成后自动显示。"
          : "正在读取运行记录…"
      }}
    </section>
    <template v-else-if="snapshot">
      <div class="between">
        <div class="row">
          <button
            v-for="p in phases"
            :key="p"
            :class="{ primary: phase === p }"
            @click="
              phase = p;
              system = focus = '';
            "
          >
            {{ p === "DAY" ? "日间 15:00" : "日终 次日 01:00" }} ·
            {{ count(p) }} 项异常
          </button>
        </div>
        <button v-if="snapshot.run" @click="reconcile">查看同版对账 →</button>
      </div>
      <p class="inset" v-if="rev < current.version">
        正在查看历史观测。更正数据已经到达。<button
          class="link"
          @click="select(current.version)"
        >
          查看更正结果
        </button>
      </p>
      <p v-if="rev > 1" class="inset">
        更正交付后的日终复核 ·
        {{ count("END") ? "仍有异常" : "本次未发现异常" }}。{{
          phases.length === 2
            ? "本版日间观测已同步更新，可切换查看。"
            : "日间事实保留在原始观测中。"
        }}
      </p>
      <p
        v-if="blocked || (current.state !== 'PUBLISHED' && phase === 'END')"
        class="inset"
      >
        日终批次或交付未就绪，全机构等待，尚未发布本版对账结果。
      </p>
      <div class="systems">
        <section
          v-for="(name, code) in systems"
          :key="code"
          class="card system"
          :class="{ selected: system === code }"
        >
          <div class="between">
            <h2>{{ name }}</h2>
            <b :class="{ bad: count(phase, code) }">{{
              count(phase, code)
                ? count(phase, code) + " 项异常"
                : blocked
                  ? "已观测"
                  : "未发现异常"
            }}</b>
          </div>
          <div
            v-for="f in frames.filter((f) => f.system === code)"
            :key="f.org"
            class="branch"
          >
            <strong>{{ label(f.org) }}</strong>
            <p v-for="line in metrics(f)" :key="line">{{ line }}</p>
          </div>
          <button
            class="link"
            @click="
              system = system === code ? '' : code;
              focus = '';
            "
          >
            {{ system === code ? "查看全部系统" : "筛选该系统" }}
          </button>
        </section>
      </div>
      <div class="review" v-if="visible.length">
        <section class="card">
          <div class="between tabletitle">
            <h2>异常定位 · {{ visible.length }}</h2>
            <button class="link" v-if="system" @click="system = ''">
              全部系统
            </button>
          </div>
          <button
            class="fault"
            v-for="i in visible"
            :key="i.id"
            :class="{ picked: active?.id === i.id }"
            @click="focus = i.id"
          >
            <span
              >{{ systems[i.evidence.system] }} ·
              {{ label(i.evidence.org) }}</span
            >
            <strong>{{ i.evidence.fault.name }}</strong>
            <small
              >{{ i.evidence.fault.key }}　{{
                i.state === "COMPLETED"
                  ? "分析已生成"
                  : i.state === "FAILED"
                    ? "分析暂不可用"
                    : i.state === "RESTRICTED"
                      ? "仅概况"
                      : "分析中"
              }}</small
            >
          </button>
        </section>
        <IncidentDetail
          v-if="active"
          :key="active.id"
          :item="active"
          :scope="scope"
          :rev="rev"
        />
      </div>
      <p v-else class="card empty">
        {{
          blocked
            ? "本范围内暂无异常记录，等待全机构数据到齐。"
            : "所选范围内未检测到异常。"
        }}
      </p>
      <details v-if="packets.length" class="card">
        <summary>来源载体 · v{{ rev }}</summary>
        <p v-for="p in packets.filter((p) => inOrg(p.org))" :key="p.digest">
          {{ label(p.org) }} · {{ systems[p.source] }} ·
          {{ p.declared_n }} 条原始记录 · 采集于 {{ time(p.received_at) }}
        </p>
      </details>
    </template>
  </div>
</template>
<style scoped>
.systems {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px;
}
.system {
  border-top: 3px solid #10877a;
}
.system.selected {
  outline: 2px solid #188479;
}
.system b {
  font-size: 13px;
  color: #097365;
}
.system .bad {
  color: #b8442e;
}
.branch {
  padding: 12px 0;
  border-top: 1px solid #e8eef1;
  margin-top: 12px;
  font-size: 13px;
  line-height: 1.7;
}
.branch p {
  margin: 0;
  color: #425d74;
}
.review {
  display: grid;
  grid-template-columns: minmax(290px, 2fr) minmax(0, 3fr);
  gap: 16px;
  align-items: start;
}
.fault {
  width: 100%;
  display: grid;
  text-align: left;
  gap: 6px;
  padding: 12px 14px;
  height: auto;
  white-space: normal;
  margin-bottom: 8px;
  overflow-wrap: anywhere;
}
.fault span,
small {
  font-size: 12px;
  color: #567086;
}
.fault.picked {
  background: #edf8f5;
  border-color: #138074;
}
summary {
  cursor: pointer;
}
@media (max-width: 1040px) {
  .systems,
  .review {
    grid-template-columns: 1fr;
  }
}
</style>
