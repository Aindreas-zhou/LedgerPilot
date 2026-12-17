-- §5.9 Two immutable observations per simulation revision. No foreign key to a
-- published run: a missing closing packet is itself an incident and blocks publication.
create table monitor_frame (
 scope_id uuid not null references scope, revision integer not null,
 org text not null, phase text not null check(phase in ('DAY','END')),
 system_code text not null check(system_code in ('CORE','LOAN','GL')),
 observed_at timestamp not null, facts jsonb not null,
 primary key(scope_id,revision,org,phase,system_code)
);
create table monitor_incident (
 id uuid primary key default gen_random_uuid(),
 scope_id uuid not null, revision integer not null, org text not null,
 phase text not null, system_code text not null, finding_key text not null,
 evidence jsonb not null, state text not null default 'QUEUED',
 attempts integer not null default 0, available_at timestamptz not null default now(),
 analysis jsonb, analyzed_at timestamptz,
 unique(scope_id,revision,org,phase,system_code,finding_key),
 foreign key(scope_id,revision,org,phase,system_code) references monitor_frame
);
create index monitor_pending on monitor_incident(available_at) where state in ('QUEUED','RUNNING');
create index monitor_scope_day on scope(day,updated_at desc);
