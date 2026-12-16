-- SIM upstream owns this append-only change list. The collector cannot insert or change it.
create table if not exists sealed_change(
    seq bigint generated always as identity primary key,
    scope uuid not null
);
create index if not exists sealed_scope on sealed_change(scope);
insert into sealed_change(scope)
 select distinct s.scope from sealed_packet s
 where not exists (select 1 from sealed_change c where c.scope=s.scope);
grant select on sealed_change to lp_reader;
grant insert on sealed_change to lp_writer;
