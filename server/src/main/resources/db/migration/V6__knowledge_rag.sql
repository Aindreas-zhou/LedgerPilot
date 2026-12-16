-- §5.8. Embed published versions asynchronously. Keep legacy chunks for existing citations.
alter table knowledge_chunk add column embedding_model text not null default 'legacy-hash';
alter table knowledge_chunk drop constraint knowledge_chunk_pkey;
alter table knowledge_chunk add primary key (version_id,generation,ordinal,embedding_model);

create table knowledge_index_job (
  version_id uuid not null references resource,
  generation integer not null,
  state text not null check (state in ('QUEUED','RUNNING','READY','FAILED','CANCELLED')),
  attempts integer not null default 0,
  available_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  primary key(version_id,generation)
);
create index knowledge_index_pending on knowledge_index_job(state,available_at);
insert into knowledge_index_job(version_id,generation,state)
select id,rev,'QUEUED' from resource
where kind in ('KNOWLEDGE','EXPERIENCE') and state='PUBLISHED'
  and (expires_at is null or expires_at>now());

create table knowledge_attachment (
  id uuid primary key,
  owner text not null references actor,
  name varchar(255) not null,
  bytes integer not null check (bytes>0),
  object_key text not null unique,
  digest text not null,
  version_id uuid unique references resource,
  expires_at timestamptz not null default now()+interval '1 day'
);

