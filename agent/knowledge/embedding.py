"""Local BGE-M3 sentence embeddings. The model only reads project-local files."""

from functools import lru_cache
from pathlib import Path
from threading import Lock

import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer

MODEL_ID = "bge-m3-int8-v1"
MODEL_DIR = Path(".cache/models/bge-m3")
_INFERENCE_LOCK = Lock()


@lru_cache(maxsize=1)
def _encoder():
    tokenizer = Tokenizer.from_file(str(MODEL_DIR / "tokenizer.json"))
    tokenizer.enable_truncation(max_length=768)
    tokenizer.enable_padding(pad_id=1, pad_token="<pad>")
    options = ort.SessionOptions()
    options.intra_op_num_threads = 4
    options.inter_op_num_threads = 1
    session = ort.InferenceSession(
        str(MODEL_DIR / "model.onnx"), sess_options=options, providers=["CPUExecutionProvider"]
    )
    return tokenizer, session


def encode(texts: list[str]) -> list[list[float]]:
    with _INFERENCE_LOCK:
        tokenizer, session = _encoder()
        rows = tokenizer.encode_batch(texts)
        feed = {
            "input_ids": np.asarray([row.ids for row in rows], dtype=np.int64),
            "attention_mask": np.asarray([row.attention_mask for row in rows], dtype=np.int64),
        }
        matrix = session.run(["sentence_embedding"], feed)[0]
    lengths = np.linalg.norm(matrix, axis=1, keepdims=True)
    if matrix.shape != (len(texts), 1024) or not np.isfinite(lengths).all() or (lengths <= 0).any():
        raise ValueError("Invalid model embedding")
    return (matrix / lengths).tolist()

