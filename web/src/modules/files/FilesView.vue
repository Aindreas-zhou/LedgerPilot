<script setup lang="ts">
import { ref, onMounted } from "vue";
import { useWorkspace } from "../../common/store";
import { api } from "../../common/http";

import WorksheetCard from "./WorksheetCard.vue";
import type { Preview } from "./workbook";

const store = useWorkspace();
const saved = ref<{ id: string; title: string }[]>([]);
const files = ref<Preview[]>([]);
const offsets = ref<Record<string, number>>({});
const pending = ref("");
const uploading = ref(false);
async function load() {
  saved.value = await api("assets");
}

onMounted(async () => {
  if (store.who === "KB") await load();
  const target = store.activeWorkbook;
  if (!target) return;
  store.activeWorkbook = undefined;
  await select({ id: target.assetId, title: "" }, target.sheetNo);
});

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
}

async function remove(id: string) {
  await api("assets/" + id, undefined, "DELETE");
  close(id);
  await load();
}
</script>

<template>
  <div class="stack">
    <section class="card stack" v-if="store.who === 'KB'">
      <h2>导入知识文件</h2>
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
  </div>
</template>
