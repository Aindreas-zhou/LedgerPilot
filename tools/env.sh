#!/usr/bin/env bash
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT" || exit 1
export JAVA_HOME="$ROOT/.tools/root/usr/lib/jvm/java-21-openjdk-amd64"
export PATH="$JAVA_HOME/bin:$ROOT/.tools/apache-maven-3.9.9/bin:$ROOT/.venv/bin:$PATH"
export TMPDIR="$ROOT/.runtime/tmp" PIP_CACHE_DIR="$ROOT/.cache/pip" npm_config_cache="$ROOT/.cache/npm" XDG_CACHE_HOME="$ROOT/.cache"
export MAVEN_OPTS="-Xmx768m -Duser.home=$ROOT/.cache -Dmaven.repo.local=$ROOT/.cache/m2 -Djava.io.tmpdir=$TMPDIR -XX:ActiveProcessorCount=4"
mkdir -p "$TMPDIR"
umask 077
