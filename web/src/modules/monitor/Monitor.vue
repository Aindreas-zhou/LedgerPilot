<script setup lang="ts">
import { ref, onMounted, onUnmounted, computed } from 'vue'
import { api } from '../../common/http'
import { label, time } from '../../common/format'
import { useWorkspace } from '../../common/store'
import Badge from '../../common/Badge.vue'
const store = useWorkspace(),
  data = ref<any>(),
  items = ref<any[]>([]),
  selected = ref('')
const filter = ref(''),
  day = ref(''),
  status = ref('')
const filtered = computed(() =>
  (data.value?.scopes || []).filter(
    (r: any) =>
      (!day.value || r.day === day.value) &&
      (!status.value || r.state === status.value) &&
      r.id.includes(filter.value.trim()),
  ),
)
const source = ref(''),
  org = ref('')
const packets = computed(() =>
  items.value.filter(
    (r) => (!source.value || r.source === source.value) && (!org.value || r.org === org.value),
  ),
)
async function changeCollection() {
  const enabled = data.value.health.status !== 'PAUSED'
  const reason = window.prompt(
    enabled ? '将暂停后续模拟数据采集。请填写原因' : '请填写恢复日常采集的原因',
  )
  if (!reason?.trim()) return
  await api('sources/SIM/' + (enabled ? 'pause' : 'enable'), { reason })
  await load()
}
let timer: number
async function load() {
  data.value = await api('monitor/signals')
  if (selected.value) await open(selected.value)
}
async function open(id: string) {
  selected.value = id
  items.value = await api('deliveries?scopeId=' + id)
}
onMounted(async () => {
  await load()
  timer = window.setInterval(load, 12000)
})
onUnmounted(() => clearInterval(timer))
</script>
<template>
  <div v-if="data" class="stack">
    <section class="banner between">
      <div>
        <h2>来源信号 · CORE / ACC / GL</h2>
        <p>最近观测 {{ time(data.health.observedAt) }} · 仅反映已接入的交付与采集信号</p>
      </div>
      <div class="row">
        <Badge :value="data.health.status" />
        <button v-if="store.who === 'OPS'" @click="changeCollection">
          {{ data.health.status === 'PAUSED' ? '恢复采集' : '暂停采集' }}
        </button>
      </div>
    </section>
    <section v-if="data.signals.length" class="card">
      <h2>活动告警 · {{ data.signals.length }}</h2>
      <div v-for="a in data.signals.slice(0, 4)" :key="a.id" class="list-row">
        <Badge :value="a.signal" /><span class="grow"
          >{{ a.scope_id.slice(0, 8) }} · 观测 {{ a.occurrences }} 次</span
        ><small>首次 {{ time(a.opened_at) }}</small>
      </div>
    </section>
    <div class="card">
      <h2 class="tabletitle">全机构交付状态</h2>
      <div class="row">
        <input v-model="day" type="date" aria-label="业务日" /><input
          v-model="filter"
          placeholder="演练域编号"
        />
        <select v-model="status">
          <option value="">全部状态</option>
          <option
            v-for="s in ['PUBLISHED', 'WAITING_DATA', 'WAITING_DEPENDENCY', 'BLOCKED_INPUT']"
            :key="s"
            :value="s"
          >
            {{ label(s) }}
          </option>
        </select>
        <button
          @click="
            () => {
              status = ''
              day = ''
              filter = ''
            }
          "
        >
          清空筛选
        </button>
      </div>
      <p v-if="!filtered.length" class="empty">近期交付中没有匹配记录</p>
      <div class="scroll">
        <table>
          <thead>
            <tr>
              <th>演练域</th>
              <th>业务日</th>
              <th>当前发布版</th>
              <th>状态</th>
              <th>说明</th>
              <th></th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="s in filtered" :key="s.id" :class="{ chosen: selected === s.id }">
              <td>{{ s.id.slice(0, 8) }}</td>
              <td>{{ s.day }}</td>
              <td>{{ s.revision || '—' }}</td>
              <td><Badge :value="s.state" /></td>
              <td>{{ s.reason || '完整快照已发布' }}</td>
              <td>
                <button v-if="store.detail || store.who === 'OPS'" class="link" @click="open(s.id)">
                  交付明细
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
    <section v-if="selected" class="card">
      <h2 class="tabletitle">包清单 · {{ selected.slice(0, 8) }}</h2>
      <div class="row">
        <select v-model="source">
          <option value="">全部来源</option>
          <option v-for="s in ['CORE', 'ACC', 'GL']" :key="s">{{ s }}</option>
        </select>
        <select v-if="store.who === 'OPS' || store.who === 'HQ-INV'" v-model="org">
          <option value="">全部机构</option>
          <option value="SZ">深圳</option>
          <option value="GZ">广州</option>
        </select>
      </div>
      <div class="scroll">
        <table>
          <thead>
            <tr>
              <th>来源</th>
              <th>机构</th>
              <th>版本</th>
              <th>声明行数</th>
              <th>接收时间</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="i in packets" :key="i.digest">
              <td>{{ i.source }}</td>
              <td>{{ label(i.org) }}</td>
              <td>v{{ i.revision }}</td>
              <td>{{ i.declared_n }}</td>
              <td>{{ time(i.received_at) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
  </div>
</template>
