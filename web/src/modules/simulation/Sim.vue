<script setup lang="ts">
import { ref, onMounted, onUnmounted } from "vue";
import { api } from "../../common/http";
import { useWorkspace } from "../../common/store";
import Badge from "../../common/Badge.vue";
const store = useWorkspace();
const options: Record<string, string> = {
  DUAL_OK: "正常业务",
  DUAL_MIX: "综合异常 · 日间三项及日终过账超期",
  DUAL_FAILURE: "日间 · 核心业务处理失败",
  DUAL_UNSENT: "日间 · 贷款分录漏发",
  DUAL_REPEAT: "日间 · 核心分录重复发送",
  DUAL_DELAY: "日间 · 总账延迟接收贷款分录",
  DUAL_REJECT: "日间 · 总账拒收贷款分录",
  DUAL_BATCH: "日终 · 核心批次失败",
  DUAL_MISSING: "日终 · 贷款清单缺失",
  DUAL_UNBALANCED: "日终 · 贷款分录借贷不平",
  DUAL_RECEIPT: "日终 · 总账接收遗漏",
  DUAL_POST: "日终 · 总账未过账",
  DUAL_AMOUNT: "日终 · 总账金额差异",
};
const day = ref(
  new Intl.DateTimeFormat("sv-SE", { timeZone: "Asia/Shanghai" }).format(
    new Date(),
  ),
);
const scenario = ref("DUAL_OK"),
  pending = ref(""),
  receipt = ref(""),
  rows = ref<any[]>([]);
const file = ref<File>(),
  parent = ref<any>(),
  picker = ref<HTMLInputElement>(),
  error = ref("");
function choose(row?: any) {
  if (pending.value) return;
  parent.value = row;
  file.value = undefined;
  error.value = receipt.value = "";
  if (picker.value) {
    picker.value.value = "";
    picker.value.click();
  }
}
function selected(event: Event) {
  file.value = (event.target as HTMLInputElement).files?.[0];
  if (
    file.value &&
    (!/\.xlsx$/i.test(file.value.name) || file.value.size > 2097152)
  ) {
    error.value = "请选择 2 MiB 以内的 XLSX 工作簿。";
    file.value = undefined;
  }
}
async function upload() {
  if (!file.value || pending.value) return;
  pending.value = "upload";
  error.value = receipt.value = "";
  try {
    const form = new FormData();
    form.append("file", file.value);
    if (parent.value) {
      form.append("parentRef", parent.value.id);
      form.append("version", String(parent.value.delivered));
    }
    const res = await api("simulations/workbook", form);
    receipt.value =
      "已交付 " +
      res.id.slice(0, 8) +
      " · v" +
      res.revision +
      "。系统将自动采集、核对并分析异常。";
    file.value = undefined;
    parent.value = undefined;
    await load();
  } catch (e) {
    error.value = e instanceof Error ? e.message : "导入失败，请检查文件。";
  } finally {
    pending.value = "";
  }
}
let timer: number;
async function load() {
  rows.value = (await api<any[]>("simulations")).filter((s) =>
    s.scenario.startsWith("DUAL_"),
  );
}
async function generate(parent?: any) {
  if (pending.value) return;
  pending.value = parent?.id || "new";
  try {
    const res = await api("simulations", {
      scenario: parent ? "DUAL_FIX" : scenario.value,
      bizDay: parent?.day || day.value,
      parentRef: parent?.id,
    });
    receipt.value =
      "已交付 " +
      res.id.slice(0, 8) +
      " · v" +
      res.revision +
      "，平台将自动采集。请用业务账号查看运行监测。";
    await load();
  } finally {
    pending.value = "";
  }
}
onMounted(() => {
  void load();
  timer = window.setInterval(load, 5000);
});
onUnmounted(() => clearInterval(timer));
</script>
<template>
  <div class="stack">
    <section class="banner">
      <h2>核心系统 + 贷款系统 → 总账系统</h2>
      <p>
        一次演练包含日间 15:00 和次日 01:00
        的观测。更正交付仅生成新版模拟数据，系统自动复对。
      </p>
    </section>
    <section class="card stack" v-if="store.who === 'SIM'">
      <h2>导入三系统工作簿</h2>
      <p class="muted">
        一次选择一份
        XLSX，业务日取自「演练说明」B2。仅上传模拟数据，异常证据将用于 AI 分析。
      </p>
      <input
        type="file"
        hidden
        ref="picker"
        accept=".xlsx"
        @change="selected"
        aria-label="三系统演练文件"
      />
      <div class="row">
        <button class="primary" :disabled="!!pending" @click="choose()">
          选择 Excel 新建演练
        </button>
        <small>同批复对请在下方原演练行选择「上传更正」。</small>
      </div>
      <div v-if="file" class="inset stack">
        <strong>{{
          parent
            ? "更正 " +
              parent.day +
              " · " +
              parent.id.slice(0, 8) +
              " · v" +
              parent.delivered
            : "新建独立演练"
        }}</strong>
        <div class="row">
          <span class="grow">{{ file.name }}</span>
          <button class="primary" :disabled="!!pending" @click="upload">
            {{
              pending === "upload"
                ? "正在校验…"
                : parent
                  ? "确认上传更正"
                  : "确认导入"
            }}
          </button>
          <button
            :disabled="!!pending"
            @click="
              file = undefined;
              parent = undefined;
              error = '';
            "
          >
            取消
          </button>
        </div>
      </div>
      <p v-if="error" role="alert" style="color: #a23c26">{{ error }}</p>
      <p v-if="receipt" class="inset" role="status">{{ receipt }}</p>
    </section>
    <section class="card stack" v-if="store.who === 'SIM'">
      <h2>生成预置场景</h2>
      <div class="row">
        <input aria-label="业务日" type="date" v-model="day" />
        <select aria-label="演练场景" class="grow" v-model="scenario">
          <option v-for="(name, id) in options" :key="id" :value="id">
            {{ name }}
          </option>
        </select>
        <button
          class="primary"
          :disabled="!day || !!pending"
          @click="generate()"
        >
          生成演练场景
        </button>
      </div>
      <small
        >核心系统处理行内转账、手续费和全额冲正。贷款系统处理放款、还本和付息。两套系统分别发送会计分录。</small
      >
    </section>
    <section class="card scroll">
      <h2 class="tabletitle">演练记录</h2>
      <table v-if="rows.length">
        <thead>
          <tr>
            <th>业务日</th>
            <th>演练编号</th>
            <th>场景</th>
            <th>日终对账</th>
            <th>来源操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="s in rows" :key="s.id">
            <td>{{ s.day }}</td>
            <td>{{ s.id.slice(0, 8) }}</td>
            <td>
              {{
                s.scenario.startsWith("DUAL_XLSX_")
                  ? "Excel · " +
                    (options[s.scenario.replace("DUAL_XLSX_", "DUAL_")] ||
                      "自定义数据")
                  : options[s.scenario]
              }}
              <small> · v{{ s.delivered || 1 }}</small>
            </td>
            <td><Badge :value="s.state" /></td>
            <td>
              <template v-if="s.scenario.startsWith('DUAL_XLSX_')"
                ><button
                  v-if="store.who === 'SIM' && s.delivered"
                  :disabled="!!pending"
                  @click="choose(s)"
                >
                  上传更正</button
                ><span v-else>—</span></template
              >
              <span v-else-if="s.revision === 2">已更正 · v2</span>
              <button
                v-else-if="store.who === 'SIM' && s.scenario !== 'DUAL_OK'"
                :disabled="!!pending"
                @click="generate(s)"
              >
                生成更正交付
              </button>
              <span v-else>—</span>
            </td>
          </tr>
        </tbody>
      </table>
      <p class="empty" v-else>尚无演练记录</p>
    </section>
  </div>
</template>
