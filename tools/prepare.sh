#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/env.sh"
mkdir -p .secrets .runtime/{source,platform,inbox,assets}
chmod 700 .secrets .runtime
if [[ ! -e .secrets/local ]]; then
  for key in LP_ADMIN LP_SIM_ADMIN LP_DB LP_READER LP_WRITER LP_AGENT_DB LP_INTERNAL LP_SIM_TOKEN; do
     printf '%s=%s\n' "$key" "$(openssl rand -hex 24)"
  done > .secrets/local
  printf 'LP_UID=%s\nLP_GID=%s\n' "$(id -u)" "$(id -g)" >>.secrets/local
fi
if [[ ! -e .secrets/users ]]; then
  for user in U-SZ U-GZ U-HQ-INV U-HQ-SUM U-DATA U-REVIEW U-KB U-KB-REVIEW U-AUDIT U-AUTH U-OPS U-SIM U-EXAM U-SOURCE; do
     printf '%s=%s\n' "$user" "$(openssl rand -hex 10)"
  done >.secrets/users
fi
if ! grep -q '^LP_SIM_TOKEN=' .secrets/local; then
  printf 'LP_SIM_TOKEN=%s\n' "$(openssl rand -hex 24)" >>.secrets/local
fi
source .secrets/local
dc(){ docker compose --env-file .secrets/local "$@"; }
dc up -d --wait --pull never
# Restricted project roles, only the isolated simulator can insert upstream fixtures.
dc exec -T platform-db psql -v ON_ERROR_STOP=1 -U postgres -d ledgerpilot <<SQL
CREATE EXTENSION IF NOT EXISTS vector;
SELECT 'CREATE USER lp_app PASSWORD ''$LP_DB''' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname='lp_app') \gexec
SELECT 'CREATE USER lp_agent PASSWORD ''$LP_AGENT_DB''' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname='lp_agent') \gexec
CREATE SCHEMA IF NOT EXISTS app AUTHORIZATION lp_app;
CREATE SCHEMA IF NOT EXISTS ai AUTHORIZATION lp_agent;
ALTER ROLE lp_app SET search_path=app,public;
ALTER ROLE lp_agent SET search_path=ai,public;
SQL
dc exec -T source-db psql -v ON_ERROR_STOP=1 -U postgres -d sim_source <<SQL
SELECT 'CREATE USER lp_reader PASSWORD ''$LP_READER''' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname='lp_reader') \gexec
SELECT 'CREATE USER lp_writer PASSWORD ''$LP_WRITER''' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname='lp_writer') \gexec
ALTER ROLE lp_reader SET default_transaction_read_only=on;
ALTER ROLE lp_reader SET statement_timeout='5s';
CREATE TABLE IF NOT EXISTS sealed_packet (
 scope uuid, revision integer, system_code text, org text, packet jsonb not null,
 primary key(scope,revision,system_code,org)
);
GRANT SELECT ON sealed_packet TO lp_reader;
GRANT SELECT, INSERT ON sealed_packet TO lp_writer;
SQL
dc exec -T source-db psql -v ON_ERROR_STOP=1 -U postgres -d sim_source <tools/source-feed.sql
