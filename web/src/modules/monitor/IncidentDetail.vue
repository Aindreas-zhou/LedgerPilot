<script setup lang="ts">
import { computed, ref } from "vue";
import { api } from "../../common/http";
import { useWorkspace } from "../../common/store";
import { time, label } from "../../common/format";
const props = defineProps<{ item: any; scope: string; rev: number }>();
const store = useWorkspace();
const fact = computed(() => props.item.evidence.fault);
const busy = ref(false),
  question = ref("");
const replies = ref<{ question: string; answer: any }[]>([]);
async function ask() {
  if (busy.value || !question.value.trim()) return;
  const text = question.value.trim();
  busy.value = true;
  try {
    const answer = await api(
      "monitor/business/" +
        props.scope +
        "/" +
        props.rev +
        "/" +
        props.item.id +
        "/ask",
      { question: text },
    );
    replies.value.push({ question: text, answer });
    question.value = "";
  } finally {
    busy.value = false;
  }
}
</script>
<template>
  <section class="card stack details">
    <div class="between">
      <h2>{{ fact.name }}</h2>
      <small>{{ label(item.evidence.org) }} · {{ item.evidence.system }}</small>
    </div>
    <template v-if="item.state !== 'RESTRICTED'">
      <div class="inset">
        <b>定位键　{{ fact.key }}</b>
        <p>预期　{{ fact.expected }}</p>
        <p>实测　{{ fact.actual }}</p>
        <small>金额以人民币分计，时间为模拟业务时间</small>
      </div>
      <details open>
        <summary>关联证据 · {{ fact.records.length }} 条</summary>
        <div v-for="r in fact.records" :key="r" class="log">{{ r }}</div>
      </details>
      <template v-if="item.analysis">
        <div class="between">
          <h2>AI 原因分析</h2>
          <small>{{ item.analysis.model }}</small>
        </div>
        <p>{{ item.analysis.cause }}</p>
        <p><b>影响范围</b>　{{ item.analysis.impact }}</p>
        <p><b>建议核查</b>　{{ item.analysis.nextCheck }}</p>
        <small
          >可能原因供核查，未执行上游操作。生成于
          {{ time(item.analyzedAt) }}</small
        >
        <details>
          <summary>模型调用记录</summary>
          <small
            >{{ item.analysis.requestId }} ·
            {{ item.analysis.totalTokens }} tokens</small
          >
        </details>
      </template>
      <p v-else-if="item.state === 'FAILED'" class="muted">
        模型分析暂不可用。已保留检测结果和原始证据。
      </p>
      <p v-else role="status">正在自动分析原因，完成后将显示在此处。</p>
      <template v-if="store.detail">
        <div class="inset" v-for="(r, i) in replies" :key="i">
          <b>{{ r.question }}</b>
          <p>{{ r.answer.cause }}</p>
          <p>{{ r.answer.impact }}</p>
          <p>{{ r.answer.nextCheck }}</p>
        </div>
        <form class="stack" @submit.prevent="ask">
          <textarea
            aria-label="追问这条异常"
            placeholder="例如，如何判断是漏发还是总账未接收？"
            v-model="question"
            maxlength="500"
            :disabled="busy"
          ></textarea>
          <button class="primary" :disabled="!question.trim() || busy">
            {{ busy ? "分析中…" : "追问这条异常" }}
          </button>
        </form>
      </template></template
    >
    <small v-else>当前岗位仅可查看运行概况。</small>
  </section>
</template>
<style scoped>
.details {
  overflow-wrap: anywhere;
  line-height: 1.65;
  min-width: 0;
}
p {
  margin: 0;
  font-size: 14px;
}
.log {
  padding: 6px 0;
  border-bottom: 1px solid #edf1f4;
  font: 13px/1.6 monospace;
}
summary {
  cursor: pointer;
  font-size: 13px;
  font-weight: 600;
}
textarea {
  min-height: 60px;
  width: 100%;
}
</style>
