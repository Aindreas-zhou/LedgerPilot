<script setup lang="ts">
import { ref, onMounted, nextTick } from "vue";
import { api } from "../../common/http";
import type { MemoryUpdate } from "./session";
const props = defineProps<{ item: MemoryUpdate; auto: boolean }>();
const emit = defineEmits<{ opened: []; changed: [] }>();
const busy = ref(false);
const dialog = ref<HTMLDialogElement>();
onMounted(async () => {
  if (!props.auto || props.item.state !== "PENDING") return;
  await nextTick();
  if (dialog.value?.isConnected) {
    dialog.value.showModal();
    emit("opened");
  }
});
async function handle(keep: boolean) {
  if (busy.value) return;
  busy.value = true;
  try {
    const path = "memories/" + props.item.id;
    if (keep) await api(path + "/confirm", {}, "POST", props.item.rev);
    else await api(path, undefined, "DELETE", props.item.rev);
    dialog.value?.close();
    emit("changed");
  } finally {
    busy.value = false;
  }
}
</script>
<template>
  <section class="receipt">
    <div class="between">
      <strong
        >{{
          item.state === "PENDING"
            ? "等待确认"
            : item.category === "summary"
              ? "已加入长期记忆"
              : "已记入个人偏好"
        }}
        · {{ item.title }}</strong
      >
      <button
        class="link"
        v-if="item.state === 'PENDING'"
        @click="dialog?.showModal()"
      >
        核对摘要
      </button>
      <button class="link" v-else :disabled="busy" @click="handle(false)">
        忘记这条
      </button>
    </div>
    <p>{{ item.content }}</p>
    <dialog ref="dialog" aria-label="确认工作摘要">
      <h2>加入长期记忆？</h2>
      <p>{{ item.content }}</p>
      <small>仅自己可见。确认后可在其他会话中引用，有效期 90 天。</small>
      <div class="row">
        <button :disabled="busy" @click="dialog?.close()">稍后再说</button>
        <button :disabled="busy" class="danger" @click="handle(false)">
          不保存
        </button>
        <button :disabled="busy" class="primary" @click="handle(true)">
          确认保存
        </button>
      </div>
    </dialog>
  </section>
</template>
<style scoped>
.receipt {
  border-left: 3px solid var(--accent);
  margin: 10px 0;
  background: white;
  padding: 8px 14px;
  font-size: 13px;
  white-space: normal;
  border-radius: 6px;
}
.receipt strong {
  color: var(--accent);
}
dialog {
  border: none;
  border-radius: 14px;
  padding: 24px;
  width: min(460px, 92vw);
  color: var(--ink);
  line-height: 1.7;
  box-shadow: 0 12px 46px #132a4433;
}
dialog::backdrop {
  background: #152a3f77;
}
dialog p {
  margin: 14px 0;
  white-space: pre-line;
}
dialog .row {
  justify-content: flex-end;
  margin-top: 20px;
}
</style>
