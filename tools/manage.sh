#!/usr/bin/env bash
# Project-local SIM lifecycle. Never load model credentials as shell commands.
set -euo pipefail
source "$(dirname "$0")/env.sh"
dc(){ docker compose --env-file .secrets/local "$@"; }
build(){
    (cd web && npm run build)
    mvn -B -ntp -f server/pom.xml package
}
wait_ready(){
    for i in {1..60}; do
        if curl --noproxy '*' -sf http://127.0.0.1:18745/ >/dev/null &&
          curl --noproxy '*' -sf http://127.0.0.1:18740/ >/dev/null &&
          grep -q 'Started LedgerPilot' .runtime/worker.log; then
            echo 'LedgerPilot SIM ready on http://127.0.0.1:18745/'
            return
        fi
        sleep 1
    done
    echo "Startup failed. Review the logs in .runtime" >&2
    exit 1
}
start_services(){
    for part in objects simulator agent server worker gateway;do
        bash tools/service.sh "$part" start
    done
    wait_ready
}
stop_services(){
    for part in gateway worker server agent simulator objects;do
        bash tools/service.sh "$part" stop
    done
}
status(){
    dc ps --format '{{.Service}} {{.State}} {{.Health}}'
    for part in objects simulator agent server worker gateway;do
        pid=$(cat ".runtime/$part.pid" 2>/dev/null || true)
        if [[ "$pid" =~ ^[0-9]+$ && "$(readlink /proc/$pid/cwd || true)" = "$ROOT" ]];then
            echo "$part running $pid"
        else echo "$part stopped"; fi
    done
}
case "${1:-status}" in
    start) bash tools/prepare.sh; start_services;;
    stop) stop_services; dc stop;;
    restart) stop_services; bash tools/prepare.sh; start_services;;
    build) build;;
    status) status;;
    check)
        mvn -B -ntp -f server/pom.xml test
        python -m pytest -q tests --tb=short
        node tests/ui.cjs
        ;;
    *) echo 'Usage: bash tools/manage.sh {start|stop|restart|status|build|check}' >&2; exit 2;;
esac
