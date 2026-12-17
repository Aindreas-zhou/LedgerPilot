<script setup lang="ts">
import { computed, ref, onMounted, nextTick } from "vue";
import {
  Close,
  ArrowUp,
  ArrowDown,
  Download,
  Search,
  ChatDotRound,
} from "@element-plus/icons-vue";
import { api } from "../../common/http";
import { useWorkspace } from "../../common/store";
import { ElMessage } from "element-plus";
import {
  type DocumentRow,
  type DocumentAnswer,
  type Citation,
  heading,
  matchingLine,
  displayTitle,
  scopeNames,
  formatOf,
  today,
  isSheet,
} from "./library";
const props = defineProps<{ doc: DocumentRow; asOf: string; term: string }>();
const emit = defineEmits<{ close: []; reviewed: [] }>();
const store = useWorkspace(),
  d = props.doc;
const panel = ref<HTMLDialogElement>(),
  article = ref<HTMLElement>();
const lines = d.body.content
  .split(/\r?\n/)
  .map((s) => s.trim())
  .filter(Boolean);
const sections = lines
  .map((s, n) => ({ s: s.replace(/^#+\s*/, ""), n }))
  .filter(({ n }) => heading(lines[n]));
const needle = ref(""),
  active = ref(-1),
  question = ref(""),
  asking = ref(false),
  response = ref<DocumentAnswer>();
const review = ref(""),
  busy = ref(false),
  decision = ref("");
const actions: Record<string, string> = {
  PUBLISHED: "通过并发布",
  REJECTED: "驳回",
  REVOKED: "撤销发布",
};
const canReview =
  store.who === "KB-REVIEW" &&
  d.owner !== store.session?.user &&
  ["PENDING", "PUBLISHED"].includes(d.state);
const canDownload =
  !!d.body.attachmentId &&
  (!store.detail ||
    ((store.session?.org === "ALL" || !isSheet(d)) &&
      d.body.validFrom <= today() &&
      (!d.body.validTo || d.body.validTo > today())));
const canAsk =
  store.detail && d.kind === "KNOWLEDGE" && d.state === "PUBLISHED";
const matches = computed(() =>
  !needle.value.trim()
    ? []
    : lines.flatMap((line, i) =>
        line.toLowerCase().includes(needle.value.trim().toLowerCase())
          ? [i]
          : [],
      ),
);
const evidence = computed(() => {
  const a = response.value;
  if (!a) return [];
  const refs = new Set(
    Array.from(a.answer.matchAll(/\[(\d+)\]/g), (m) => "K" + m[1]),
  );
  const candidates = (a.knowledgeEvidence || []).filter((e) => e.excerpt);
  if (a.rag.status === "MODEL_UNAVAILABLE") return candidates.slice(0, 3);
  return candidates.filter((e) => refs.has(e.ref));
});
async function jump(n: number) {
  active.value = n;
  await nextTick();
  if (n >= 0) article.value?.children[n]?.scrollIntoView({ block: "center" });
}
function step(by: number) {
  const m = matches.value;
  if (!m.length) {
    active.value = -1;
    return;
  }
  const index = m.indexOf(active.value);
  void jump(m[index < 0 || by === 0 ? 0 : (index + by + m.length) % m.length]);
}
const selected = ref<Citation>();
function locate(source: Citation) {
  selected.value = source;
  const n = matchingLine(lines, source.excerpt, source.locator);
  if (n < 0)
    ElMessage.info("正文排版与片段不同，请查看引用摘录或用文内搜索定位。");
  void jump(n);
}
async function ask() {
  if (asking.value || !question.value.trim()) return;
  response.value = undefined;
  selected.value = undefined;
  asking.value = true;
  try {
    const reply = await api<DocumentAnswer>(
      "knowledge/versions/" + d.id + "/ask",
      { question: question.value.trim(), asOf: props.asOf },
      "POST",
      d.rev,
    );
    response.value = reply;
    if (panel.value?.open && evidence.value.length) locate(evidence.value[0]);
  } finally {
    asking.value = false;
  }
}
async function approve() {
  if (!review.value.trim() || busy.value || !decision.value) return;
  busy.value = true;
  try {
    await api(
      "knowledge/versions/" + d.id + "/review",
      { decision: decision.value, reason: review.value.trim() },
      "POST",
      d.rev,
    );
    emit("reviewed");
  } finally {
    busy.value = false;
  }
}
onMounted(() => {
  panel.value?.showModal();
  if (d.body.excerpt)
    locate({
      ref: "",
      title: d.title,
      locator: d.body.locator,
      excerpt: d.body.excerpt,
    });
  else if (props.term) {
    needle.value = props.term;
    step(0);
  }
});
</script>
<template>
  <dialog
    ref="panel"
    class="kb-dialog reader"
    aria-label="文档阅读"
    @cancel.prevent="!busy && emit('close')"
  >
    <div class="reader-head">
      <div>
        <h2>{{ displayTitle(d) }}</h2>
        <small
          >{{ formatOf(d) }}　·　{{ scopeNames[d.scope] }}　·　v{{
            d.rev
          }}　·　{{ d.body.validFrom }} 生效{{
            d.body.validTo ? "，" + d.body.validTo + " 失效" : ""
          }}</small
        >
      </div>
      <a
        v-if="canDownload"
        :href="'/api/v1/knowledge/versions/' + d.id + '/attachment'"
        download
        ><Download class="icon" />下载原件</a
      >
      <button
        class="link"
        :disabled="busy"
        @click="emit('close')"
        aria-label="关闭文档"
      >
        <Close />
      </button>
    </div>
    <div class="panels">
      <div class="document">
        <div class="find">
          <select
            v-if="sections.length"
            aria-label="章节目录"
            @change="jump(Number(($event.target as HTMLSelectElement).value))"
          >
            <option disabled selected>章节目录（{{ sections.length }}）</option>
            <option
              v-for="section in sections"
              :key="section.n"
              :value="section.n"
            >
              {{ section.s }}
            </option>
          </select>
          <label
            ><Search class="icon" /><input
              placeholder="在本文中查找"
              v-model="needle"
              @input="nextTick(() => step(0))"
              @keydown.enter="step(1)"
          /></label>
          <small v-if="needle"
            >{{ matches.indexOf(active) + 1 }} / {{ matches.length }}</small
          >
          <button
            class="link"
            aria-label="上一处"
            @click="step(-1)"
            :disabled="!matches.length"
          >
            <ArrowUp />
          </button>
          <button
            class="link"
            aria-label="下一处"
            @click="step(1)"
            :disabled="!matches.length"
          >
            <ArrowDown />
          </button>
        </div>
        <article ref="article" tabindex="0">
          <p
            v-for="(line, n) in lines"
            :key="n"
            :class="{ heading: heading(line), chosenLine: active === n }"
          >
            {{ line.replace(/^#+\s*/, "") }}
          </p>
        </article>
      </div>
      <section class="side">
        <template v-if="canAsk">
          <h3><ChatDotRound class="icon" />问这份文档</h3>
          <small>仅检索当前版本 · 适用日期 {{ asOf }}</small>
          <textarea
            maxlength="500"
            v-model="question"
            placeholder="想了解本文中的哪些要求？"
            :disabled="asking"
            @keydown.ctrl.enter="ask"
          ></textarea>
          <button
            class="primary"
            :disabled="!question.trim() || asking"
            @click="ask"
          >
            {{ asking ? "正在查找依据并整理回答…" : "向 AI 提问" }}
          </button>
          <section v-if="response" class="answer" aria-live="polite">
            <small>{{ response.rag.model || "检索结果" }} · 当前文档</small>
            <p>{{ response.answer }}</p>
            <h3 v-if="evidence.length">
              {{
                response.rag.status === "MODEL_UNAVAILABLE"
                  ? "检索片段（最多 3 条）"
                  : "引用依据"
              }}
            </h3>
            <button
              class="source"
              v-for="e in evidence"
              :key="e.ref"
              :class="{ picked: selected?.ref === e.ref }"
              @click="locate(e)"
            >
              [{{ e.ref.slice(1) }}] {{ e.locator }}<span>定位原文</span>
            </button>
          </section>
        </template>
        <template v-else>
          <h3>文档信息</h3>
          <p>提交人　{{ d.owner }}</p>
          <p>内容长度　{{ d.body.content.length.toLocaleString() }} 字符</p>
          <p v-if="d.body.review">审核意见　{{ d.body.review }}</p>
        </template>
        <div v-if="selected" class="excerpt">
          <strong
            >{{
              selected.ref && response?.rag.status !== "MODEL_UNAVAILABLE"
                ? "引用摘录"
                : "检索命中"
            }}
            · {{ selected.locator }}</strong
          >
          <p>{{ selected.excerpt }}</p>
        </div>
        <template v-if="canReview">
          <h3>审核操作</h3>
          <div class="row">
            <button
              v-for="key in d.state === 'PENDING'
                ? ['PUBLISHED', 'REJECTED']
                : ['REVOKED']"
              :key="key"
              :class="{ primary: decision === key }"
              @click="decision = key"
            >
              {{ actions[key] }}
            </button>
          </div>
          <template v-if="decision">
            <textarea
              v-model="review"
              placeholder="请填写审核意见"
              maxlength="500"
            ></textarea>
            <button
              :disabled="busy || !review.trim()"
              class="primary"
              @click="approve"
            >
              确认{{ actions[decision] }}
            </button>
          </template>
        </template>
      </section>
    </div>
  </dialog>
</template>
<style scoped>
.reader {
  width: min(1250px, 95vw);
  height: 88vh;
  padding: 0;
}
.reader[open] {
  display: flex;
  flex-direction: column;
}
.reader-head,
.find,
.side h3,
.reader-head a {
  display: flex;
  align-items: center;
  gap: 12px;
}
.reader-head {
  border-bottom: 1px solid var(--line);
  padding: 18px 24px;
}
.reader-head div {
  flex: 1;
  min-width: 0;
  overflow-wrap: anywhere;
}
.reader-head h2 {
  margin-bottom: 5px;
}
.reader-head a {
  gap: 5px;
  text-decoration: none;
  font-size: 13px;
}
.panels {
  display: grid;
  min-height: 0;
  flex: 1;
  grid-template-columns: minmax(0, 1fr) minmax(310px, 32%);
}
.document {
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.find {
  border-bottom: 1px solid var(--line);
  padding: 10px 22px;
  gap: 5px;
  flex-wrap: wrap;
}
.find label {
  flex: 1;
  min-width: 120px;
  display: flex;
  align-items: center;
  flex-direction: row;
  padding-left: 10px;
  color: var(--muted);
}
.find input {
  width: 100%;
  border: 0;
  background: #f5f8fa;
}
.find select {
  max-width: 37%;
}
article,
.side {
  overflow: auto;
  overscroll-behavior: contain;
}
article {
  padding: 18px clamp(18px, 3vw, 48px) 48px;
  scrollbar-width: thin;
}
article p {
  padding: 6px 9px;
  line-height: 2;
  font-size: 15px;
  white-space: pre-wrap;
}
article .heading {
  font-weight: 650;
  color: #0c504d;
  font-size: 17px;
  margin: 12px 0 3px;
}
article .chosenLine {
  background: #fff2bd;
  border-left: 3px solid #cb9323;
  border-radius: 3px;
}
.side {
  background: #f6f9fb;
  border-left: 1px solid var(--line);
  padding: 22px;
  display: flex;
  flex-direction: column;
  gap: 13px;
}
.side h3 {
  font-size: 16px;
}
.side textarea {
  min-height: 96px;
  flex-shrink: 0;
}
.answer p,
.excerpt p {
  white-space: pre-wrap;
  margin: 9px 0;
}
.source {
  margin-top: 7px;
  width: 100%;
  justify-content: space-between;
}
.source span {
  color: var(--accent);
}
.picked {
  border-color: var(--accent);
  background: #e7f5f2;
}
.excerpt {
  border-left: 3px solid #78b9b2;
  background: white;
  padding: 12px;
  font-size: 13px;
}
@media (max-width: 850px) {
  .panels {
    grid-template-columns: 1fr;
    grid-template-rows: 53% 47%;
  }
  .reader-head {
    padding: 10px;
  }
  .find {
    padding: 6px;
  }
  .side {
    border-top: 1px solid var(--line);
    padding: 14px;
  }
  .reader-head h2 {
    font-size: 14px;
  }
  .reader-head small {
    font-size: 11px;
  }
}
</style>
