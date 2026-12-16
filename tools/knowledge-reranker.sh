#!/usr/bin/env bash
# Pinned CPU INT8 export. The model and tokenizer remain in the project cache.
set -euo pipefail
source "$(dirname "$0")/env.sh"
dest="$ROOT/.cache/models/bge-reranker-v2-m3"
mkdir -p "$dest"
base="${LP_MODEL_MIRROR:-https://hf-mirror.com}/onnx-community/bge-reranker-v2-m3-ONNX/resolve/90213ff"
fetch() {
    local path="$1" name="$2" digest="$3"
    if [[ -f "$dest/$name" ]] && printf '%s  %s\n' "$digest" "$dest/$name" | sha256sum --check --status; then
        return
    fi
    curl --proto '=https' --fail --location --retry 2 --connect-timeout 12 --silent --show-error \
        "$base/$path?download=true" -o "$dest/$name.part"
    printf '%s  %s\n' "$digest" "$dest/$name.part" | sha256sum --check --status
    mv -- "$dest/$name.part" "$dest/$name"
}
fetch tokenizer.json tokenizer.json 8bf8afbfd11306bd872018c53bfdf2e160a56f8edbcf49933324404791c148d3
fetch onnx/model_int8.onnx model.onnx 912fc1215c2dbff6499700534bd8d31253af01573861abbfc43afd1fab6cce5d
printf 'BGE-Reranker-v2-M3 model verified in %s\n' "$dest"

