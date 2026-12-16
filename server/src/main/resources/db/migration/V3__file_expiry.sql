-- 5.10. Revoke read access in the same transaction that queues physical erasure.
create table file_erasure(object_key text primary key, queued_at timestamptz not null default now());
