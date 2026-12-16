-- 5.1.3. The change-list cursor and local staging queue are committed as one unit.
-- scope.current_revision remains the published accounting watermark.
create table collection_control(
    source text primary key, enabled boolean not null default true,
    cursor_seq bigint not null default 0, reason text not null default '',
    changed_by text, changed_at timestamptz default now()
);
insert into collection_control(source) values ('SIM');
create table collection_queue(
    scope_id uuid primary key, source_seq bigint not null,
    dirty boolean not null default true, file_stamp text,
    attempts integer not null default 0, ready_at timestamptz default now()
);
create index pending_collection on collection_queue(ready_at) where dirty;
alter table investigation_intent add column auth_epoch bigint;
update investigation_intent set expires_at=now() where used_at is null;
create index ai_tool_event on ai_event(task_id, (payload->>'tool'));
