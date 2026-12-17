<script setup lang="ts">
import { time } from "../../common/format";
import { computed, onMounted, onUnmounted, ref } from "vue";
import { api } from "../../common/http";
import { useWorkspace } from "../../common/store";
import { useAssistantSession } from "../assistant/session";
import Badge from "../../common/Badge.vue";
const store = useWorkspace(),
  title = ref(""),
  content = ref(""),
  term = ref(""),
  items = ref<any[]>([]),
  scope = ref("ALL"),
  share = ref(store.who === "KB-REVIEW");
const isReviewer = store.who === "KB-REVIEW";
const review = computed(() => isReviewer && share.value);
const personal = computed(() => !share.value);
const assistant = useAssistantSession();
const tabs = [
  { key: "personal", name: "个人记忆" },
  { key: "short", name: "短期记忆" },
  { key: "long", name: "长期记忆" },
];
const section = ref("personal");
const reviewing = ref(false);
const feedback = ref("");
async function reviewHistory() {
  if (reviewing.value || !auto.value) return;
  reviewing.value = true;
  feedback.value = "";
  try {
    const result = await api("conversations/memory-review", {});
    const found = result.items.filter(
      (item: { state: string }) => item.state === "ACTIVE",
    ).length;
    feedback.value = result.unchanged
      ? "没有新提问，已保留上次整理的结果。"
      : result.learningUnavailable
        ? "整理服务暂不可用，请稍后重试。"
        : result.items.length
          ? `本次识别到 ${found} 条生效记忆。工作摘要需在长期记忆中确认。`
          : "没有发现可保存的内容。";
    await load();
  } finally {
    reviewing.value = false;
  }
}
const pending = computed(
  () =>
    items.value.filter(
      (m) => m.body.category === "summary" && m.state === "PENDING",
    ).length,
);
const shown = computed(() => {
  if (!personal.value) return items.value;
  if (section.value === "short") return [];
  return items.value.filter(
    (m) => (m.body.category === "summary") === (section.value === "long"),
  );
});
async function selectMemory(key: string) {
  section.value = key;
  share.value = false;
  await load();
  if (key === "short" && store.session)
    await assistant.init(store.session.user);
}
const path = computed(() => (personal.value ? "memories" : "experiences"));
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
    items.value.some(
      (item) =>
        ["QUEUED", "RUNNING", "FAILED"].includes(item.body.indexState) ||
        item.body.workbookState === "QUEUED",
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
        },
  );
  content.value = "";
  title.value = "";
  await load();
}
async function action(item: any, decision: string) {
  const route = path.value + "/" + item.id;
  if (decision === "delete") await api(route, undefined, "DELETE", item.rev);
  else if (decision === "confirm")
    await api(route + "/confirm", {}, "POST", item.rev);
  else {
    const reason = window.prompt("请填写审核意见");
    if (!reason) return;
    await api(route + "/review", { decision, reason }, "POST", item.rev);
  }
  await load();
  if (personal.value) await assistant.refreshHistory();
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
    <div class="row">
      <button
        v-for="tab in tabs"
        :key="tab.key"
        :class="{ primary: !share && section === tab.key }"
        @click="selectMemory(tab.key)"
      >
        {{ tab.name }}
      </button>
      <button
        v-if="store.detail || isReviewer"
        :class="{ primary: share }"
        @click="
          share = true;
          load();
        "
      >
        共享经验
      </button>
      <button v-if="personal" @click="preference">
        {{ auto ? "关闭" : "开启" }}自动记忆
      </button>
    </div>
    <section v-if="personal && section === 'short'" class="card stack">
      <div class="between">
        <h2>当前会话 · 最近提问</h2>
        <button class="link" @click="store.page = 'assistant'">继续对话</button>
      </div>
      <p>按最近提问在前显示。切换会话后，当前上下文会随之切换。</p>
      <p
        v-for="(turn, i) in assistant.history.slice(-8).reverse()"
        :key="turn.id"
      >
        <strong>{{ i + 1 }}.</strong> {{ turn.body.question }}
      </p>
      <small v-if="!assistant.history.length">当前会话暂无提问</small>
    </section>
    <section v-else-if="personal" class="card stack">
      <div class="between">
        <h2>
          {{ section === "long" ? "已整理的工作摘要" : "个人偏好与习惯" }}
        </h2>
        <button
          v-if="section === 'personal' && pending"
          class="link"
          @click="selectMemory('long')"
        >
          待确认摘要 · {{ pending }}
        </button>
        <button v-if="section === 'long'" @click="store.page = 'assistant'">
          前往智能助手
        </button>
      </div>
      <p v-if="section === 'long'">
        在智能助手中点击「总结为长期记忆」，确认后的摘要可在其他会话中引用，有效期
        90 天。
      </p>
      <p v-else>
        {{
          auto
            ? "明确表达的偏好和反复出现的习惯会自动保存，跨会话生效。"
            : "自动保存已关闭，已生效的记忆仍可使用。"
        }}
        临时要求只在当次生效。
      </p>
      <div v-if="section === 'personal' && auto" class="row">
        <button :disabled="reviewing" @click="reviewHistory">
          {{ reviewing ? "正在整理…" : "整理历史会话" }}
        </button>
        <small>从本人最近 80 条可用提问中归纳偏好和习惯。</small>
      </div>
      <p v-if="section === 'personal' && feedback" role="status">
        {{ feedback }}
      </p>
    </section>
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
      v-if="!review && (personal ? section === 'personal' : store.detail)"
    >
      <h2>{{ personal ? "记录个人偏好" : "提交脱敏经验" }}</h2>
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
    <section class="card stack" v-for="m in shown" :key="m.id">
      <div class="between">
        <h2>{{ m.title }}</h2>
        <div class="row">
          <small v-if="indexLabels[m.body.indexState]">{{
            indexLabels[m.body.indexState]
          }}</small>
          <small v-if="m.body.workbookState">{{
            m.body.workbookState === "READY" ? "工作表已入库" : "工作表导入中"
          }}</small>
          <small
            v-if="personal && m.state === 'ACTIVE'"
            style="color: var(--accent)"
            >已生效</small
          ><Badge v-else :value="m.state" />
        </div>
      </div>
      <p>{{ m.body.content }}</p>
      <small v-if="m.body.locator"
        >命中位置 {{ m.body.locator }} · {{ m.body.excerpt }}</small
      >
      <div class="between">
        <small v-if="personal"
          >{{ m.body.origin || "个人设置" }} · 仅自己可见
          <span v-if="m.body.observations"
            >· 依据 {{ m.body.observations }} 条提问</span
          ></small
        ><small v-else
          >{{ m.scope }} · v{{ m.rev }} · {{ m.id.slice(0, 8) }}</small
        >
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
        {{ time(metadata[m.id].expires_at) }} 到期 · 已参考
        {{ metadata[m.id].uses }} 次</small
      >
      <small v-if="!personal"
        >{{ m.body.validFrom }} 生效 ·
        {{
          m.body.validTo ? m.body.validTo + " 失效" : "未设置失效日期"
        }}</small
      >
    </section>
    <p
      v-if="!shown.length && !(personal && section === 'short')"
      class="empty card"
    >
      暂无可见内容
    </p>
  </div>
</template>
