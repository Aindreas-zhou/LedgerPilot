<script setup lang="ts">
import { ref } from "vue";
import { useWorkspace } from "../../common/store";
const store = useWorkspace();
const user = ref("U-HQ-INV"),
  password = ref(""),
  busy = ref(false);
async function login() {
  busy.value = true;
  try {
    await store.login({ user: user.value.trim(), password: password.value });
  } catch {
    password.value = "";
  } finally {
    busy.value = false;
  }
}
</script>
<template>
  <div class="login-page">
    <section class="login-art">
      <div class="brand"><b class="mark"></b>LedgerPilot</div>
      <div class="intro">
        <span class="kicker">LEDGERPILOT AI</span>
        <h1>企业 AI 智能助手</h1>
        <p>查看系统运行情况，追问异常原因，查阅企业知识。</p>
      </div>
      <div class="blueprint">
        <span
          v-for="n in 17"
          :key="n"
          :style="{ height: 16 + ((n * 17) % 61) + '%' }"
        ></span>
      </div>
      <small>SIM / 独立演练环境</small>
    </section>
    <form class="signin" @submit.prevent="login">
      <span class="kicker">LEDGERPILOT</span>
      <h1>登录工作台</h1>
      <p class="muted">使用分配给你的演练账号。</p>
      <label
        >用户编号<input v-model="user" required autocomplete="username"
      /></label>
      <label
        >密码<input
          v-model="password"
          type="password"
          required
          autocomplete="current-password"
          placeholder="请输入密码"
      /></label>
      <button class="primary" :disabled="busy">
        {{ busy ? "正在登录…" : "登录" }}
      </button>
      <small>只读业务访问 · 操作留痕</small>
    </form>
  </div>
</template>
