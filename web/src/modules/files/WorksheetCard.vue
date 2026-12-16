<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { api } from "../../common/http";
import { useWorkspace } from "../../common/store";
import { worksheetKinds, worksheetStates, type Preview } from "./workbook";

const props = defineProps<{ file: Preview; offset: number; busy: boolean }>();
const emit = defineEmits<{
  "change-sheet": [sheet: number, offset: number];
  remove: [];
  close: [];
}>();
const workspace = useWorkspace();
const sheet = computed(() =>
  props.file.sheets?.find((s) => s.number === props.file.sheet),
);
const table = computed(() =>
  Boolean(
    sheet.value?.columns.length &&
      ["TABLE", "REFERENCE", "DICTIONARY"].includes(sheet.value.kind),
  ),
);
const operation = ref("COUNT");
const field = ref("");
const filterField = ref("");
const equalsValue = ref("");
const queryResult = ref<{
  operation: string;
  value?: string;
  count: number;
  numbers?: number;
  partial: boolean;
}>();
const running = ref(false);

watch(
  () => [props.file.id, props.file.sheet],
  () => {
    field.value = "";
    filterField.value = "";
    equalsValue.value = "";
    queryResult.value = undefined;
  },
);

async function query() {
  if (!sheet.value || running.value) return;
  const selected = sheet.value.number;
  const name = field.value;
  running.value = true;
  try {
    const result = await api("workbook-queries", {
      assetId: props.file.id,
      sheet: selected,
      operation: operation.value,
      ...(operation.value === "SUM" ? { field: name } : {}),
      ...(filterField.value
        ? { filterField: filterField.value, equalsValue: equalsValue.value }
        : {}),
    });
    if (sheet.value?.number === selected) queryResult.value = result;
  } finally {
    running.value = false;
  }
}
</script>

<template>
  <section class="card stack">
    <div class="between">
      <h2>{{ file.title }}</h2>
      <div class="row">
        <a :href="'/api/v1/assets/' + file.id + '/original'">下载原件</a>
        <button @click="emit('close')">关闭预览</button>
        <button @click="emit('remove')">删除文件</button>
      </div>
    </div>
    <template v-if="file.sheets">
      <div class="row">
        <button
          v-for="s in file.sheets"
          :key="s.number"
          :disabled="busy"
          :class="{ primary: s.number === file.sheet }"
          @click="emit('change-sheet', s.number, 0)"
        >
          {{ s.name }} · {{ worksheetStates[s.state] || s.state }}
        </button>
      </div>
      <div v-if="sheet" class="row">
        <strong>{{ sheet.name }}</strong>
        <span>{{ worksheetKinds[sheet.kind] || sheet.kind }}</span>
        <span>{{ sheet.count }} 行可用</span>
        <span v-if="sheet.skipped">{{ sheet.skipped }} 行跳过或隔离</span>
        <span v-if="sheet.headerRow"
          >表头起始于第 {{ sheet.headerRow }} 行</span
        >
        <a
          v-if="table && workspace.detail"
          :href="
            '/api/v1/assets/' + file.id + '/sheets/' + sheet.number + '/export'
          "
          >导出工作表 CSV</a
        >
      </div>
      <p v-if="sheet?.state === 'NEEDS_REVIEW'">
        此表已保留原件，并进入数据管理员的「表格识别复核」。你可以继续使用其他工作表。
      </p>
      <details
        v-if="
          sheet &&
          Object.entries(sheet.metadata).some(([key]) => key !== '结构签名')
        "
      >
        <summary>工作表说明</summary>
        <p
          v-for="[key, value] in Object.entries(sheet.metadata).filter(
            ([name]) => name !== '结构签名',
          )"
          :key="key"
        >
          {{ key }}　{{ value }}
        </p>
      </details>
      <details v-if="sheet?.issues.length">
        <summary>查看问题（{{ sheet.issues.length }}）</summary>
        <ul>
          <li v-for="(issue, index) in sheet.issues" :key="index">
            第 {{ issue.row }} 行　{{ issue.message }}
          </li>
        </ul>
      </details>
    </template>
    <p v-else class="muted">共 {{ file.count }} 行</p>
    <div v-if="file.columns.length" class="scroll">
      <table>
        <thead>
          <tr>
            <th v-if="file.sourceRows">源行号</th>
            <th v-for="(k, index) in file.columns" :key="index">{{ k }}</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(row, i) in file.sample" :key="i">
            <td v-if="file.sourceRows">{{ file.sourceRows[i] }}</td>
            <td v-for="(v, j) in row" :key="j">{{ v }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <div v-if="sheet && file.count > 10" class="row">
      <button
        :disabled="busy || offset === 0"
        @click="emit('change-sheet', sheet.number, offset - 10)"
      >
        上一页
      </button>
      <small
        >第 {{ offset + 1 }}–{{ Math.min(offset + 10, file.count) }} 行</small
      >
      <button
        :disabled="busy || offset + 10 >= file.count"
        @click="emit('change-sheet', sheet.number, offset + 10)"
      >
        下一页
      </button>
    </div>
    <template v-if="table && workspace.detail">
      <div class="row">
        <select v-model="operation" aria-label="统计方式">
          <option value="COUNT">记录数</option>
          <option value="SUM">求和</option>
        </select>
        <select
          v-if="operation === 'SUM'"
          v-model="field"
          aria-label="求和字段"
        >
          <option value="">选择求和字段</option>
          <option v-for="c in sheet?.columns" :key="c.key" :value="c.key">
            {{ c.name }}
          </option>
        </select>
        <select v-model="filterField" aria-label="筛选字段">
          <option value="">不筛选</option>
          <option v-for="c in sheet?.columns" :key="c.key" :value="c.key">
            {{ c.name }}
          </option>
        </select>
        <input
          v-if="filterField"
          v-model="equalsValue"
          aria-label="筛选值"
          placeholder="与表中值完全一致"
        />
        <button
          :disabled="running || busy || (operation === 'SUM' && !field)"
          @click="query"
        >
          统计
        </button>
      </div>
      <p v-if="queryResult">
        {{
          queryResult.operation === "SUM"
            ? "合计 " +
              queryResult.value +
              "，计入 " +
              queryResult.numbers +
              " 条数值。"
            : "共 " + queryResult.count + " 条记录。"
        }}
        {{ queryResult.partial ? "本次只统计可用行。" : "" }}
      </p>
    </template>
  </section>
</template>
