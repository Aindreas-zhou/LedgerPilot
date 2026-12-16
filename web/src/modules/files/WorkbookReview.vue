<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api } from "../../common/http";

type Review = {
  asset_id: string;
  sheet_no: number;
  name: string;
  state: string;
  candidate_rows?: string;
  header_row: number;
  header_lines: number;
  row?: number;
  lines?: number;
  aliases?: string;
};
const entries = ref<Review[]>([]);
const saving = ref("");
const error = ref("");
const completed = ref("");

async function load() {
  entries.value = (await api<Review[]>("workbook-reviews")).map((entry) => ({
    ...entry,
    row: entry.header_row || undefined,
    lines: entry.header_lines || 1,
    aliases: "",
  }));
}

async function confirm(entry: Review) {
  const aliases: Record<string, string> = {};
  error.value = "";
  completed.value = "";
  for (const mapping of entry.aliases?.split("\n").filter((s) => s.trim()) ||
    []) {
    const [oldName, canonical, ...extra] = mapping
      .split("=")
      .map((s) => s.trim());
    if (
      !oldName ||
      !canonical ||
      extra.length ||
      !/^[A-Za-z_][A-Za-z0-9_]{0,63}$/.test(canonical)
    ) {
      error.value =
        "请按每行「原字段=标准字段」填写。标准字段使用英文字母、数字或下划线。";
      return;
    }
    aliases[oldName] = canonical;
  }
  saving.value = entry.asset_id + "/" + entry.sheet_no;
  try {
    const result = await api("workbook-reviews/" + saving.value, {
      headerRow: entry.row,
      headerLines: entry.lines,
      aliases,
    });
    completed.value =
      entry.name +
      "已重新识别，" +
      result.count +
      " 行可用。同一机构同版式的工作表会复用此规则。";
    await load();
  } finally {
    saving.value = "";
  }
}
onMounted(load);
</script>

<template>
  <div class="stack">
    <section class="card stack">
      <div class="between">
        <h2>待确认的工作表</h2>
        <button :disabled="Boolean(saving)" @click="load">刷新列表</button>
      </div>
      <p>
        确认表头位置或字段映射后，系统会重新解析原件。此页面只显示工作表结构和行号。
      </p>
      <p v-if="completed" role="status">{{ completed }}</p>
      <p v-if="error" role="alert">{{ error }}</p>
      <p v-if="!entries.length">当前没有待确认的工作表。</p>
    </section>
    <section
      v-for="entry in entries"
      :key="entry.asset_id + '/' + entry.sheet_no"
      class="card stack"
    >
      <h2>{{ entry.name }}</h2>
      <small
        >{{ entry.state === "PARTIAL" ? "部分行待核对" : "未识别表头" }} ·
        文件编号 {{ entry.asset_id.slice(0, 8) }}</small
      >
      <p v-if="entry.candidate_rows">前部非空行　{{ entry.candidate_rows }}</p>
      <div class="row">
        <label
          >表头起始行
          <input type="number" min="1" max="100" v-model.number="entry.row"
        /></label>
        <label
          >表头行数
          <select v-model.number="entry.lines">
            <option :value="1">1 行</option>
            <option :value="2">2 行</option>
          </select></label
        >
      </div>
      <label
        >字段映射（可选）
        <textarea
          v-model="entry.aliases"
          placeholder="每行填写一组，例如 申请编号=apply_id"
        ></textarea>
      </label>
      <button
        class="primary"
        :disabled="Boolean(saving) || !entry.row"
        @click="confirm(entry)"
      >
        确认并重新识别
      </button>
    </section>
  </div>
</template>
