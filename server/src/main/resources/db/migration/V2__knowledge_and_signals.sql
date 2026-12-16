-- 5.8. The index is disposable. The published resource is the source of authority.
create table knowledge_chunk(
 version_id uuid not null references resource, ordinal integer not null, generation integer not null,
 locator text not null, body text not null, lexemes tsvector not null, embedding public.vector(1024) not null,
 primary key(version_id,generation,ordinal)
);
create index knowledge_terms on knowledge_chunk using gin(lexemes);

-- 5.9. A recurrence after recovery starts a new episode.
create table signal_episode(
 id uuid primary key default gen_random_uuid(),scope_id uuid not null references scope,
 signal text not null, opened_at timestamptz default now(), last_sent timestamptz default now(),
 observed_at timestamptz default now(), occurrences bigint not null default 1, closed_at timestamptz
);
create unique index active_signal on signal_episode(scope_id,signal) where closed_at is null;
