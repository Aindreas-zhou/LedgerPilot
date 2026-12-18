<script setup lang="ts">
import TodayMonitor from "./TodayMonitor.vue";
import CreditEvidence from "./CreditEvidence.vue";
import MemoryReceipt from "./MemoryReceipt.vue";
import AnswerChoice from "./AnswerChoice.vue";
import { label } from "../../common/format";
import { ref, onMounted, computed, nextTick, watch } from "vue";
import { storeToRefs } from "pinia";
import { api } from "../../common/http";
import { useWorkspace } from "../../common/store";
import { useAssistantSession } from "./session";
const store = useWorkspace();
const assistant = useAssistantSession();
const { chats, chat, history, input, busy, term, favorite } =
  storeToRefs(assistant);
const { send, open, remove } = assistant;
async function queryChoice(value: string) {
  if (busy.value) return;
  const draft = input.value;
  input.value = value;
  await send();
  if (!input.value) input.value = draft;
}
const starters = computed(() => [
  "你能帮我做什么？",
  ...(store.detail ? ["逾期催收有哪些要求？"] : []),
  "你记住了我的哪些偏好？",
]);
const messages = ref<HTMLElement>();
const filtered = computed(() =>
  chats.value.filter(
    (c) =>
      (!favorite.value || c.body.favorite) &&
      c.title.toLowerCase().includes(term.value.trim().toLowerCase()),
  ),
);
async function edit(c: any, rename: boolean) {
  const patch = rename
    ? { title: window.prompt("会话名称", c.title) }
    : { favorite: !c.body.favorite };
  if (rename && !patch.title?.trim()) return;
  await api("conversations/" + c.id, patch, "PATCH", c.rev);
  await assistant.reload();
}
async function readTask(id: string, runId?: string) {
  await store.refresh();
  if (store.page !== "assistant" || !store.detail) return;
  if (runId && store.runs.some((run) => run.id === runId))
    store.selected = runId;
  store.activeTask = id;
  store.page = "investigate";
}
function openWorkbook(source: { assetId: string; sheetNo: number }) {
  store.activeWorkbook = { assetId: source.assetId, sheetNo: source.sheetNo };
  store.page = "files";
}
function positionMessages() {
  const element = messages.value;
  if (!element) return;
  const last = element.lastElementChild;
  const start =
    last && history.value.at(-1)?.body.applications?.length
      ? element.scrollTop +
        last.getBoundingClientRect().top -
        element.getBoundingClientRect().top
      : element.scrollHeight;
  element.scrollTop = assistant.savedScroll() ?? start;
}
watch([chat, () => history.value.length], positionMessages, { flush: "post" });
onMounted(async () => {
  if (store.session) await assistant.init(store.session.user);
  await nextTick();
  positionMessages();
});
</script>
<template>
  <div class="split">
    <section class="card stack">
      <div class="between">
        <h2>{{ chat ? "当前对话" : "今天有什么可以帮你？" }}</h2>
        <button
          v-if="chat && history.length"
          class="link"
          :disabled="busy"
          @click="queryChoice('请总结本次会话，生成工作摘要并加入长期记忆')"
        >
          总结为长期记忆
        </button>
        <button v-if="chat" :disabled="busy" class="link" @click="remove">
          删除本会话
        </button>
      </div>
      <div
        ref="messages"
        @scroll="messages && assistant.recordScroll(messages.scrollTop)"
        :style="
          history.length
            ? { minHeight: '240px', maxHeight: '50vh', overflow: 'auto' }
            : {}
        "
      >
        <div v-if="!history.length && !busy" class="stack">
          <TodayMonitor v-if="store.canMonitor" @ask="queryChoice" />
          <p v-else-if="store.canRead">
            可以查询账务汇总金额，查看核心、贷款和总账的核对结果。
          </p>
          <p v-else>可以查看当前账号可用的能力，并记录工作习惯和个人经验。</p>
          <div class="row">
            <button
              v-for="q in starters"
              :key="q"
              :disabled="busy"
              @click="input = q"
            >
              {{ q }}
            </button>
          </div>
        </div>
        <p v-else-if="!history.length" class="muted" role="status">
          正在读取会话…
        </p>
        <div v-for="m in history" :key="m.id">
          <div class="bubble ask">{{ m.body.question }}</div>
          <div class="bubble">
            {{ m.body.answer }}
            <MemoryReceipt
              v-for="entry in m.body.memoryUpdates"
              :key="entry.id"
              :item="entry"
              :auto="assistant.newChoice === m.id"
              @opened="assistant.newChoice = ''"
              @changed="assistant.refreshHistory()"
            />
            <AnswerChoice
              v-if="m.body.choice || m.body.applications?.length"
              :choice="m.body.choice"
              :loans="m.body.applications || []"
              :busy="busy"
              :auto="assistant.newChoice === m.id"
              v-model="assistant.selections[m.id]"
              @opened="assistant.newChoice = ''"
              @query="queryChoice"
            />
            <div v-if="m.body.issues?.length" class="row">
              <button
                v-for="(i, index) in m.body.issues"
                :key="index"
                class="step"
                :disabled="busy"
                @click="input = i.key"
              >
                {{ i.key }} · {{ label(i.code) }}
              </button>
            </div>
            <button
              class="link"
              v-if="m.body.taskId"
              @click="readTask(m.body.taskId, m.body.runId)"
            >
              查看调查进度与证据
            </button>
          </div>
          <CreditEvidence
            v-if="m.body.loanEvidence?.length"
            :rows="
              m.body.loanEvidence.filter(
                (row) =>
                  !assistant.selections[m.id] ||
                  row.version + ':' + row.customer ===
                    assistant.selections[m.id],
              )
            "
            :references="m.body.loanRefs || []"
          />
          <small v-if="m.body.dataLabel">{{ m.body.dataLabel }}</small>
          <button
            v-if="m.body.workbookSource"
            class="link"
            @click="openWorkbook(m.body.workbookSource)"
          >
            查看来源 · {{ m.body.workbookSource.file }} /
            {{ m.body.workbookSource.sheet }}
          </button>
          <details v-if="m.body.operationEvidence?.length">
            <summary>查看运行与对账依据</summary>
            <p
              style="white-space: pre-wrap"
              v-for="(record, n) in m.body.operationEvidence"
              :key="n"
            >
              {{ record }}
            </p>
          </details>
          <details v-if="m.body.knowledgeEvidence?.length">
            <summary>查看制度与经验来源</summary>
            <div
              v-for="(source, index) in m.body.knowledgeEvidence"
              :key="index"
            >
              <strong
                >{{
                  source.ref
                    ? "[" +
                      (source.ref.startsWith("K")
                        ? source.ref.slice(1)
                        : source.ref) +
                      "] "
                    : ""
                }}{{ source.title }}</strong
              >
              <small v-if="source.version">
                · 第 {{ source.version }} 版 · {{ source.locator }}</small
              >
              <small v-if="source.asOf">
                · {{ source.asOf }}
                {{
                  source.referenceOnly
                    ? "现行参考，不能证明历史合规"
                    : "适用制度"
                }}</small
              >
              <p v-if="source.excerpt">{{ source.excerpt }}</p>
            </div>
          </details>
          <details
            v-if="
              m.body.memoryModel ||
              m.body.learningUnavailable ||
              m.body.toolSteps?.length ||
              m.body.intentModel ||
              m.body.replyModel ||
              m.body.replyMode ||
              m.body.rag?.model
            "
          >
            <summary>执行记录</summary>
            <ul>
              <li v-if="m.body.intentModel">
                意图识别 · {{ m.body.intentModel }}
                <small v-if="m.body.intentRequestId"
                  >请求
                  <code style="overflow-wrap: anywhere">{{
                    m.body.intentRequestId
                  }}</code></small
                >
              </li>
              <li v-else-if="m.body.reactSteps?.length">
                意图识别未返回有效结果，已使用本地查询条件
              </li>
              <li v-for="(step, i) in m.body.reactSteps" :key="i">
                {{ i + 1 }}. {{ step.label }} · {{ step.count }} 条
                <small v-if="i && step.requestId"
                  >模型请求
                  <code style="overflow-wrap: anywhere">{{
                    step.requestId
                  }}</code></small
                >
              </li>
              <li v-if="m.body.memoryTitles?.length">
                本轮参考的记忆 · {{ m.body.memoryTitles.join("、") }}
              </li>
              <li v-if="m.body.memoryModel">
                记忆提取 · {{ m.body.memoryModel }}
                <small v-if="m.body.memoryRequestId"
                  >请求
                  <code style="overflow-wrap: anywhere">{{
                    m.body.memoryRequestId
                  }}</code></small
                >
              </li>
              <li v-else-if="m.body.learningUnavailable">
                本轮记忆提取暂不可用
              </li>
              <li v-for="step in m.body.toolSteps" :key="step">{{ step }}</li>
              <li v-if="m.body.rag?.evidenceCount !== undefined">
                <template v-if="m.body.rag.retrievalMode === 'PARENT_CHILD'">
                  父子检索 · {{ m.body.rag.parentCount || 0 }} 个父块 ·
                  {{ m.body.rag.evidenceCount }} 条可引用原文
                </template>
                <template v-else
                  >召回 {{ m.body.rag.evidenceCount }} 个片段</template
                >
                · {{ m.body.rag.retrievalMs }} 毫秒
              </li>
              <li v-if="m.body.rag?.ranker === 'bge-reranker-v2-m3-int8'">
                重排 · BGE-Reranker-v2-M3
              </li>
              <li v-else-if="m.body.rag?.ranker === 'RRF_FALLBACK'">
                本地重排暂不可用 · 已沿用混合检索排序
              </li>
              <li v-if="m.body.replyModel || m.body.rag?.model">
                回答生成 · {{ m.body.replyModel || m.body.rag?.model }}
                <small
                  v-if="
                    m.body.rag?.model && m.body.rag?.contextTurns !== undefined
                  "
                >
                  · 使用 {{ m.body.rag.contextTurns }} 轮前文 ·
                  {{ m.body.rag.generationMs }} 毫秒
                </small>
                <small v-if="m.body.replyRequestId"
                  >请求
                  <code style="overflow-wrap: anywhere">{{
                    m.body.replyRequestId
                  }}</code></small
                >
                <small v-if="m.body.rag?.requestId">
                  请求
                  <code style="overflow-wrap: anywhere">{{
                    m.body.rag.requestId
                  }}</code>
                </small>
              </li>
              <li v-else-if="m.body.replyMode && !m.body.choice">
                模型回复暂不可用 · 已返回本地答复
              </li>
            </ul>
          </details>
        </div>
      </div>
      <textarea
        placeholder="输入业务问题，按 Ctrl + Enter 发送"
        maxlength="500"
        :disabled="busy"
        v-model="input"
        @keydown.ctrl.enter="send"
      ></textarea>
      <div class="between">
        <small>Ctrl + Enter 发送</small
        ><button
          class="primary"
          :disabled="busy || !input.trim()"
          @click="send"
        >
          {{ busy ? "查询中…" : "发送问题" }}
        </button>
      </div>
    </section>
    <section class="card">
      <div class="between">
        <h2>历史会话</h2>
        <button :disabled="busy" @click="open('')">新建会话</button>
      </div>
      <div class="row">
        <input v-model="term" class="grow" placeholder="搜索会话名称" /><label
          ><input type="checkbox" v-model="favorite" />仅收藏</label
        >
      </div>
      <div
        v-for="c in filtered"
        :key="c.id"
        class="list-row"
        :class="{ chosen: chat === c.id }"
      >
        <button class="link grow" :disabled="busy" @click="open(c.id)">
          {{ c.title }}</button
        ><button
          class="link"
          @click="edit(c, false)"
          :aria-label="c.body.favorite ? '取消收藏' : '收藏'"
        >
          {{ c.body.favorite ? "★" : "☆" }}</button
        ><button class="link" @click="edit(c, true)">改名</button>
      </div>
      <p class="empty" v-if="!filtered.length">暂无匹配会话</p>
    </section>
  </div>
</template>
