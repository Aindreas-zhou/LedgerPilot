<script setup lang="ts">
import { ref, onMounted } from "vue";
import { api } from "../../common/http";
import { time } from "../../common/format";
type Notice = {
  id: string;
  message: string;
  created_at: string;
  read_at?: string;
};
const items = ref<Notice[]>([]);
async function load() {
  items.value = await api("notifications");
}
async function read(id: string) {
  await api("notifications/" + id + "/read", {});
  await load();
}
onMounted(load);
</script>
<template>
  <div class="stack">
    <section class="card stack" v-for="i in items" :key="i.id">
      <div class="between">
        <span>{{ i.message }}</span>
        <button v-if="!i.read_at" @click="read(i.id)">标记已读</button>
      </div>
      <small>{{ time(i.created_at) }}</small>
    </section>
    <p v-if="!items.length" class="card empty">暂无消息</p>
  </div>
</template>
