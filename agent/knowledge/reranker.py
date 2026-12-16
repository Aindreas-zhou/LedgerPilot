"""Local cross-encoder for the RAG shortlist."""

from functools import lru_cache
from pathlib import Path
from threading import Lock

import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer

MODEL_ID = "bge-reranker-v2-m3-int8"
MODEL_DIR = Path(".cache/models/bge-reranker-v2-m3")
_LOCK = Lock()


@lru_cache(maxsize=1)
def _model():
    tokenizer = Tokenizer.from_file(str(MODEL_DIR / "tokenizer.json"))
    tokenizer.enable_truncation(max_length=288, strategy="only_second")
    tokenizer.enable_padding(pad_id=1, pad_token="<pad>")
    config = ort.SessionOptions()
    config.intra_op_num_threads = 4
    config.inter_op_num_threads = 1
    session = ort.InferenceSession(
        str(MODEL_DIR / "model.onnx"), sess_options=config, providers=["CPUExecutionProvider"]
    )
    return tokenizer, session


def score(query: str, passages: list[str]) -> list[float]:
    # Busy inference falls back to RRF at the caller instead of queuing beyond its budget.
    if not _LOCK.acquire(blocking=False):
        raise RuntimeError("Reranker is busy")
    try:
        tokenizer, session = _model()
        result = []
        for start in range(0, len(passages), 4):
            rows = tokenizer.encode_batch([(query, p) for p in passages[start:start + 4]])
            feed = {
                "input_ids": np.asarray([row.ids for row in rows], dtype=np.int64),
                "attention_mask": np.asarray([row.attention_mask for row in rows], dtype=np.int64),
                "token_type_ids": np.asarray([row.type_ids for row in rows], dtype=np.int64),
            }
            values = session.run(None, {x.name: feed[x.name] for x in session.get_inputs()})[0].reshape(-1)
            if values.size != len(rows) or not np.isfinite(values).all():
                raise ValueError("Unexpected reranker output")
            result.extend(values.tolist())
        return result
    finally:
        _LOCK.release()



def warm_up() -> None:
    """Load local weights outside the first interactive request."""
    import logging
    try:
        score("初始化检索", ["知识重排服务初始化"])
    except Exception as error:
        # Optional acceleration must not prevent answering through hybrid retrieval.
        logging.getLogger(__name__).warning("Reranker warm-up unavailable: %s", type(error).__name__)
