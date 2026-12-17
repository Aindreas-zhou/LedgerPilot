from typing import Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field


class Payload(BaseModel):
    model_config = ConfigDict(extra="forbid")
    question: str = Field(min_length=1, max_length=2000)


class RecentTurn(BaseModel):
    model_config = ConfigDict(extra="forbid")
    question: str = Field(max_length=500)
    answer: str = Field(default="", max_length=900)
    actions: list[str] = Field(max_length=3)


class IntentPayload(Payload):
    allowed: list[str] = Field(min_length=1, max_length=24)
    context: Literal["NONE", "MONITOR", "DIFFERENCES", "TRANSACTIONS", "DETAIL", "KNOWLEDGE"]
    previous: str = Field(default="", max_length=500)
    recent: list[RecentTurn] = Field(default_factory=list, max_length=8)


class EmbeddingRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    texts: list[str] = Field(min_length=1, max_length=8)


class RerankRequest(Payload):
    question: str = Field(min_length=1, max_length=500)
    passages: list[str] = Field(min_length=1, max_length=12)


class Task(Payload):
    taskId: UUID
    delegation: str = Field(min_length=32, max_length=128)
    category: str = Field(pattern=r"^[A-Z_]{2,48}$")


class Answer(BaseModel):
    statement: str
    evidence: list[str]
    grade: Literal["已证实", "无法判断", "可能原因"]
    model: str
    suggested: str
    tools: list[str]
    limits: list[str]
