<script setup lang="ts">
import { time } from "../../common/format";
import { computed, onMounted, onUnmounted, ref } from "vue";
import { api } from "../../common/http";
import { useWorkspace } from "../../common/store";
import Badge from "../../common/Badge.vue";
const store = useWorkspace(),
  title = ref(""),
  content = ref(""),
  term = ref(""),
  items = ref<any[]>([]),
  scope = ref("ALL"),
  share = ref(store.who === "KB-REVIEW");
const isReviewer = store.who === "KB-REVIEW";
const review = computed(
  () => isReviewer && (store.page === "knowledge" || share.value),
);
const personal = computed(() => store.page === "memory" && !share.value);
const path = computed(() =>
  store.page === "knowledge"
    ? "knowledge/versions"
    : personal.value
      ? "memories"
      : "experiences",
);
const attachmentId = ref<string>();
const workbookExtract = ref<{ included: string[]; omitted: string[] }>();
const auto = ref(true),
  metadata = ref<Record<string, any>>({}),
  asOf = ref(""),
  validTo = ref("");
const validFrom = ref(
  new Intl.DateTimeFormat("sv-SE", { timeZone: "Asia/Shanghai" }).format(
    new Date(),
  ),
);
const indexLabels: Record<string, string> = {
  QUEUED: "等待建立索引",
  RUNNING: "正在建立索引",
  READY: "索引可用",
  FAILED: "索引暂不可用，系统会重试",
};
let poll: ReturnType<typeof setTimeout> | undefined;
let active = true;
function refreshIndexStatus() {
  clearTimeout(poll);
  if (
    active &&
    !term.value &&
    !personal.value &&
    items.value.some((item) =>
      ["QUEUED", "RUNNING", "FAILED"].includes(item.body.indexState),
    )
  ) {
    poll = setTimeout(() => {
      if (active && !term.value) void load().catch(() => {});
    }, 3000);
  }
}
async function load() {
  const current = path.value;
  const result = await api(current);
  if (active && current === path.value) {
    items.value = result;
    refreshIndexStatus();
  }
  if (personal.value) auto.value = (await api("me/preferences")).autoMemory;
}
async function preference() {
  auto.value = (
    await api("me/preferences", { autoMemory: !auto.value }, "PATCH")
  ).autoMemory;
}
async function editMemory(m: any) {
  const text = window.prompt(
    "修改后暂停使用，待你重新确认后生效",
    m.body.content,
  );
  if (!text?.trim()) return;
  await api(
    "memories/" + m.id,
    { title: m.title, content: text },
    "PATCH",
    m.rev,
  );
  await load();
}
async function showMeta(id: string) {
  metadata.value[id] = (await api("memories/" + id)).retention;
}
async function extract(event: Event) {
  const el = event.target as HTMLInputElement,
    file = el.files?.[0];
  if (!file) return;
  const fd = new FormData();
  fd.append("file", file);
  const result = await api("knowledge/extract", fd);
  title.value = result.fileName;
  attachmentId.value = result.attachmentId;
  workbookExtract.value = result.includedSheets
    ? {
        included: result.includedSheets,
        omitted: result.omittedSheets || [],
      }
    : undefined;
  content.value = result.content;
  el.value = "";
}
async function save() {
  const draft = { title: title.value, content: content.value };
  await api(
    path.value,
    personal.value
      ? draft
      : {
          ...draft,
          scope: scope.value,
          validFrom: validFrom.value,
          validTo: validTo.value || null,
          ...(store.page === "knowledge" && attachmentId.value
            ? { attachmentId: attachmentId.value }
            : {}),
        },
  );
  content.value = "";
  title.value = "";
  attachmentId.value = undefined;
  workbookExtract.value = undefined;
  await load();
}
async function action(item: any, decision: string) {
  const route = path.value + "/" + item.id;
  if (decision === "delete") await api(route, undefined, "DELETE");
  else if (decision === "confirm")
    await api(route + "/confirm", {}, "POST", item.rev);
  else {
    const reason = window.prompt("请填写审核意见");
    if (!reason) return;
    await api(route + "/review", { decision, reason }, "POST", item.rev);
  }
  await load();
}
async function search() {
  if (!term.value) return load();
  items.value = await api("knowledge/search", {
    question: term.value,
    asOf: asOf.value || null,
  });
}
onMounted(load);
onUnmounted(() => {
  active = false;
  clearTimeout(poll);
});
</script>
<template>
  <div class="stack">
    <div class="row" v-if="store.page === 'memory'">
      <button
        :class="{ primary: !share }"
        @click="
          () => {
            share = false;
            load();
          }
        "
      >
        个人记忆</button
      ><button
        v-if="store.detail || isReviewer"
        :class="{ primary: share }"
        @click="
          () => {
            share = true;
            load();
          }
        "
      >
        共享经验
      </button>
      <button v-if="personal" @click="preference">
        {{ auto ? "关闭" : "开启" }}自动记忆
      </button>
    </div>
    <div class="card row" v-if="store.canRead && !personal">
      <input
        class="grow"
        v-model="term"
        @keyup.enter="search"
        placeholder="检索有效的制度和经验"
      /><input type="date" v-model="asOf" aria-label="制度适用日期" /><button
        class="primary"
        @click="search"
      >
        检索
      </button>
    </div>
    <div
      class="card stack"
      v-if="
        !review &&
        (personal ||
          (store.page === 'knowledge' && store.who === 'KB') ||
          (store.page === 'memory' && store.detail))
      "
    >
      <h2>
        {{
          personal
            ? "记录个人偏好"
            : store.who === "KB"
              ? "录入知识草稿"
              : "提交脱敏经验"
        }}
      </h2>
      <label v-if="store.page === 'knowledge' && store.who === 'KB'"
        >从文档提取草稿，核对正文后提交审核
        <input
          type="file"
          :disabled="Boolean(content)"
          accept=".csv,.docx,.pdf,.xlsx"
          @change="extract"
      /></label>
      <div v-if="workbookExtract">
        <p>已提取为知识草稿　{{ workbookExtract.included.join("、") }}</p>
        <p v-if="workbookExtract.omitted.length">
          未纳入草稿的工作表　{{
            workbookExtract.omitted.join("、")
          }}。工作簿原件保留完整，逐笔记录可在「文件分析」中查看。
        </p>
      </div>
      <input v-model="title" maxlength="150" placeholder="标题" /><textarea
        v-model="content"
        placeholder="仅限非敏感内容"
      ></textarea>
      <div class="row" v-if="!personal">
        <label>生效日 <input type="date" v-model="validFrom" /></label
        ><label>失效日（可选） <input type="date" v-model="validTo" /></label>
      </div>
      <div class="row">
        <select v-if="!personal" v-model="scope">
          <option value="ALL">企业公共</option>
          <option v-if="store.session?.org !== 'GZ'" value="SZ">
            深圳部门
          </option>
          <option v-if="store.session?.org !== 'SZ'" value="GZ">
            广州部门
          </option>
        </select>
        <button class="primary" :disabled="!title || !content" @click="save">
          {{ personal ? "保存为待确认" : "提交审核" }}
        </button>
      </div>
    </div>
    <section class="card stack" v-for="m in items" :key="m.id">
      <div class="between">
        <h2>{{ m.title }}</h2>
        <div class="row">
          <small v-if="indexLabels[m.body.indexState]">{{
            indexLabels[m.body.indexState]
          }}</small>
          <Badge :value="m.state" />
        </div>
      </div>
      <p>{{ m.body.content }}</p>
      <small v-if="m.body.locator"
        >命中位置 {{ m.body.locator }} · {{ m.body.excerpt }}</small
      >
      <div class="between">
        <small>{{ m.scope }} · v{{ m.rev }} · {{ m.id.slice(0, 8) }}</small>
        <div class="row" v-if="personal">
          <button
            v-if="m.title !== '金额展示单位' && m.state !== 'SUPERSEDED'"
            @click="editMemory(m)"
          >
            更正
          </button>
          <button class="link" @click="showMeta(m.id)">查看有效期</button
          ><button v-if="m.state === 'PENDING'" @click="action(m, 'confirm')">
            确认记忆</button
          ><button class="danger" @click="action(m, 'delete')">删除</button>
        </div>
        <div class="row" v-if="review">
          <template v-if="m.state === 'PENDING'"
            ><button class="primary" @click="action(m, 'PUBLISHED')">
              通过</button
            ><button @click="action(m, 'REJECTED')">驳回</button></template
          >
          <button v-if="m.state === 'PUBLISHED'" @click="action(m, 'REVOKED')">
            撤销
          </button>
        </div>
      </div>
      <small v-if="personal && metadata[m.id]"
        >{{ m.body.origin || "个人设置" }} · 仅本人 ·
        {{ time(metadata[m.id].expires_at) }} 到期</small
      >
      <small v-if="!personal"
        >{{ m.body.validFrom }} 生效 ·
        {{
          m.body.validTo ? m.body.validTo + " 失效" : "未设置失效日期"
        }}</small
      >
    </section>
    <p v-if="!items.length" class="empty card">暂无可见内容</p>
  </div>
</template>
