#!/usr/bin/env bash
# Project-only SIM processes. Never source user-written .env into a shell.
set -eu
source "$(dirname "$0")/env.sh"
source .secrets/local
name=${1:?server, worker, simulator, agent, objects or gateway}
case $name in
  objects)
    mkdir -p "$ROOT/.runtime/objects"
    [[ -s .secrets/blob-key ]] || openssl rand -hex 24 >.secrets/blob-key
    cat >.secrets/objects.properties <<CONFIG
s3proxy.endpoint=http://127.0.0.1:18746
s3proxy.authorization=aws-v4
s3proxy.identity=ledgerpilot
s3proxy.credential=$(cat .secrets/blob-key)
jclouds.provider=filesystem
jclouds.filesystem.basedir=$ROOT/.runtime/objects
CONFIG
    cmd=("$JAVA_HOME/bin/java" -Xmx256m -XX:ActiveProcessorCount=2 "-Duser.home=$ROOT/.cache" "-Djava.io.tmpdir=$TMPDIR" -jar .tools/s3proxy.jar --properties .secrets/objects.properties)
    ;;
  gateway)
    cmd=("$ROOT/.tools/nginx/usr/sbin/nginx" -e "$ROOT/.runtime/nginx-error.log" -p "$ROOT/" -c tools/nginx.conf)
    ;;
  server|worker)
    export LP_DB LP_INTERNAL
    cmd=("$JAVA_HOME/bin/java" -XX:ActiveProcessorCount=4 -Xmx768m "-Duser.home=$ROOT/.cache" "-Dpdfbox.fontcache=$ROOT/.cache" "-Djava.io.tmpdir=$TMPDIR" -jar "$ROOT/.runtime/$name.jar")
    if [[ "$name" == worker ]]; then
      export LP_READER
      cmd+=(--spring.profiles.active=worker --spring.main.web-application-type=none)
    else
      export LP_SIM_TOKEN
    fi
    ;;
  simulator)
    export LP_WRITER LP_SIM_TOKEN
    cmd=(.venv/bin/python -m uvicorn simulator.main:app --host 127.0.0.1 --port 18744 --no-access-log)
    ;;
  agent)
    export LP_AGENT_DB LP_INTERNAL
    cmd=(.venv/bin/python -m uvicorn agent.main:app --host 127.0.0.1 --port 18741 --no-access-log)
    ;;
  *) exit 2;;
esac
pidfile=".runtime/$name.pid"
if [[ -f "$pidfile" ]]; then
  pid=$(cat "$pidfile")
  if [[ "$pid" =~ ^[0-9]+$ ]] && kill -0 "$pid" 2>/dev/null; then
    [[ "$(readlink /proc/$pid/cwd)" = "$ROOT" ]] || exit 3
    if [[ "${2:-}" = stop || "${2:-}" = restart ]]; then
      kill -TERM "$pid"
      for i in {1..120}; do [[ "$(readlink /proc/$pid/cwd || true)" != "$ROOT" ]] && break; sleep 0.25; done
      if [[ "$(readlink /proc/$pid/cwd || true)" == "$ROOT" ]]; then echo "$name still stopping" >&2; exit 4; fi
    else exit 0; fi
  fi
fi
[[ "${2:-}" != stop ]] || exit 0
# Keep the running class path immutable while Maven replaces its target jar.
if [[ "$name" == "server" || "$name" == "worker" ]]; then
  install -m 600 server/target/server-1.1.0.jar ".runtime/$name.jar"
fi
nohup setsid "${cmd[@]}" </dev/null >".runtime/$name.log" 2>&1 &
echo "$!" >"$pidfile"
