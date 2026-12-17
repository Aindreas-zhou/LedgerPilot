<script setup lang="ts">
import { computed, ref, onMounted } from "vue";
import {
  ArrowRight,
  DocumentChecked,
  Connection,
  ChatDotRound,
  Files,
} from "@element-plus/icons-vue";
import { api, download } from "../../common/http";
import { amount, label, time } from "../../common/format";
import { useWorkspace } from "../../common/store";
import Badge from "../../common/Badge.vue";
const store = useWorkspace();
const notices = ref<any[]>([]);
const stats = computed(() => {
  const r = store.run;
  return r
    ? [
        ["转出本金", amount(r.principal), "成功转账 · 元"],
        ["转入本金", amount(r.incoming), "按转入机构归属 · 元"],
        ["净手续费", amount(r.fee), "成功收费减退费 · 元"],
        [
          "涉及本金",
          amount(r.affectedFen),
          r.affectedCount + " 笔受影响交易 · 元",
        ],
      ]
    : [];
});
const links = [
  ["账务核对", "比较预期与实际记录", "recon", DocumentChecked],
  ["智能助手", "查询指标和业务规范", "assistant", ChatDotRound],
  ["运行监测", "定位日间与日终异常", "monitor", Connection],
  ["报告中心", "查看并生成对账报告", "reports", Files],
] as const;
onMounted(async () => {
  notices.value = await api("notifications");
});
</script>
<template>
  <div class="stack" v-if="store.run">
    <section class="banner between" :class="{ warn: store.run.count }">
      <div>
        <div class="row">
          <Badge :value="store.run.verdict" />
          <h2>日终账务核对 · {{ store.run.day }}</h2>
        </div>
        <p>
          {{
            store.run.verdict === "UNVERIFIABLE"
              ? "独立依据不足，当前范围无法完整验证。"
              : store.run.count
                ? "发现 " +
                  store.run.count +
                  " 项需关注的核对结果，查看差异和来源依据。"
                : "当前授权范围内未发现差异。"
          }}
          {{
            store.run.state !== "PUBLISHED" ? "当前查看的是上次完整结果。" : ""
          }}
        </p>
      </div>
      <button class="primary" @click="store.page = 'recon'">
        查看核对结果 <ArrowRight />
      </button>
    </section>
    <div class="grid">
      <div v-for="s in stats" :key="s[0]" class="card">
        <div class="muted">{{ s[0] }}</div>
        <div class="metric">{{ s[1] }}</div>
        <small>{{ s[2] }}</small>
      </div>
    </div>
    <div class="split">
      <section class="card">
        <div class="between tabletitle">
          <h2>最近核对批次</h2>
          <button class="link" @click="download(store.selected, 'SUMMARY')">
            导出当前汇总
          </button>
        </div>
        <div class="scroll">
          <table>
            <thead>
              <tr>
                <th>业务日</th>
                <th>快照 / 版本</th>
                <th>关注项</th>
                <th>结论</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="r in store.runs.slice(0, 6)"
                :key="r.id"
                :class="{ chosen: r.id === store.selected }"
              >
                <td>{{ r.day }}</td>
                <td>{{ r.id.slice(0, 6) }} · v{{ r.revision }}</td>
                <td>{{ r.count }}</td>
                <td><Badge :value="r.verdict" /></td>
                <td>
                  <button
                    class="link"
                    @click="
                      () => {
                        store.selected = r.id;
                        store.page = 'recon';
                      }
                    "
                  >
                    详情
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <p class="muted" style="margin-top: 17px">
          P-ALL · 核心、贷款、总账 · {{ label(store.session!.org) }}
        </p>
      </section>
      <section class="card">
        <h2>常用操作</h2>
        <div
          class="list-row"
          v-for="[t, d, page, icon] in links.filter(
            (item) => item[2] !== 'monitor' || store.detail,
          )"
          :key="page"
        >
          <component :is="icon" style="width: 21px; color: #13766e" />
          <div class="grow">
            <strong>{{ t }}</strong
            ><small>{{ d }}</small>
          </div>
          <button class="link" :aria-label="t" @click="store.page = page">
            <ArrowRight />
          </button>
        </div>
      </section>
    </div>
    <section class="card">
      <div class="between">
        <h2>近期提醒</h2>
        <button class="link" @click="store.page = 'notices'">全部消息</button>
      </div>
      <div class="list-row" v-for="n in notices.slice(0, 3)" :key="n.id">
        <span class="step">{{ n.read_at ? "已读" : "未读" }}</span
        ><span class="grow">{{ n.message }}</span
        ><small>{{ time(n.created_at) }}</small>
      </div>
      <p v-if="!notices.length" class="empty">暂无提醒</p>
    </section>
  </div>
  <div class="card empty" v-else>
    尚未发布完整日终结果。请使用模拟演练账号生成业务日数据。<button
      v-if="store.detail"
      class="link"
      @click="store.page = 'monitor'"
    >
      查看运行监测
    </button>
  </div>
</template>
