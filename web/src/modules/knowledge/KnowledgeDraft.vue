<script setup lang="ts">
import { onMounted, ref } from "vue";
import { Close, Upload } from "@element-plus/icons-vue";
import { api } from "../../common/http";
import { scopeNames, today } from "./library";
const emit = defineEmits<{ close: []; submitted: [] }>();
const panel = ref<HTMLDialogElement>(),
  name = ref(""),
  text = ref(""),
  scope = ref("ALL"),
  start = ref(today()),
  end = ref("");
const uploading = ref(false),
  saving = ref(false);
type Extract = {
  fileName: string;
  content: string;
  attachmentId?: string;
  includedSheets?: string[];
  omittedSheets?: string[];
};
const extracted = ref<Extract>();
async function extract(e: Event) {
  const input = e.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  const form = new FormData();
  form.append("file", file);
  uploading.value = true;
  try {
    const result = await api<Extract>("knowledge/extract", form);
    name.value = result.fileName;
    text.value = result.content;
    extracted.value = result;
  } finally {
    uploading.value = false;
    input.value = "";
  }
}
async function submit() {
  if (
    saving.value ||
    uploading.value ||
    !name.value.trim() ||
    !text.value.trim()
  )
    return;
  saving.value = true;
  try {
    await api("knowledge/versions", {
      title: name.value.trim(),
      content: text.value,
      validFrom: start.value,
      validTo: end.value || null,
      scope: scope.value,
      attachmentId: extracted.value?.attachmentId,
    });
    emit("submitted");
  } finally {
    saving.value = false;
  }
}
onMounted(() => panel.value?.showModal());
</script>
<template>
  <dialog
    class="kb-dialog draft"
    ref="panel"
    @cancel.prevent="!saving && !uploading && emit('close')"
  >
    <form class="stack" @submit.prevent="submit">
      <div class="between">
        <h2>提交新文档</h2>
        <button
          type="button"
          class="link"
          aria-label="关闭"
          :disabled="uploading || saving"
          @click="emit('close')"
        >
          <Close />
        </button>
      </div>
      <label class="drop" v-if="!text && !extracted"
        ><Upload class="icon" />
        {{ uploading ? "正在提取正文…" : "从文件提取正文"
        }}<small>支持 DOCX、PDF、XLSX、CSV，也可直接填写下方正文</small>
        <input
          type="file"
          accept=".docx,.pdf,.xlsx,.csv"
          :disabled="uploading || saving"
          @change="extract"
      /></label>
      <div v-if="extracted" class="inset">
        来源文件　{{ extracted.fileName }}
        <p v-if="extracted.includedSheets?.length">
          已提取　{{ extracted.includedSheets.join("、") }}
        </p>
        <p v-if="extracted.omittedSheets?.length">
          未进入正文　{{
            extracted.omittedSheets.join("、")
          }}。逐笔明细在审核发布后单独入库。
        </p>
      </div>
      <label
        >文档名称<input
          v-model="name"
          required
          maxlength="200"
          :disabled="uploading || saving"
          placeholder="请填写便于同事查找的标题"
      /></label>
      <label
        >正文<textarea
          required
          v-model="text"
          maxlength="20000"
          :disabled="uploading || saving"
          placeholder="粘贴制度或操作规范，提交前请核对提取内容。"
        ></textarea
        ><small>{{ text.length }} / 20000 字</small></label
      >
      <div class="row">
        <label
          >可见范围<select v-model="scope">
            <option v-for="(value, key) in scopeNames" :key="key" :value="key">
              {{ value }}
            </option>
          </select></label
        ><label>生效日<input type="date" required v-model="start" /></label
        ><label>失效日（可选）<input type="date" v-model="end" /></label>
      </div>
      <p v-if="end && end <= start" role="alert">失效日须晚于生效日。</p>
      <div class="between">
        <small>审核通过并生效后，授权员工可查阅。</small>
        <button
          class="primary"
          :disabled="
            saving ||
            uploading ||
            !text.trim() ||
            !name.trim() ||
            text.length > 20000 ||
            !!(end && end <= start)
          "
        >
          {{ saving ? "提交中…" : "提交审核" }}
        </button>
      </div>
    </form>
  </dialog>
</template>
<style scoped>
.draft {
  width: min(670px, 94vw);
  padding: 25px;
}
.drop {
  border: 1px dashed #91bdb8;
  padding: 16px;
  align-items: center;
  background: #f4faf9;
  border-radius: 9px;
  color: var(--accent);
}
textarea {
  min-height: 190px;
  line-height: 1.8;
}
</style>
