-- 5.11.1. Only the digest crosses the Java API/worker boundary in PostgreSQL.
alter table ai_task add column ticket_hash char(64);
alter table ai_task add column ticket_expiry timestamptz;
create unique index task_ticket on ai_task(ticket_hash) where ticket_hash is not null;
alter table collection_control add column observed_at timestamptz;
alter table collection_control add column status text not null default 'UNKNOWN';
