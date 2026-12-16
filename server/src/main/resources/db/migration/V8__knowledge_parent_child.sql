-- §5.8. Published versions keep their old index and references during the parallel backfill.
create table knowledge_parent_job (
  version_id uuid not null references resource,
  generation integer not null,
  state text not null check (state in ('QUEUED','RUNNING','READY','FAILED','CANCELLED')),
  attempts integer not null default 0,
  available_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  primary key(version_id,generation)
);
create index knowledge_parent_pending on knowledge_parent_job(state,available_at);

create table knowledge_parent (
  version_id uuid not null,
  generation integer not null,
  ordinal integer not null,
  section text not null,
  locator text not null,
  body text not null,
  primary key(version_id,generation,ordinal),
  foreign key(version_id,generation) references knowledge_parent_job(version_id,generation)
);

create table knowledge_parent_unit (
  version_id uuid not null,
  generation integer not null,
  ordinal integer not null,
  parent_ordinal integer not null,
  locator text not null,
  body text not null,
  start_offset integer not null,
  end_offset integer not null,
  primary key(version_id,generation,ordinal),
  foreign key(version_id,generation,parent_ordinal)
    references knowledge_parent(version_id,generation,ordinal) on delete cascade
);
create index knowledge_unit_by_parent on knowledge_parent_unit(version_id,generation,parent_ordinal,ordinal);

create table knowledge_child (
  version_id uuid not null,
  generation integer not null,
  ordinal integer not null,
  parent_ordinal integer not null,
  first_unit integer not null,
  last_unit integer not null,
  body text not null,
  lexemes tsvector not null,
  embedding public.vector(1024) not null,
  primary key(version_id,generation,ordinal),
  foreign key(version_id,generation,parent_ordinal)
    references knowledge_parent(version_id,generation,ordinal) on delete cascade
);
create index knowledge_child_terms on knowledge_child using gin(lexemes);

create table knowledge_retrieval_config (
  singleton boolean primary key default true check (singleton),
  mode text not null check (mode in ('FLAT','PARENT_CHILD')),
  changed_at timestamptz not null default now()
);
insert into knowledge_retrieval_config(singleton,mode) values (true,'FLAT');

insert into knowledge_parent_job(version_id,generation,state)
select id,rev,'QUEUED' from resource
where kind in ('KNOWLEDGE','EXPERIENCE') and state='PUBLISHED'
  and (expires_at is null or expires_at>now());

