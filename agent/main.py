import os
import secrets
from contextlib import asynccontextmanager
from threading import Thread

import httpx
from fastapi import Depends, FastAPI, Header, HTTPException
from langgraph.checkpoint.postgres import PostgresSaver
from psycopg_pool import ConnectionPool

from agent.common.gateway import MODEL, decide, key_value
from agent.common.intent import plan
from agent.common.models import EmbeddingRequest, IntentPayload, Payload, RerankRequest, Task
from agent.knowledge.answer import AnswerRequest, generate
from agent.conversation.reply import ReplyRequest, reply
from agent.conversation.react import StepRequest, decide_step
from agent.conversation.memory import Extraction, extract
from agent.knowledge.embedding import MODEL_ID, encode
from agent.knowledge import reranker
from agent.investigation.graph import execute
from agent.investigation.monitor import IncidentRequest, analyze


def authenticate(x_internal: str = Header()):
    if not secrets.compare_digest(x_internal, os.environ["LP_INTERNAL"]):
        raise HTTPException(403)


@asynccontextmanager
async def lifespan(app):
    with ConnectionPool(
        "host=127.0.0.1 port=18742 dbname=ledgerpilot user=lp_agent",
        kwargs={
            "password": os.environ["LP_AGENT_DB"],
            "autocommit": True,
            "prepare_threshold": None,
        },
        min_size=1,
        max_size=4,
    ) as pool:
        app.state.saver = PostgresSaver(pool)
        app.state.saver.setup()
        Thread(target=reranker.warm_up, name="rag-reranker-warmup", daemon=True).start()
        yield


app = FastAPI(
    lifespan=lifespan,
    dependencies=[Depends(authenticate)],
    docs_url=None,
    redoc_url=None,
    openapi_url=None,
)


@app.post("/internal/v1/monitor/analyze")
def monitor_analysis(payload: IncidentRequest):
    result = analyze(payload)
    if not result:
        raise HTTPException(503, "业务异常分析暂不可用")
    return result


@app.post("/internal/v1/tasks")
def investigate(task: Task):
    try:
        return execute(task, app.state.saver)
    except (httpx.HTTPError, ValueError):
        raise HTTPException(503, "工具或授权不可用") from None


@app.post("/internal/v1/metric")
def metric(payload: Payload):
    choices = [
        "OUT_PRINCIPAL",
        "IN_PRINCIPAL",
        "NET_PRINCIPAL",
        "FEE_GROSS",
        "FEE_RETURN",
        "FEE_NET",
        "GL_POSTED_CREDIT",
        "TX_DIFF_RATE",
        "CLARIFY",
    ]
    result = decide(payload.question, "OTHER", choices, [])
    return {"metric": result or "CLARIFY", "model": MODEL if result else "本地规则"}


@app.post("/internal/v1/intent")
def intent(payload: IntentPayload):
    result = plan(
        payload.question, payload.context, payload.allowed, payload.previous,
        [turn.model_dump() for turn in payload.recent],
    )
    return {**result, "model": MODEL if result["actions"] else None}


@app.post("/internal/v1/memory/extract")
def extract_memory(payload: Extraction):
    result = extract(payload)
    if result is None:
        raise HTTPException(503, "记忆提取暂不可用")
    return result


@app.post("/internal/v1/conversation/step")
def conversation_step(payload: StepRequest):
    result = decide_step(payload)
    if result is None:
        raise HTTPException(503, "无法获得可核验的模型决策")
    return result


@app.post("/internal/v1/conversation/reply")
def conversation_reply(payload: ReplyRequest):
    result = reply(payload)
    if result is None:
        raise HTTPException(503, "对话生成服务暂不可用")
    return result


@app.post("/internal/v1/knowledge/embeddings")
def knowledge_embeddings(payload: EmbeddingRequest):
    if not all(text.strip() and len(text) <= 1400 for text in payload.texts):
        raise HTTPException(422, "向量文本为空或超过上限")
    try:
        return {"model": MODEL_ID, "vectors": encode(payload.texts)}
    except (OSError, RuntimeError, ValueError) as error:
        raise HTTPException(503, "本地向量模型暂不可用") from error


@app.post("/internal/v1/knowledge/rerank")
def knowledge_rerank(payload: RerankRequest):
    if not all(p.strip() and len(p) <= 2400 for p in payload.passages):
        raise HTTPException(422, "重排片段为空或超过上限")
    try:
        return {"model": reranker.MODEL_ID, "scores": reranker.score(payload.question, payload.passages)}
    except (OSError, RuntimeError, ValueError) as error:
        raise HTTPException(503, "知识重排服务暂不可用") from error


@app.post("/internal/v1/knowledge/answer")
def knowledge_answer(payload: AnswerRequest):
    result = generate(payload)
    if result is None:
        raise HTTPException(503, "知识答案暂不可用")
    return result


@app.get("/internal/v1/health")
def health():
    return {"model": MODEL, "configured": bool(key_value())}
