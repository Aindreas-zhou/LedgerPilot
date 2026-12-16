-- `5.12: immutable physical inputs, snapshot revisions and publication keys are distinct.
create table actor(
 code varchar(32) primary key, active boolean not null default true,
 epoch bigint not null default 1, auto_memory boolean not null default true
);
create table scope(
 id uuid primary key, day date not null, scenario text not null, state text not null,
 reason text not null default '', missing jsonb not null default '[]', current_revision int not null default 0,
 updated_at timestamptz not null default now()
);
create table delivery(
 scope_id uuid references scope, revision int not null check(revision>0), source text not null,
 org text not null, declared_n int not null, digest char(64) not null, payload jsonb not null,
 received_at timestamptz not null default now(), primary key(scope_id,revision,source,org)
);
create table recon_run(
 id uuid primary key,scope_id uuid references scope not null, revision int not null,
 snapshot jsonb not null, report jsonb not null, comparison jsonb not null,
 digest char(64) not null, published_at timestamptz not null default now(),
 unique(scope_id,revision),unique(scope_id,digest)
);
create table audit_event(
 id uuid primary key default gen_random_uuid(), actor text not null,action text not null,
 target text not null,decision text not null,trace text not null,created_at timestamptz not null default now()
);
create index audit_date on audit_event(created_at desc);
create table notice(
 id uuid primary key default gen_random_uuid(),owner text not null, cause text not null, message text not null,
 read_at timestamptz,created_at timestamptz not null default now(),unique(owner,cause)
);
create table investigation_intent(
 id uuid primary key,owner text references actor, run_id uuid references recon_run, target text not null,
 question text not null, expires_at timestamptz not null, used_at timestamptz
);
create table ai_task(
 id uuid primary key, owner text references actor, intent_id uuid unique references investigation_intent,
 run_id uuid references recon_run, target text not null, question text not null,
 epoch bigint not null,state text not null, attempt int not null default 0, result jsonb,
 lease_until timestamptz, created_at timestamptz not null default now()
);
create table ai_event(
 task_id uuid references ai_task, seq bigserial,kind text not null,payload jsonb not null,
 created_at timestamptz not null default now(),primary key(task_id,seq)
);
create table resource(
 id uuid primary key, kind text not null,owner text not null,scope text not null,
 state text not null, title varchar(200) not null,body jsonb not null,rev int not null default 1,
 created_at timestamptz not null default now(),updated_at timestamptz not null default now(),expires_at timestamptz
);
create index resource_by_user on resource(kind,owner,state,updated_at desc);
create table resource_history(
 resource_id uuid references resource,rev int not null,body jsonb not null,state text not null,
 actor text not null,created_at timestamptz default now(),primary key(resource_id,rev)
);
create table schedule_fire(
 schedule_id uuid references resource, scheduled_at timestamptz, state text not null, summary text not null,
 primary key(schedule_id,scheduled_at)
);
create table request_dedup(
 actor text,route text,key text,digest char(64) not null,result jsonb not null,created_at timestamptz default now(),
 primary key(actor,route,key)
);
