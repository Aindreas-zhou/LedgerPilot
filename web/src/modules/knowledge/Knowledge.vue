<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from "vue";
import {
  Search,
  Plus,
  ArrowRight,
  Document,
  Grid,
  Reading,
} from "@element-plus/icons-vue";
import { ElMessage } from "element-plus";
import { api } from "../../common/http";
import { useWorkspace } from "../../common/store";
import DocumentReader from "./DocumentReader.vue";
import KnowledgeDraft from "./KnowledgeDraft.vue";
import {
  type DocumentRow,
  displayTitle,
  formatOf,
  isSheet,
  indexNames,
  scopeNames,
  snippet,
  stateNames,
  today,
} from "./library";
const store = useWorkspace();
const catalog = ref<DocumentRow[]>([]),
  hits = ref<DocumentRow[]>(),
  opened = ref<DocumentRow>();
const drafting = ref(false),
  loading = ref(false),
  failed = ref(false),
  term = ref(""),
  date = ref(today()),
  scope = ref(""),
  kind = ref(""),
  state = ref(""),
  page = ref(1);
const editor = store.who === "KB",
  reviewer = store.who === "KB-REVIEW";
const pageSize = 8;
let searching = false;
let generation = 0,
  timer: number | undefined;
const filtered = computed(() => {
  const q = term.value.trim().toLowerCase();
  return (hits.value || catalog.value).filter(
    (d) =>
      (!scope.value || scope.value === d.scope) &&
      (!state.value || state.value === d.state) &&
      (!kind.value || (kind.value === "sheet" ? isSheet(d) : !isSheet(d))) &&
      (hits.value ||
        !q ||
        d.title.toLowerCase().includes(q) ||
        d.body.content.toLowerCase().includes(q)),
  );
});
const pageRows = computed(() =>
  filtered.value.slice((page.value - 1) * pageSize, page.value * pageSize),
);
const pending = computed(
  () => catalog.value.filter((d) => d.state === "PENDING").length,
);
const choices = computed(() =>
  Array.from(new Set(catalog.value.map((d) => d.scope))),
);
function reset() {
  term.value = "";
  kind.value = "";
  scope.value = "";
  state.value = "";
  date.value = today();
  hits.value = undefined;
  page.value = 1;
}
watch([scope, state, kind], () => (page.value = 1));
watch(
  [term, date],
  () => {
    hits.value = undefined;
    page.value = 1;
    if (searching) {
      searching = false;
      generation++;
      loading.value = false;
    }
  },
  { flush: "sync" },
);
async function load(silent = false) {
  const id = ++generation;
  clearTimeout(timer);
  if (!silent) loading.value = true;
  try {
    const list = await api<DocumentRow[]>("knowledge/versions");
    if (id !== generation) return;
    catalog.value = list.sort(
      (a, b) =>
        Number(b.state === "PENDING") - Number(a.state === "PENDING") ||
        b.updatedAt.localeCompare(a.updatedAt),
    );
    failed.value = false;
    if (
      list.some(
        (d) =>
          ["QUEUED", "RUNNING"].includes(d.body.indexState || "") ||
          d.body.workbookState === "QUEUED",
      )
    )
      timer = window.setTimeout(() => load(true), 4500);
  } catch {
    if (id === generation) failed.value = true;
  } finally {
    if (id === generation) loading.value = false;
  }
}
async function search() {
  if (!term.value.trim() || !store.detail || loading.value) return;
  clearTimeout(timer);
  const id = ++generation;
  searching = true;
  loading.value = true;
  try {
    const result = await api<DocumentRow[]>("knowledge/search", {
      question: term.value.trim(),
      asOf: date.value || null,
    });
    if (generation === id) {
      hits.value = result;
      page.value = 1;
    }
  } finally {
    if (id === generation) {
      loading.value = false;
      searching = false;
    }
  }
}
async function saved(message: string) {
  opened.value = undefined;
  drafting.value = false;
  reset();
  ElMessage.success(message);
  await load();
}
onMounted(() => load());
onUnmounted(() => {
  generation++;
  clearTimeout(timer);
});
</script>
<template>
  <div class="library">
    <section class="kb-search">
      <div class="between">
        <div>
          <h2>
            {{
              editor
                ? "维护知识文档"
                : reviewer
                  ? "审核与发布"
                  : "查找制度与业务资料"
            }}
          </h2>
          <p>
            {{
              store.detail
                ? "输入关键词筛选目录，或用完整问题检索相关段落。打开文档后可针对本文提问。"
                : editor
                  ? "上传或填写正文，核对适用范围和有效期后提交审核。"
                  : "打开文档核对内容、范围和生效日期，再填写审核意见。"
            }}
          </p>
        </div>
        <button class="primary" v-if="editor" @click="drafting = true">
          <Plus />新建文档
        </button>
      </div>
      <form @submit.prevent="search">
        <label class="lookup"
          ><Search class="icon" /><input
            type="search"
            aria-label="搜索知识库"
            v-model="term"
            maxlength="500"
            :placeholder="
              store.detail
                ? '搜索标题、正文，试试「差旅报销有哪些要求？」'
                : '搜索标题或正文'
            "
        /></label>
        <template v-if="store.detail">
          <label class="date"
            >适用日期<input
              type="date"
              v-model="date"
              aria-label="检索适用日期"
          /></label>
          <button class="primary" :disabled="loading || !term.trim()">
            语义检索
          </button>
        </template>
      </form>
      <small v-if="store.detail && date && date !== today()"
        >适用日期仅用于语义检索。目录显示当前有效文档。</small
      >
    </section>
    <section class="catalog">
      <div class="toolbar">
        <div class="kinds">
          <button
            v-for="(v, k) in { '': '全部', doc: '文档', sheet: '表格' }"
            :key="k"
            @click="kind = k"
            :class="{ current: kind === k }"
          >
            {{ v }}
          </button>
        </div>
        <select v-if="!store.detail" aria-label="发布状态" v-model="state">
          <option value="">全部状态</option>
          <option v-for="(s, k) in stateNames" :key="k" :value="k">
            {{ s }}{{ k === "PENDING" ? "（" + pending + "）" : "" }}
          </option>
        </select>
        <select v-if="choices.length > 1" aria-label="共享范围" v-model="scope">
          <option value="">全部范围</option>
          <option v-for="s in choices" :key="s" :value="s">
            {{ scopeNames[s] }}
          </option>
        </select>
        <button
          class="link"
          v-if="term || kind || scope || state || date !== today()"
          @click="reset"
        >
          重置
        </button>
      </div>
      <div class="list-info">
        <span
          >{{
            hits ? "语义检索结果 · 按相关度" : term ? "关键词匹配" : "文档目录"
          }}　{{ filtered.length }} 份</span
        ><span v-if="!store.detail">待审核 {{ pending }} 份</span
        ><span v-else-if="hits">适用日期 {{ date || today() }}</span>
      </div>
      <div class="empty" v-if="loading" role="status">
        {{ term ? "正在检索相关段落…" : "正在读取文档目录…" }}
      </div>
      <div class="empty" v-else-if="failed">
        文档目录暂不可用　<button @click="load()">重新加载</button>
      </div>
      <template v-else>
        <button
          v-for="d in pageRows"
          :key="d.id"
          class="doc-row"
          @click="opened = d"
        >
          <span class="file" :class="{ sheet: isSheet(d) }"
            ><component
              :is="
                isSheet(d) ? Grid : d.kind === 'EXPERIENCE' ? Reading : Document
              "
            />{{ formatOf(d) }}</span
          >
          <span class="body">
            <strong>{{ displayTitle(d) }}</strong>
            <span class="excerpt">{{ snippet(d) }}</span>
            <small
              >{{ scopeNames[d.scope] }}　·　v{{ d.rev }}　·　{{
                d.body.validFrom
              }}
              生效{{ d.body.validTo ? " 至 " + d.body.validTo + " 前" : ""
              }}<template v-if="d.body.locator"
                >　·　命中 {{ d.body.locator }}</template
              ></small
            >
          </span>
          <span class="state"
            ><span
              :class="{
                live: d.state === 'PUBLISHED',
                pending: d.state === 'PENDING',
              }"
              >{{ stateNames[d.state] || d.state }}</span
            >
            <small v-if="d.body.workbookState">{{
              d.body.workbookState === "READY" ? "工作表已入库" : "工作表导入中"
            }}</small>
            <small
              v-if="
                d.body.indexState &&
                (!store.detail || d.body.indexState !== 'READY')
              "
              >{{ indexNames[d.body.indexState] }}</small
            >
          </span>
          <ArrowRight />
        </button>
        <p class="empty" v-if="!pageRows.length">
          {{
            term && !hits && store.detail
              ? "没有逐字匹配的文档。可以点击「语义检索」按含义查找。"
              : "没有符合当前条件的资料。"
          }}
        </p>
      </template>
      <div class="pager" v-if="filtered.length > pageSize">
        <button :disabled="page === 1" @click="page--">上一页</button
        >{{ page }} / {{ Math.ceil(filtered.length / pageSize)
        }}<button
          :disabled="page * pageSize >= filtered.length"
          @click="page++"
        >
          下一页
        </button>
      </div>
    </section>
    <DocumentReader
      v-if="opened"
      :doc="opened"
      :as-of="hits && date ? date : today()"
      :term="term.trim()"
      @close="opened = undefined"
      @reviewed="saved('审核结果已保存')"
    />
    <KnowledgeDraft
      v-if="drafting"
      @close="drafting = false"
      @submitted="saved('已提交审核')"
    />
  </div>
</template>
<style>
.kb-dialog {
  border: 1px solid #d9e6e9;
  border-radius: 16px;
  box-shadow: 0 24px 80px #0e2b4145;
  color: var(--ink);
  max-height: 93vh;
}
.kb-dialog::backdrop {
  background: #0b263c73;
}
</style>
<style scoped>
.library {
  display: grid;
  gap: 20px;
  grid-template-columns: minmax(0, 1fr);
}
.kb-search,
.catalog {
  background: white;
  border: 1px solid #dce6eb;
  border-radius: 14px;
}
.kb-search {
  padding: 24px 28px;
  background: linear-gradient(104deg, #effaf7, #f7fafa);
  border-color: #cee5df;
}
.kb-search h2 {
  font-size: 19px;
}
.kb-search p {
  font-size: 13px;
  color: #516a76;
  margin-top: 5px;
}
.kb-search form,
.lookup,
.date,
.toolbar,
.kinds,
.list-info,
.pager {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}
form {
  margin: 16px 0 0;
}
.lookup,
.date {
  flex-direction: row;
  color: #506979;
  border-radius: 8px;
  padding: 0 12px;
  background: white;
  border: 1px solid #cedee2;
  flex-wrap: nowrap;
}
.lookup {
  flex: 1;
  min-width: 200px;
}
.lookup input,
.date input {
  border: 0;
  padding: 0;
  min-width: 0;
  background: transparent;
  outline: none;
}
.lookup input {
  flex: 1;
  font-size: 14px;
}
.lookup:focus-within,
.date:focus-within {
  outline: 2px solid #94c6bd;
}
form input,
form button {
  min-height: 42px;
}
.catalog {
  overflow: hidden;
}
.toolbar {
  padding: 12px 24px;
  border-bottom: 1px solid var(--line);
}
.kinds {
  margin-right: auto;
  gap: 5px;
}
.kinds button {
  border: 0;
  font-size: 14px;
  color: #526a7b;
}
.kinds .current {
  background: #e3f3f0;
  color: #00695e;
  font-weight: 600;
}
.list-info,
.pager {
  justify-content: space-between;
  font-size: 13px;
  color: #5c7483;
  padding: 13px 26px;
  background: #f8fafb;
}
.pager {
  justify-content: center;
}
.doc-row {
  display: grid;
  width: 100%;
  grid-template-columns: 54px minmax(0, 1fr) auto 18px;
  gap: 19px;
  text-align: left;
  border: 0;
  border-radius: 0;
  border-top: 1px solid #e5ecef;
  padding: 22px 26px;
  white-space: normal;
  font-weight: 400;
}
.doc-row:hover {
  background: #f5fbfa;
}
.file {
  font-size: 10px;
  font-weight: 650;
  color: #265d9d;
  background: #edf4ff;
  border-radius: 10px;
  display: grid;
  justify-items: center;
  gap: 6px;
  padding: 11px 0;
  align-self: start;
}
.file svg {
  width: 24px;
  height: 24px;
}
.file.sheet {
  color: #10734c;
  background: #e4f6ed;
}
.body,
.state {
  display: grid;
  min-width: 0;
  gap: 8px;
}
.body strong {
  font-size: 16px;
  overflow-wrap: anywhere;
}
.excerpt {
  color: #526979;
  font-size: 13px;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.state {
  justify-items: end;
}
.state span {
  background: #eff2f4;
  color: #456;
  padding: 4px 9px;
  border-radius: 6px;
  font-size: 12px;
}
.state .live {
  background: #eaf7f3;
  color: #116b58;
}
.state .pending {
  background: #fff4e0;
  color: #875811;
}
.doc-row > svg {
  color: #728993;
}
@media (max-width: 850px) {
  .kb-search,
  .toolbar,
  .list-info {
    padding: 14px;
  }
  .doc-row {
    padding: 16px 12px;
    grid-template-columns: 42px minmax(0, 1fr) auto;
    gap: 10px;
  }
  .doc-row > svg,
  .state small {
    display: none;
  }
  .lookup {
    flex-basis: 100%;
  }
  .date {
    flex: 1;
    gap: 6px;
  }
  .body strong {
    font-size: 14px;
  }
  .body small {
    line-height: 1.6;
  }
  .state span {
    padding: 4px;
  }
}
</style>
