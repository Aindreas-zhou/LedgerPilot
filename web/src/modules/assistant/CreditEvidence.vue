<script setup lang="ts">
import type { Evidence } from "./session";
defineProps<{ rows: Evidence[]; references: string[] }>();
</script>
<template>
  <details class="evidence">
    <summary>查看信贷依据 · 共 {{ rows.length }} 条记录</summary>
    <article v-for="row in rows" :key="row.ref">
      <div class="between">
        <strong>{{ row.sheet }} · {{ row.contract || row.application }}</strong>
        <small v-if="references.includes(row.ref)" class="cited"
          >回答已引用</small
        >
      </div>
      <template v-if="row.tool === 'approvals'">
        <p>{{ row.node }} · {{ row.decision }} · {{ row.time }}</p>
        <p>{{ row.opinion || "未记录审批意见" }}</p>
      </template>
      <template v-else-if="row.tool === 'contracts'">
        <p>
          合同金额 {{ row.amount }} 元 · {{ row.method }} · {{ row.status }}
        </p>
        <p>
          <span v-if="row.term">期限 {{ row.term }} 个月　</span
          ><span v-if="row.rate">年利率 {{ row.rate }}%　</span>{{ row.branch }}
        </p>
        <p>
          关联申请 {{ row.application }}
          <span v-if="row.start"> · {{ row.start }} 至 {{ row.due }}</span>
        </p>
      </template>
      <template v-else>
        <p>{{ row.name }} · {{ row.product }} · {{ row.status }}</p>
        <p>
          申请 {{ row.amount }} 元
          <span v-if="row.approved"> · 核定 {{ row.approved }} 元</span>
        </p>
      </template>
      <small
        >{{ row.file }} · v{{ row.revision }} · {{ row.sheet }} · 第
        {{ row.sourceRow }} 行</small
      >
    </article>
  </details>
</template>
<style scoped>
.evidence {
  margin: 8px 0;
  max-width: 96%;
  overflow-wrap: anywhere;
}
.evidence summary {
  color: var(--accent);
  cursor: pointer;
  font-weight: 500;
}
article {
  margin: 8px 0;
  border: 1px solid var(--line);
  border-radius: 8px;
  padding: 12px 16px;
  line-height: 1.8;
}
.cited {
  color: var(--accent);
  background: #e5f4ef;
  padding: 1px 7px;
  border-radius: 5px;
}
</style>
