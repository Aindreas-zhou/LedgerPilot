<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { api } from "../../common/http";
import { time } from "../../common/format";
import { useWorkspace } from "../../common/store";
import Badge from "../../common/Badge.vue";
const store = useWorkspace(),
  items = ref<any[]>([]),
  pending = ref<any[]>([]),
  code = ref("LOAN"),
  object = ref("RECEIVABLE"),
  title = ref("借据应收利息");
const daily = new Set([
  "U-HQ-INV",
  "U-SZ",
  "U-GZ",
  "U-KB",
  "U-KB-REVIEW",
  "U-SIM",
]);
const roles: Record<string, string> = {
  "U-HQ-INV": "总行明细",
  "U-SZ": "深圳分行",
  "U-GZ": "广州分行",
  "U-KB": "知识录入",
  "U-KB-REVIEW": "知识审核",
  "U-SIM": "模拟演练",
  "U-AUTH": "权限管理",
  "U-AUDIT": "审计复核",
  "U-OPS": "运维",
  "U-DATA": "数据配置",
  "U-REVIEW": "配置复核",
  "U-EXAM": "验收",
  "U-HQ-SUM": "总行汇总",
  "U-SOURCE": "来源查看",
};
const groups = computed(() => [
  {
    title: "日常账号",
    users: items.value.filter((x) => x.active && daily.has(x.code)),
  },
  {
    title: "后台维护",
    users: items.value.filter((x) => x.active && !daily.has(x.code)),
  },
  { title: "已停用", users: items.value.filter((x) => !x.active) },
]);
const metadata = ref<any[]>([]);
const page = store.page;
const path =
  page === "audit"
    ? "audit"
    : page === "catalog"
      ? "configs"
      : "admin/subjects";
async function load() {
  items.value = await api(path);
  if (page === "catalog") metadata.value = await api("sources/SIM/metadata");
  if (page === "permissions") pending.value = await api("admin/changes");
}
async function submit() {
  await api("configs", {
    systemCode: code.value,
    objectCode: object.value,
    title: title.value,
    fields: ["loanToken", "period", "item", "org", "day", "interestFen"],
    metric: "interestFen",
    grain: ["loanToken", "period", "item"],
  });
  await load();
}
async function review(i: any) {
  const reason = window.prompt("填写审核意见");
  if (!reason) return;
  await api(
    (page === "catalog" ? "configs" : "admin/changes") + "/" + i.id + "/review",
    { decision: "PUBLISHED", reason },
    "POST",
    i.rev,
  );
  await load();
}
async function propose(s: any) {
  const reason = window.prompt("请说明变更原因，须另一人核准");
  if (!reason) return;
  await api("admin/changes", { user: s.code, active: !s.active, reason });
  await load();
}
onMounted(load);
</script>
<template>
  <div class="card stack">
    <template v-if="page === 'catalog'"
      ><h2>业务对象与字段描述</h2>
      <div class="inset">
        CORE · 行内转账、手续费、冲正及对应分录<br />LOAN ·
        放款、还本、付息及对应分录<br />GL · 接收回执、过账凭证行和来源分摊
      </div>
      <details>
        <summary>查看模拟来源表及文件字段</summary>
        <div class="list-row" v-for="m in metadata" :key="m.name">
          <strong>{{ m.name }}</strong>
          <div>
            {{ m.description }} · 主键 {{ m.key }}
            <p>{{ m.fields }}</p>
          </div>
        </div>
      </details>
      <template v-if="store.who === 'DATA'"
        ><h3>登记应收对象 · 隔离样例</h3>
        <div class="row">
          <input v-model="code" /><input v-model="object" /><input
            class="grow"
            v-model="title"
          /><button class="primary" @click="submit">验证并送审</button>
        </div>
        <small
          >按借据、期次和项目唯一，按机构和日期汇总应收利息（分）。</small
        ></template
      >
      <div class="list-row" v-for="i in items" :key="i.id">
        <div class="grow">
          <strong>{{ i.title }}</strong>
          <p>{{ i.body.fields.join(" · ") }}</p>
        </div>
        <Badge :value="i.state" />
        <button
          v-if="i.state === 'PENDING' && store.who === 'REVIEW'"
          @click="review(i)"
        >
          审核发布
        </button>
      </div></template
    >
    <template v-if="page === 'permissions'"
      ><h2>模拟身份授权</h2>
      <section v-for="group in groups" :key="group.title">
        <h3>{{ group.title }} · {{ group.users.length }}</h3>
        <div v-for="s in group.users" :key="s.code" class="list-row">
          <strong class="grow">{{ roles[s.code] }}　{{ s.code }}</strong
          ><span>{{ s.active ? "已启用" : "已停用" }}</span
          ><small>授权版本 {{ s.epoch }}</small
          ><button
            v-if="
              store.who === 'AUTH' && !['U-AUDIT', 'U-AUTH'].includes(s.code)
            "
            @click="propose(s)"
          >
            申请{{ s.active ? "停用" : "启用" }}
          </button>
        </div>
      </section>
      <h3>授权变更记录</h3>
      <div class="list-row" v-for="i in pending" :key="i.id">
        <span class="grow">{{ i.title }} · {{ i.body.reason }}</span
        ><Badge :value="i.state" /><button
          v-if="store.who === 'AUDIT' && i.state === 'PENDING'"
          @click="review(i)"
        >
          复核
        </button>
      </div></template
    >
    <div class="scroll" v-if="page === 'audit'">
      <table>
        <thead>
          <tr>
            <th>操作时间</th>
            <th>主体</th>
            <th>动作</th>
            <th>目标</th>
            <th>结果</th>
            <th>跟踪号</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="i in items" :key="i.id">
            <td>{{ time(i.created_at) }}</td>
            <td>{{ i.actor }}</td>
            <td>{{ i.action }}</td>
            <td>{{ i.target }}</td>
            <td>{{ i.decision }}</td>
            <td>{{ i.trace }}</td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>
