import { defineStore } from "pinia";
import { computed, ref } from "vue";
import { api } from "../../common/http";

type Issue = { key: string; code: string; rule: string };
export type Loan = {
  version: string;
  revision: number;
  file: string;
  sheet: string;
  sourceRow: number;
  customer: string;
  name: string;
  application: string;
  product: string;
  amount: string;
  submitted: string;
  status: string;
  branch: string;
  channel: string;
  term: string;
  purpose: string;
  reason: string;
  approved: string;
};
export type Evidence = {
  ref: string;
  tool: "applications" | "contracts" | "approvals";
  file: string;
  revision: number;
  sheet: string;
  sourceRow: number;
  application: string;
  contract?: string;
  version: string;
  customer?: string;
  name?: string;
  product?: string;
  amount?: string;
  approved?: string;
  method?: string;
  term?: string;
  rate?: string;
  branch?: string;
  status?: string;
  start?: string;
  due?: string;
  node?: string;
  opinion?: string;
  decision?: string;
  time?: string;
};
export type Choice = {
  kind:
    | "customer"
    | "identifier"
    | "metric"
    | "clarify"
    | "contract"
    | "record";
  prompt?: string;
  title: string;
  options?: string[];
};
export type MemoryUpdate = {
  id: string;
  rev: number;
  title: string;
  content: string;
  state: string;
  category: string;
  origin: string;
};
type Message = {
  id: string;
  body: {
    question: string;
    answer: string;
    memoryUpdates?: MemoryUpdate[];
    memoryTitles?: string[];
    recalledMemories?: string[];
    memoryModel?: string;
    memoryRequestId?: string;
    learningUnavailable?: boolean;
    pastChat?: string;
    dataLabel?: string;
    applications?: Loan[];
    choice?: Choice;
    issues?: Issue[];
    taskId?: string;
    runId?: string;
    toolSteps?: string[];
    workbookSource?: {
      file: string;
      sheet: string;
      assetId: string;
      sheetNo: number;
    };
    intentModel?: string;
    intentRequestId?: string;
    replyModel?: string;
    replyRequestId?: string;
    operationEvidence?: string[];
    reactSteps?: { label: string; count: number; requestId: string }[];
    loanEvidence?: Evidence[];
    loanRefs?: string[];
    replyMode?: string;
    rag?: {
      model?: string;
      requestId?: string;
      retrievalMs?: number;
      generationMs?: number;
      evidenceCount?: number;
      parentCount?: number;
      retrievalMode?: string;
      ranker?: string;
      contextTurns?: number;
    };
    knowledgeEvidence?: {
      asOf?: string;
      referenceOnly?: boolean;
      title: string;
      ref?: string;
      version?: number;
      locator?: string;
      excerpt?: string;
    }[];
  };
};
type Chat = {
  id: string;
  rev: number;
  title: string;
  body: { favorite?: boolean };
};

const lastChatKey = "ledgerpilot.assistant.lastChat";

function restore(user: string): string | undefined {
  try {
    const value = JSON.parse(sessionStorage.getItem(lastChatKey) || "null");
    return value?.user === user && typeof value.chat === "string"
      ? value.chat
      : undefined;
  } catch {
    return undefined;
  }
}

export const useAssistantSession = defineStore("assistant-session", () => {
  const chat = ref("");
  const chats = ref<Chat[]>([]);
  const history = ref<Message[]>([]);
  const busy = ref(false);
  const newChoice = ref("");
  const selections = ref<Record<string, string>>({});
  const term = ref("");
  const favorite = ref(false);
  const drafts = ref<Record<string, string>>({});
  const scrollPositions = new Map<string, number>();
  const input = computed({
    get: () => drafts.value[chat.value] || "",
    set: (value: string) => {
      drafts.value[chat.value] = value;
    },
  });
  let user = "";
  let generation = 0;
  let loaded = false;

  function reset() {
    generation++;
    user = "";
    loaded = false;
    newChoice.value = "";
    selections.value = {};
    chat.value = "";
    chats.value = [];
    history.value = [];
    busy.value = false;
    term.value = "";
    favorite.value = false;
    drafts.value = {};
    scrollPositions.clear();
  }

  function select(id: string, rows: Message[]) {
    newChoice.value = "";
    chat.value = id;
    history.value = rows;
    try {
      sessionStorage.setItem(lastChatKey, JSON.stringify({ user, chat: id }));
    } catch {
      // In-memory state still persists between workbench pages.
    }
  }

  async function reload() {
    const owner = generation;
    const rows = await api<Chat[]>("conversations");
    if (owner === generation) chats.value = rows;
  }

  async function init(account: string) {
    if (user !== account) {
      reset();
      user = account;
    }
    if (busy.value) return;
    if (loaded) {
      const id = chat.value;
      if (
        id &&
        history.value.some(
          (message) =>
            message.body.memoryUpdates?.length ||
            message.body.recalledMemories ||
            message.body.memoryTitles ||
            message.body.pastChat ||
            message.body.loanEvidence?.length ||
            message.body.knowledgeEvidence?.length ||
            message.body.applications?.length,
        )
      ) {
        const owner = generation;
        busy.value = true;
        try {
          const rows = await api<Message[]>("conversations/" + id);
          if (owner === generation) history.value = rows;
        } finally {
          if (owner === generation) busy.value = false;
        }
      }
      return;
    }
    const owner = generation;
    busy.value = true;
    try {
      await reload();
      if (owner !== generation) return;
      const id = restore(account) ?? "";
      const available = chats.value.some((c) => c.id === id);
      const rows = available ? await api<Message[]>("conversations/" + id) : [];
      if (owner !== generation) return;
      select(available ? id : "", rows);
      loaded = true;
    } finally {
      if (owner === generation) busy.value = false;
    }
  }

  async function open(id: string) {
    if (busy.value || id === chat.value) return;
    const owner = generation;
    busy.value = true;
    try {
      const rows = id ? await api<Message[]>("conversations/" + id) : [];
      if (owner === generation) select(id, rows);
    } finally {
      if (owner === generation) busy.value = false;
    }
  }

  async function send() {
    const text = input.value;
    if (!text.trim() || busy.value) return;
    const owner = generation;
    let id = chat.value;
    busy.value = true;
    try {
      if (!id) {
        const created = await api<Chat>("conversations", {});
        if (owner !== generation) return;
        id = created.id;
        delete drafts.value[""];
        drafts.value[id] = text;
        select(id, []);
      }
      const prior = history.value.at(-1);
      const message = await api<Message>("conversations/" + id + "/messages", {
        text,
        loanSelection: prior?.body.applications?.length
          ? selections.value[prior.id]
          : undefined,
      });
      if (owner !== generation) return;
      newChoice.value =
        message.body.choice ||
        message.body.memoryUpdates?.some((m) => m.state === "PENDING")
          ? message.id
          : "";
      history.value.push(message);
      delete drafts.value[id];
      scrollPositions.delete(id);
      await reload();
    } finally {
      if (owner === generation) busy.value = false;
    }
  }

  async function refreshHistory() {
    const owner = generation,
      id = chat.value;
    if (!id) return;
    const messages = await api<Message[]>("conversations/" + id);
    if (owner === generation && id === chat.value) history.value = messages;
  }

  async function remove() {
    const id = chat.value;
    if (!id || busy.value) return;
    const owner = generation;
    busy.value = true;
    try {
      await api("conversations/" + id, undefined, "DELETE");
      if (owner !== generation) return;
      delete drafts.value[id];
      scrollPositions.delete(id);
      select("", []);
      await reload();
    } finally {
      if (owner === generation) busy.value = false;
    }
  }

  function recordScroll(top: number) {
    scrollPositions.set(chat.value, top);
  }

  function savedScroll() {
    return scrollPositions.get(chat.value);
  }

  return {
    chat,
    chats,
    history,
    input,
    busy,
    term,
    favorite,
    init,
    reset,
    reload,
    open,
    send,
    remove,
    recordScroll,
    refreshHistory,
    newChoice,
    selections,
    savedScroll,
  };
});
