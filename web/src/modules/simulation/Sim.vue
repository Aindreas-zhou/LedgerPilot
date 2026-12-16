<script setup lang="ts">
import { onMounted, ref, onUnmounted } from 'vue'
import { api } from '../../common/http'
import { useWorkspace } from '../../common/store'
import Badge from '../../common/Badge.vue'
const store = useWorkspace(),
  scope = ref<any[]>([]),
  day = ref('2026-12-14'),
  scenario = ref('B0'),
  busy = ref(false),
  receipt = ref('')
const options = {
  B0: '正常交付',
  F1: '同额重复与遗漏',
  F1_PROOF: '重复与遗漏 · 双侧日志',
  F1_RETRY: '仅有重试日志',
  F1_LATE: '缺件后补齐并调查',
  SWAP: '交换数据库与文件渠道',
  VERIFY_OK: '双渠道一致',
  VERIFY_BLOCK: '必需核查不一致',
  VERIFY_HINT: '可选核查不一致',
  PAIR_SWAP: '同额往来错配',
  DIRECTION: '方向互换',
  SPLIT: '合法分摊',
  SPLIT_BAD: '分摊少一分',
  PARTIAL_REFUND: '退费不足',
  SAME_DAY: '当日全额冲正',
  FAILED_FEE: '收费失败',
  ZERO_FEE: '免手续费',
  BAD_BOOKING: '失败交易仍入账',
  MISSING_HISTORY: '历史覆盖不足',
  PENDING_POST: '过账未到期',
  STALE_POST: '过账观测缺失',
  DUP_ROW: '重复物理主键',
  MISSING: '广州行总账未到',
  DAMAGED: '接口文件控制数错误',
  OMISSION: '单笔接收遗漏',
  WRONG_ACCOUNT: '会计科目错配',
  PEER: '往来对手不匹配',
  UNBALANCED: '借贷不平',
  REF_DUP: '来源重复引用',
  REF_TARGET: '凭证引用错位',
  NO_ANCHOR: '缺少独立来源证据',
  UNPOSTED: '总账未过账',
  REVERSAL: '跨日全额冲正',
  NO_REFUND: '冲正未退费',
  DUP_REVERSAL: '重复冲正',
  GL_AMOUNT: '总账多一分',
}
let timer: number
async function load() {
  scope.value = await api('simulations')
}
async function generate(code: string, parent?: any) {
  busy.value = true
  try {
    const res = await api('simulations', {
      scenario: code,
      bizDay: parent?.day || day.value,
      parentRef: parent?.id,
    })
    receipt.value = '模拟来源已交付 · ' + res.id.slice(0, 8) + '，等待平台自动采集。'
    await load()
  } finally {
    busy.value = false
  }
}
onMounted(async () => {
  await load()
  timer = window.setInterval(load, 6000)
})
onUnmounted(() => clearInterval(timer))
</script>
<template>
  <div class="stack">
    <section class="card stack" v-if="store.who === 'SIM'">
      <h2>生成模拟交付</h2>
      <p class="muted">仅生成隔离来源数据。平台自动判定全机构完整性，无人工核对或重算入口。</p>
      <div class="row">
        <input type="date" v-model="day" /><select class="grow" v-model="scenario">
          <option v-for="(name, k) in options" :key="k" :value="k">{{ k }} · {{ name }}</option>
        </select>
        <button class="primary" @click="generate(scenario)" :disabled="busy">生成演练场景</button>
      </div>
      <small v-if="receipt">{{ receipt }}</small>
    </section>
    <section class="card scroll">
      <table>
        <thead>
          <tr>
            <th>演练域</th>
            <th>场景</th>
            <th>业务日</th>
            <th>状态</th>
            <th>来源操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="r in scope" :key="r.id">
            <td>{{ r.id.slice(0, 8) }}</td>
            <td>{{ r.scenario }}</td>
            <td>{{ r.day }}</td>
            <td><Badge :value="r.state" /></td>
            <td>
              <template v-if="store.who === 'SIM' && r.revision < 2"
                ><button
                  v-if="['MISSING', 'F1_LATE'].includes(r.scenario) && !r.revision"
                  :disabled="busy"
                  @click="generate('LATE', r)"
                >
                  补交缺件
                </button>
                <button
                  v-if="r.scenario.startsWith('F1') && r.state === 'WAITING_DEPENDENCY'"
                  :disabled="busy"
                  @click="generate('LATE_GL', r)"
                >
                  补交总账 v2
                </button>
                <button
                  v-else-if="r.scenario.startsWith('F1') && r.revision === 1"
                  :disabled="busy"
                  @click="generate('WAIT_GL', r)"
                >
                  先交更正接口
                </button>
                <button
                  v-if="
                    (r.scenario.startsWith('F1') && r.revision === 1 && r.state === 'PUBLISHED') ||
                    r.scenario === 'DAMAGED'
                  "
                  :disabled="busy"
                  @click="generate('F2', r)"
                >
                  生成更正交付
                </button></template
              >
            </td>
          </tr>
        </tbody>
      </table>
    </section>
  </div>
</template>
