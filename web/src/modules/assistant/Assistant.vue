<script setup lang="ts">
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
const starters = computed(() => [
  "你能帮我做什么？",
  ...(store.canRead
    ? ["查转出本金和手续费净额", "账务数据都对齐了吗？"]
    : ["查看我的工作习惯"]),
  ...(store.detail ? ["查找接口处理规范"] : []),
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
function readTask(id: string, runId?: string) {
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
  if (element)
    element.scrollTop = assistant.savedScroll() ?? element.scrollHeight;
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
        <h2>业务问答</h2>
        <button v-if="chat" :disabled="busy" class="link" @click="remove">
          删除本会话
        </button>
      </div>
      <div
        ref="messages"
        @scroll="messages && assistant.recordScroll(messages.scrollTop)"
        style="min-height: 240px; max-height: 50vh; overflow: auto"
      >
        <template v-if="!history.length">
          <p v-if="store.detail">
            可以查账务金额、看对账异常、按编号追溯交易，也可以查企业制度或发起异常调查。
          </p>
          <p v-else-if="store.canRead">
            可以查询账务汇总金额，查看核心、会计接口和总账的核对结果。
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
          </div></template
        >
        <div v-for="m in history" :key="m.id">
          <div class="bubble ask">{{ m.body.question }}</div>
          <div class="bubble">
            {{ m.body.answer }}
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
          <small v-if="m.body.dataLabel">{{ m.body.dataLabel }}</small>
          <button
            v-if="m.body.workbookSource"
            class="link"
            @click="openWorkbook(m.body.workbookSource)"
          >
            查看来源 · {{ m.body.workbookSource.file }} /
            {{ m.body.workbookSource.sheet }}
          </button>
          <details v-if="m.body.knowledgeEvidence?.length">
            <summary>查看制度与经验来源</summary>
            <div
              v-for="(source, index) in m.body.knowledgeEvidence"
              :key="index"
            >
              <strong
                >{{ source.ref ? "[" + source.ref.slice(1) + "] " : ""
                }}{{ source.title }}</strong
              >
              <small v-if="source.version">
                · 第 {{ source.version }} 版 · {{ source.locator }}</small
              >
              <p v-if="source.excerpt">{{ source.excerpt }}</p>
            </div>
          </details>
          <details
            v-if="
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
                <small v-if="m.body.rag?.requestId">
                  请求
                  <code style="overflow-wrap: anywhere">{{
                    m.body.rag.requestId
                  }}</code>
                </small>
              </li>
              <li v-else-if="m.body.replyMode">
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
