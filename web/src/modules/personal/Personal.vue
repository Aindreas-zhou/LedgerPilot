<script setup lang="ts">
import { ref, onMounted, watch } from 'vue'
import { api, download } from '../../common/http'
import { time, amount } from '../../common/format'
import { useWorkspace } from '../../common/store'
import Badge from '../../common/Badge.vue'
const store = useWorkspace(),
  type = ref('CHECK'),
  clock = ref('08:30'),
  recurrence = ref('DAILY'),
  title = ref(''),
  preview = ref<any>(),
  items = ref<any[]>([])
const page = store.page,
  path = (
    { notices: 'notifications', tasks: 'schedules', reports: 'reports' } as Record<string, string>
  )[page]
const description = ref(''),
  fires = ref<Record<string, any[]>>({})
watch([description, clock, type, title, recurrence, () => store.selected], () => {
  preview.value = null
})
async function history(id: string) {
  fires.value[id] = await api('schedules/' + id + '/fires')
}
async function load() {
  items.value = await api(path)
}
async function create() {
  if (page === 'reports') {
    await api(path, { runId: store.selected, title: title.value || '日终核对报告 · ' + store.run?.day })
  } else {
    preview.value = await api(
      'schedules/preview',
      description.value.trim()
        ? { cronOrText: description.value, scopeId: store.run?.scopeId }
        : {
            title: title.value || '日终检查',
            type: type.value,
            time: clock.value,
            recurrence: recurrence.value,
            scopeId: store.run?.scopeId,
          },
    )
  }
  await load()
}
async function confirm() {
  const { previewId, digest } = preview.value
  await api(path, { previewId, digest })
  preview.value = null
  await load()
}
async function set(item: any, action: string) {
  if (page === 'notices') await api(path + '/' + item.id + '/read', {})
  else await api(path + '/' + item.id, { action }, 'PATCH', item.rev)
  await load()
}
onMounted(load)
</script>
<template>
  <div class="stack">
    <div v-if="page !== 'notices' && store.run" class="card stack">
      <h2>{{ page === 'tasks' ? '创建周期检查' : '从当前快照生成报告' }}</h2>
      <template v-if="page === 'tasks'"
        ><input v-model="description" placeholder="每天 08:30 检查交付，或留空用下面的表单" />
        <small
          >支持一次、每天、每周、每个业务日。可检查交付、检查对账、查询转出本金、生成日终报告或异常提醒。模拟业务日为周一至周五。</small
        ></template
      >
      <div class="row">
        <input
          v-if="!description.trim()"
          class="grow"
          v-model="title"
          placeholder="标题（可选）"
        /><template v-if="page === 'tasks' && !description.trim()">
          <select v-model="type">
            <option value="CHECK">检查</option>
            <option value="QUERY">查询转出本金</option>
            <option value="REPORT">报告</option>
            <option value="ALERT">条件提醒</option>
          </select>
          <select v-model="recurrence">
            <option value="DAILY">每日</option>
            <option value="ONCE">一次</option>
            <option value="WEEKLY">每周</option>
            <option value="BUSINESS_DAY">业务日（模拟周一至周五）</option></select
          ><input type="time" v-model="clock"
        /></template>
        <button class="primary" @click="create">{{ page === 'tasks' ? '预览任务' : '生成报告' }}</button>
      </div>
      <div class="inset" v-if="preview">
        {{ preview.summary.plan.title }} · {{ preview.summary.plan.type }} · {{ store.session?.org }} ·
        {{ time(preview.summary.nextAt) }} · {{ preview.summary.timezone }} ·
        {{ preview.summary.plan.recurrence }} · {{ preview.summary.plan.scopeId.slice(0, 8) }} ·
        仅本人站内通知　<button @click="confirm">确认创建</button>
      </div>
    </div>
    <section class="card stack" v-for="i in items" :key="i.id">
      <template v-if="page === 'notices'"
        ><div class="between">
          <span>{{ i.message }}</span
          ><button v-if="!i.read_at" @click="set(i, 'read')">标记已读</button>
        </div>
        <small>{{ time(i.created_at) }}</small></template
      >
      <template v-else-if="page === 'reports'"
        ><div class="between">
          <h2>{{ i.title }}</h2>
          <Badge :value="i.body.verdict" />
        </div>
        <p>{{ i.body.source }} · v{{ i.body.revision }} · {{ i.body.day }}</p>
        <div class="inset">
          转出本金 {{ amount(i.body.principal) }} 元　净手续费 {{ amount(i.body.fee) }} 元　需关注
          {{ i.body.count }} 项
        </div>
        <div class="row">
          <button @click="download(i.body.id, 'SUMMARY', 'XLSX')">下载汇总</button
          ><a class="link" :href="'/api/v1/reports/' + i.id + '/pdf'" download>下载 PDF</a
          ><button
            @click="
              () => {
                store.selected = i.body.id
                store.page = 'recon'
              }
            "
          >
            原始结果
          </button>
        </div></template
      >
      <template v-else
        ><div class="between">
          <h2>{{ i.title }}</h2>
          <Badge :value="i.state" />
        </div>
        <small>{{ i.body.plan.recurrence }} · {{ i.body.plan.type }} · {{ time(i.body.nextAt) }}</small>
        <div class="row" v-if="['ACTIVE', 'PAUSED'].includes(i.state)">
          <button @click="set(i, i.state === 'ACTIVE' ? 'PAUSE' : 'RESUME')">
            {{ i.state === 'ACTIVE' ? '暂停' : '恢复' }}</button
          ><button @click="set(i, 'CANCEL')">取消任务</button>
        </div>
        <details @toggle="($event.target as HTMLDetailsElement).open && history(i.id)">
          <summary>执行历史</summary>
          <div v-for="f in fires[i.id]" :key="f.scheduled_at" class="list-row">
            {{ time(f.scheduled_at) }} · {{ f.state }} · {{ f.summary }}
          </div>
          <small v-if="!fires[i.id]?.length">暂无执行记录</small>
        </details></template
      >
    </section>
    <p v-if="!items.length" class="card empty">暂无记录</p>
  </div>
</template>
