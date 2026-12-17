<script setup lang="ts">
import { computed, ref, onMounted, nextTick } from "vue";
import type { Loan, Choice } from "./session";

const props = defineProps<{
  loans: Loan[];
  choice?: Choice;
  auto: boolean;
  busy: boolean;
}>();
const emit = defineEmits<{ opened: []; query: [value: string] }>();
const selected = defineModel<string>();
const dialog = ref<HTMLDialogElement>();
const identifier = ref("");
const groupKey = (row: Loan) =>
  row.version + ":" + (row.customer || row.sheet + ":" + row.sourceRow);
const groups = computed(() => {
  const entries = new Map<string, Loan[]>();
  for (const row of props.loans) {
    const key = groupKey(row);
    if (!entries.has(key)) entries.set(key, []);
    entries.get(key)!.push(row);
  }
  return [...entries].map(([key, items]) => ({
    key,
    first: items[0],
    count: items.length,
  }));
});
const rows = computed(() =>
  selected.value
    ? props.loans.filter((row) => groupKey(row) === selected.value)
    : props.loans,
);
function choose(key: string) {
  selected.value = key;
  dialog.value?.close();
}
function submit(text: string) {
  if (!text.trim() || props.busy) return;
  dialog.value?.close();
  emit("query", text);
}
function lookup() {
  const value = identifier.value.trim();
  if (value)
    submit(
      props.choice?.kind === "clarify"
        ? value
        : props.choice?.kind === "contract"
          ? "查询贷款合同，条件为" + value
          : "查询" + value + "的贷款申请",
    );
}
onMounted(async () => {
  if (!props.auto) return;
  await nextTick();
  if (dialog.value?.isConnected) {
    dialog.value.showModal();
    emit("opened");
  }
});
</script>
<template>
  <div class="answer-controls">
    <div v-if="choice" class="row">
      <button class="link" :disabled="busy" @click="dialog?.showModal()">
        {{
          choice.kind === "customer"
            ? "按客户查看"
            : choice.kind === "metric"
              ? "选择口径"
              : choice.kind === "record"
                ? "选择记录"
                : "填写查询条件"
        }}
      </button>
      <button v-if="selected" class="link" @click="choose('')">
        查看全部 {{ loans.length }} 笔
      </button>
    </div>
    <div v-if="rows.length" class="results">
      <small>按申请时间从新到旧 · 点击申请查看资料</small>
      <details
        v-for="row in rows"
        :key="row.version + ':' + row.sheet + ':' + row.sourceRow"
        class="application"
      >
        <summary>
          <span class="summary-line"
            ><strong>{{ row.application }}</strong>
            <span>{{ row.name }} · {{ row.customer || "未提供客户号" }}</span>
            <span class="state" :class="{ approved: row.status === '通过' }">{{
              row.status || "未列状态"
            }}</span></span
          >
          <span class="summary-line"
            >{{ row.product }}
            <b v-if="row.amount">{{ row.amount }} 元</b></span
          >
          <small>{{ row.submitted }} · {{ row.branch }}</small>
        </summary>
        <dl>
          <template
            v-for="[key, value] in [
              ['申请渠道', row.channel],
              ['申请期限', row.term ? row.term + ' 个月' : ''],
              ['贷款用途', row.purpose],
              ['审批金额', row.approved ? row.approved + ' 元' : ''],
              ['拒绝原因', row.reason],
            ]"
            :key="key"
          >
            <template v-if="value"
              ><dt>{{ key }}</dt>
              <dd>{{ value }}</dd></template
            >
          </template>
        </dl>
        <small
          >来源 · {{ row.file }} · v{{ row.revision }} · {{ row.sheet }} · 第
          {{ row.sourceRow }} 行</small
        >
      </details>
    </div>
    <dialog v-if="choice" ref="dialog" :aria-label="choice.title">
      <div class="between">
        <h2>{{ choice.title }}</h2>
        <button class="link" @click="dialog?.close()" aria-label="关闭选择">
          关闭
        </button>
      </div>
      <template v-if="choice.kind === 'customer'">
        <p>
          已查到
          {{ loans.length }}
          笔申请。可以按客户号或机构区分，也可以直接查看全部。
        </p>
        <button
          v-for="g in groups"
          :key="g.key"
          class="option"
          @click="choose(g.key)"
        >
          <span
            ><strong
              >{{ g.first.name }} ·
              {{
                g.first.customer || "第 " + g.first.sourceRow + " 行"
              }}</strong
            >
            <small
              >{{ g.first.branch }} · 最近申请 {{ g.first.submitted }}</small
            ></span
          >
          <b>{{ g.count }} 笔</b>
        </button>
        <button class="primary all" @click="choose('')">
          查看全部 {{ loans.length }} 笔
        </button>
      </template>
      <form v-else-if="choice.kind === 'clarify'" @submit.prevent="lookup">
        <p>{{ choice.prompt }}</p>
        <input
          v-model="identifier"
          maxlength="500"
          aria-label="补充查询条件"
          placeholder="输入补充信息"
          autofocus
        />
        <button class="primary all" :disabled="busy || !identifier.trim()">
          继续
        </button>
      </form>
      <form v-else-if="choice.kind === 'contract'" @submit.prevent="lookup">
        <p>金额或还款方式都可以单独查询，也可输入合同号、申请编号或客户号。</p>
        <input
          v-model="identifier"
          maxlength="100"
          aria-label="贷款合同查询条件"
          placeholder="例如 5 万元，先息后本"
          autofocus
        />
        <button class="primary all" :disabled="busy || !identifier.trim()">
          查询合同
        </button>
      </form>
      <form v-else-if="choice.kind === 'identifier'" @submit.prevent="lookup">
        <p>填一项即可，默认查询全部时间和状态。</p>
        <input
          v-model="identifier"
          autofocus
          aria-label="姓名、客户号或申请编号"
          placeholder="姓名、客户号或申请编号"
          maxlength="64"
        />
        <button class="primary all" :disabled="busy || !identifier.trim()">
          查询申请
        </button>
      </form>
      <template v-else>
        <button
          v-for="option in choice.options"
          class="option"
          :key="option"
          :disabled="busy"
          @click="
            submit(
              choice.kind === 'record'
                ? (option + '，' + choice.prompt).slice(0, 500)
                : '查询' + option,
            )
          "
        >
          {{ option }}
        </button>
      </template>
    </dialog>
  </div>
</template>
<style scoped>
.answer-controls {
  white-space: normal;
  margin-top: 8px;
}
dialog {
  width: min(450px, 92vw);
  max-height: 85vh;
  overflow: auto;
  border: none;
  padding: 22px;
  border-radius: 16px;
  color: var(--ink);
  box-shadow: 0 18px 55px #102e4133;
}
dialog::backdrop {
  background: #112c4080;
}
dialog p {
  margin: 10px 0 16px;
  color: var(--muted);
  line-height: 1.6;
}
.option,
.all,
dialog input {
  width: 100%;
  font-size: 14px;
}
.option {
  justify-content: space-between;
  text-align: left;
  padding: 12px 14px;
  margin: 5px 0;
}
.option small {
  display: block;
  margin-top: 4px;
}
.option b {
  color: var(--accent);
  white-space: nowrap;
}
.all {
  margin-top: 12px;
  min-height: 42px;
}
.application {
  border: 1px solid var(--line);
  border-radius: 10px;
  background: white;
  margin: 8px 0;
  padding: 12px;
}
.application summary {
  cursor: pointer;
  display: block;
}
.application[open] summary {
  border-bottom: 1px solid var(--line);
  padding-bottom: 8px;
}
.summary-line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 13px;
}
.summary-line strong {
  color: var(--accent);
}
.summary-line b,
.state {
  margin-left: auto;
}
.state {
  background: #f5ede6;
  color: #794516;
  padding: 0 8px;
  border-radius: 5px;
}
.approved {
  background: #e0f4ee;
  color: #07685e;
}
dl {
  display: grid;
  grid-template-columns: auto 1fr;
  gap: 4px 16px;
  font-size: 13px;
}
dt {
  color: var(--muted);
}
dd {
  margin: 0;
}
</style>
