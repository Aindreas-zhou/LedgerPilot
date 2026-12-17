<script setup lang="ts">
import { onMounted, onUnmounted, ref, watch, nextTick, computed } from "vue";
import * as ec from "echarts/core";
import { BarChart } from "echarts/charts";
import { CanvasRenderer } from "echarts/renderers";
import { GridComponent, TooltipComponent } from "echarts/components";
import { api, download } from "../../common/http";
import { amount, label } from "../../common/format";
import { useWorkspace } from "../../common/store";
ec.use([BarChart, CanvasRenderer, GridComponent, TooltipComponent]);
const store = useWorkspace(),
  object = ref("CORE"),
  key = ref(""),
  rows = ref<any[]>([]),
  chain = ref<any>(),
  chart = ref<HTMLElement>();
const metric = ref("OUT_PRINCIPAL"),
  org = ref(store.session!.org),
  result = ref<any>();
const metrics = {
  OUT_PRINCIPAL: "转出本金",
  IN_PRINCIPAL: "转入本金",
  NET_PRINCIPAL: "净本金",
  FEE_GROSS: "收费总额",
  FEE_RETURN: "退费总额",
  FEE_NET: "净手续费",
  GL_POSTED_CREDIT: "总账已过账贷方发生额",
  TX_DIFF_RATE: "交易差异率",
};
const compare = ref<any>(),
  period = ref("DAY"),
  base = ref(""),
  bars = ref<number[]>([]);
let generation = 0;
async function comparison() {
  const generationId = generation;
  const data = await api("queries/comparison", {
    snapshotId: store.selected,
    org: org.value,
    metricCode: metric.value,
    period: period.value,
    baseId: base.value || null,
  });
  if (generationId === generation) compare.value = data;
}
let plot: ec.ECharts | undefined;
const isAnalysis = computed(() => store.page === "analysis");
const account = ref(""),
  side = ref(""),
  minimum = ref(""),
  maximum = ref(""),
  day = ref(""),
  favorites = ref<any[]>([]),
  chosen = ref("");
const selection = computed(() => ({
  org: org.value,
  key: key.value.trim(),
  filter: {
    account: (["ACC", "GL"].includes(object.value) && account.value) || null,
    side: (["ACC", "GL"].includes(object.value) && side.value) || null,
    minFen: object.value === "RECEIVE" ? null : minimum.value || null,
    maxFen: object.value === "RECEIVE" ? null : maximum.value || null,
    day: object.value === "RECEIVE" ? null : day.value || null,
  },
}));
const applied = ref("");
async function fetchFavorites() {
  favorites.value = await api("queries/favorites");
}
onMounted(() => {
  if (!isAnalysis.value) fetchFavorites();
});
async function save() {
  const title = window.prompt("保存筛选条件名称");
  if (!title?.trim()) return;
  const res = await api("queries/favorites", {
    title,
    objectCode: object.value,
    ...selection.value,
  });
  await fetchFavorites();
  chosen.value = res.id;
}
async function forget() {
  await api("queries/favorites/" + chosen.value, undefined, "DELETE");
  chosen.value = "";
  await fetchFavorites();
}
async function restore() {
  const plan = favorites.value.find((i) => i.id === chosen.value)?.body.plan;
  object.value = plan?.objectCode || "CORE";
  key.value = plan?.key || "";
  org.value = plan?.org || store.session!.org;
  account.value = plan?.filter?.account || "";
  side.value = plan?.filter?.side || "";
  day.value = plan?.filter?.day || "";
  minimum.value = plan?.filter?.minFen?.toString() || "";
  maximum.value = plan?.filter?.maxFen?.toString() || "";
  await nextTick();
  await load();
}
async function load() {
  if (!store.selected) return;
  const token = ++generation;
  chain.value = null;
  compare.value = null;
  result.value = null;
  base.value = "";
  const criteria = JSON.stringify(selection.value);
  applied.value = "";
  rows.value = [];
  const q = await api("queries", {
    snapshotId: store.selected,
    org: org.value,
    ...(isAnalysis.value
      ? { metricCode: metric.value }
      : { objectCode: object.value, ...selection.value }),
  });
  if (token !== generation) return;
  if (isAnalysis.value) {
    result.value = q;
    const values = await Promise.all(
      ["OUT_PRINCIPAL", "IN_PRINCIPAL", "FEE_NET"].map((metricCode) =>
        api("queries", {
          snapshotId: store.selected,
          org: org.value,
          metricCode,
        }),
      ),
    );
    if (token !== generation) return;
    bars.value = values.map((v) => Number(v.value) / 100);
    await nextTick();
    paint();
  } else {
    rows.value = q;
    applied.value = criteria;
  }
}
function paint() {
  if (!chart.value || !store.run) return;
  plot = plot || ec.init(chart.value);
  plot.setOption({
    tooltip: { trigger: "axis" },
    grid: { left: 60, top: 22, right: 12, bottom: 30 },
    xAxis: { type: "category", data: ["转出本金", "转入本金", "手续费净额"] },
    yAxis: { type: "value", name: "元" },
    series: [
      {
        type: "bar",
        barWidth: 44,
        itemStyle: { color: "#118778", borderRadius: [5, 5, 0, 0] },
        data: bars.value,
      },
    ],
  });
}
async function trace(kind: string, id: string) {
  chain.value = await api(
    "trace/" +
      kind +
      "/" +
      encodeURIComponent(id) +
      "?snapshotId=" +
      store.selected,
  );
}
watch([() => store.selected, object, metric, org], load, { immediate: true });
onUnmounted(() => plot?.dispose());
</script>
<template>
  <div v-if="store.run" class="stack">
    <template v-if="isAnalysis">
      <div class="split">
        <div class="card stack">
          <h2>授权范围内的指标</h2>
          <div class="row">
            <select v-model="metric">
              <option v-for="(v, k) in metrics" :key="k" :value="k">
                {{ v }}
              </option>
            </select>
            <select v-if="store.session?.org === 'ALL'" v-model="org">
              <option value="ALL">全行</option>
              <option value="SZ">深圳</option>
              <option value="GZ">广州</option>
            </select>
          </div>
          <div v-if="result">
            <div class="metric">
              {{
                result.unit === "分"
                  ? amount(result.value) + " 元"
                  : result.value
              }}
            </div>
            <p v-if="result.denominator !== undefined">
              {{ result.numerator }} / {{ result.denominator }} 笔
            </p>
          </div>
          <p class="muted">
            指标 S1 · 按业务日及机构归属计算。跨行内部往来不计入转账本金。
          </p>
        </div>
        <div class="card">
          <h2>当前快照 · {{ label(org) }}（元）</h2>
          <div class="chart" ref="chart"></div>
        </div>
      </div>
      <section
        v-if="!['GL_POSTED_CREDIT', 'TX_DIFF_RATE'].includes(metric)"
        class="card stack"
      >
        <h2>期间对比</h2>
        <div class="row">
          <select
            v-model="period"
            @change="
              () => {
                compare = null;
                base = '';
              }
            "
          >
            <option value="DAY">较前日</option>
            <option value="MONTH">月环比</option>
            <option value="YEAR">同比</option>
          </select>
          <select v-model="base" @change="compare = null">
            <option value="">查看所需基期日</option>
            <option
              v-for="r in store.runs.filter((r) => r.day < store.run!.day)"
              :key="r.id"
              :value="r.id"
            >
              {{ r.day }} · {{ r.id.slice(0, 8) }} · v{{ r.revision }}
            </option>
          </select>
          <button @click="comparison">对比</button>
        </div>
        <p v-if="compare">
          基期 {{ compare.expectedBaseDay }} ·
          {{ amount(compare.base) }} 元　差额 {{ amount(compare.delta) }} 元　{{
            compare.growth || compare.reason
          }}
        </p>
      </section></template
    >
    <template v-else>
      <div class="card stack">
        <div class="row">
          <select v-model="object">
            <option value="CORE">核心事件</option>
            <option value="LOAN">贷款事件</option>
            <option value="RECEIVE">总账接收</option>
            <option value="ACC">会计分录</option>
            <option value="GL">总账凭证行</option>
          </select>
          <input
            class="grow"
            v-model="key"
            @keyup.enter="load"
            placeholder="业务编号或精确字段值"
          /><button class="primary" @click="load">查询</button
          ><button
            :disabled="applied !== JSON.stringify(selection)"
            @click="download(store.selected, object, 'CSV', selection)"
          >
            导出明细
          </button>
        </div>
        <div class="row">
          <select v-if="store.session?.org === 'ALL'" v-model="org">
            <option value="ALL">全行</option>
            <option value="SZ">深圳</option>
            <option value="GZ">广州</option>
          </select>
          <template v-if="['ACC', 'GL'].includes(object)"
            ><select v-model="account">
              <option value="">全部科目</option>
              <option>DEP</option>
              <option>DUE</option>
              <option>FEE</option>
              <option>LOAN</option>
              <option>INTEREST</option>
            </select>
            <select v-model="side">
              <option value="">全部方向</option>
              <option value="D">借方</option>
              <option value="C">贷方</option>
            </select></template
          >
          <template v-if="object !== 'RECEIVE'"
            ><input
              type="date"
              aria-label="业务日或会计日"
              v-model="day" /><input
              v-model="minimum"
              placeholder="最低金额（分）"
              inputmode="numeric" /><input
              v-model="maximum"
              placeholder="最高金额（分）"
              inputmode="numeric"
          /></template>
        </div>
        <div class="row">
          <select v-model="chosen" @change="restore">
            <option value="">选择已保存条件</option>
            <option v-for="f in favorites" :key="f.id" :value="f.id">
              {{ f.title }}
            </option>
          </select>
          <button @click="save">保存条件</button
          ><button v-if="chosen" @click="forget">删除条件</button
          ><button
            @click="
              () => {
                chosen = '';
                restore();
              }
            "
          >
            重置</button
          ><small v-if="applied !== JSON.stringify(selection)"
            >请查询以更新结果</small
          ><small v-else-if="rows.length === 100"
            >仅显示前 100 条，导出最多 10,000 条。</small
          >
        </div>
        <div class="scroll">
          <table>
            <thead>
              <tr>
                <th>业务编号</th>
                <th>机构</th>
                <th>类型 / 科目</th>
                <th>金额（元）</th>
                <th>状态 / 方向</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="r in rows" :key="r.id">
                <td>{{ r.id }}</td>
                <td>{{ r.bucket?.org || r.from || r.org }}</td>
                <td>{{ label(r.kind || r.bucket?.account || r.eventId) }}</td>
                <td>{{ amount(r.amount ?? r.fen) }}</td>
                <td>{{ label(r.state || r.status || r.bucket?.side) }}</td>
                <td>
                  <button
                    v-if="['CORE', 'LOAN', 'GL'].includes(object)"
                    class="link"
                    @click="
                      trace(object === 'GL' ? 'line' : 'event', r.token || r.id)
                    "
                  >
                    查看链路
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
          <p class="empty" v-if="!rows.length">没有符合条件的授权记录</p>
        </div>
      </div>
      <div class="card stack" v-if="chain">
        <div class="between">
          <h2>来源链路</h2>
          <small>{{ chain.proof }}</small>
        </div>
        <div
          class="list-row"
          v-for="(name, k) in {
            events: '业务事件',
            receives: '总账接收',
            entries: '会计分录',
            references: '分摊记录',
            lines: '总账凭证行',
          }"
          :key="k"
        >
          <strong style="width: 100px">{{ name }}</strong>
          <div class="row">
            <span v-for="node in chain[k]" :key="node.id" class="step"
              >{{ node.id }} {{ node.bucket?.account || "" }}</span
            ><small v-if="!chain[k]?.length">无可见记录</small>
          </div>
        </div>
      </div>
    </template>
  </div>
  <p class="card empty" v-else>尚未发布快照</p>
</template>
