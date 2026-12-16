<script setup lang="ts">
import { computed, ref, onMounted, watch } from "vue";
import { useWorkspace } from "../../common/store";
import { api } from "../../common/http";
import { label } from "../../common/format";
import WorksheetCard from "./WorksheetCard.vue";
import type { Preview } from "./workbook";

const store = useWorkspace();
const saved = ref<{ id: string; title: string }[]>([]);
const files = ref<Preview[]>([]);
const offsets = ref<Record<string, number>>({});
const pending = ref("");
const uploading = ref(false);
const result = ref<any>();
const key = ref("");
const confirmed = ref(false);
const objectCode = ref("CORE");
const compareAvailable = computed(
  () =>
    files.value.length > 0 &&
    files.value.every(
      (file) =>
        !file.sheets ||
        file.sheets.some(
          (s) =>
            s.number === file.sheet &&
            ["TABLE", "REFERENCE", "DICTIONARY"].includes(s.kind) &&
            s.columns.length,
        ),
    ) &&
    (files.value.length === 2 || Boolean(store.selected)) &&
    store.detail,
);

async function load() {
  saved.value = await api("assets");
}

onMounted(async () => {
  await load();
  const target = store.activeWorkbook;
  if (!target) return;
  store.activeWorkbook = undefined;
  await select({ id: target.assetId, title: "" }, target.sheetNo);
});

function resetComparison() {
  confirmed.value = false;
  result.value = undefined;
}
watch([key, objectCode, () => store.selected], resetComparison);

async function select(
  file: { id: string; title: string; columns?: string[] },
  sheet?: number,
) {
  if (files.value.length === 2 || files.value.some((f) => f.id === file.id))
    return;
  const current =
    typeof sheet === "number"
      ? await api<Preview>("assets/" + file.id + "?sheet=" + sheet)
      : file.columns
        ? (file as Preview)
        : await api<Preview>("assets/" + file.id);
  files.value.push(current);
  offsets.value[current.id] = 0;
  key.value = files.value[0].columns[0] || "";
  resetComparison();
}

async function turn(file: Preview, sheet: number, offset: number) {
  if (pending.value) return;
  pending.value = file.id;
  try {
    const view = await api<Preview>(
      "assets/" + file.id + "?sheet=" + sheet + "&offset=" + offset,
    );
    files.value = files.value.map((old) => (old.id === file.id ? view : old));
    offsets.value[file.id] = offset;
    key.value = files.value[0]?.columns[0] || "";
    resetComparison();
  } finally {
    pending.value = "";
  }
}

async function upload(e: Event) {
  const input = e.target as HTMLInputElement;
  uploading.value = true;
  try {
    for (const f of Array.from(input.files || []).slice(
      0,
      2 - files.value.length,
    )) {
      const fd = new FormData();
      fd.append("file", f);
      await select(await api<Preview>("assets", fd));
    }
    await load();
  } finally {
    input.value = "";
    uploading.value = false;
  }
}

function close(id: string) {
  files.value = files.value.filter((f) => f.id !== id);
  delete offsets.value[id];
  key.value = files.value[0]?.columns[0] || "";
  resetComparison();
}

async function remove(id: string) {
  await api("assets/" + id, undefined, "DELETE");
  close(id);
  await load();
}

async function compare() {
  const left = files.value[0],
    right = files.value[1];
  result.value = await api("file-analyses", {
    left: left.id,
    ...(left.sheet != null ? { leftSheet: left.sheet } : {}),
    ...(right
      ? {
          right: right.id,
          ...(right.sheet != null ? { rightSheet: right.sheet } : {}),
        }
      : { snapshotId: store.selected, objectCode: objectCode.value }),
    key: key.value,
    confirmed: confirmed.value,
  });
}
</script>

<template>
  <div class="stack">
    <section class="card stack">
      <h2>文件导入与分析</h2>
      <p class="muted">
        直接上传原始工作簿，系统会识别各工作表。支持
        XLSX、CSV、PDF、DOCX，单文件最多 20 MiB，个人文件保留 24 小时。
      </p>
      <input
        v-if="files.length < 2"
        :disabled="uploading"
        type="file"
        accept=".csv,.xlsx,.pdf,.docx"
        multiple
        @change="upload"
      />
      <small v-if="uploading" role="status">正在识别和导入文件…</small>
      <div v-if="saved.length" class="row">
        <small>近期文件</small>
        <button
          v-for="f in saved"
          :key="f.id"
          @click="select(f)"
          :disabled="
            files.some((x) => x.id === f.id) || files.length === 2 || uploading
          "
        >
          {{ f.title }}
        </button>
      </div>
    </section>
    <WorksheetCard
      v-for="f in files"
      :key="f.id"
      :file="f"
      :offset="offsets[f.id] || 0"
      :busy="Boolean(pending)"
      @change-sheet="(sheet, offset) => turn(f, sheet, offset)"
      @close="close(f.id)"
      @remove="remove(f.id)"
    />
    <div v-if="compareAvailable" class="card row">
      <template v-if="files.length === 1">
        <span>对比当前快照</span>
        <select v-model="objectCode">
          <option
            v-for="code in ['CORE', 'ACC', 'GL', 'RECEIVE']"
            :value="code"
            :key="code"
          >
            {{ code }}
          </option>
        </select>
        <small>表头使用来源字段名，金额以分表示，日期为 YYYY-MM-DD</small>
      </template>
      <select v-model="key" aria-label="匹配键">
        <option v-for="k in files[0].columns" :key="k">{{ k }}</option>
      </select>
      <label
        ><input
          type="checkbox"
          v-model="confirmed"
        />已确认匹配键、列顺序和金额单位</label
      >
      <button :disabled="!confirmed" class="primary" @click="compare">
        {{ files.length === 1 ? "与快照比对" : "比对两个文件" }}
      </button>
    </div>
    <section class="card" v-if="result">
      <h2>{{ result.count }} 组差异</h2>
      <div class="list-row" v-for="item in result.items" :key="item.key">
        {{ item.key }} · {{ label(item.outcome) }}　{{ item.left }} /
        {{ item.right }}
      </div>
    </section>
  </div>
</template>
