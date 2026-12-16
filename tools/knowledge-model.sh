#!/usr/bin/env bash
# Install the pinned CPU ONNX export of BGE-M3 into the project only.
set -euo pipefail
source "$(dirname "$0")/env.sh"
dest="$ROOT/.cache/models/bge-m3"
mkdir -p "$dest"
base="${LP_MODEL_MIRROR:-https://hf-mirror.com}/Xenova/bge-m3/resolve/46ce10a"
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
fetch tokenizer.json tokenizer.json 6710678b12670bc442b99edc952c4d996ae309a7020c1fa0096dd245c2faf790
fetch onnx/sentence_transformers_int8.onnx model.onnx e5b42096865cef734247dd8c7a44e35d305b70ba0c3736758065e1cad50f6453
printf 'BGE-M3 model verified in %s\n' "$dest"

