-- §5.10. The original is a personal FILE resource. Store its sheet and row provenance separately.
create table workbook_sheet (
  asset_id uuid not null references resource(id) on delete cascade,
  sheet_no int not null,
  name text not null,
  kind text not null,
  state text not null,
  header_row int not null,
  header_lines int not null,
  columns jsonb not null,
  metadata jsonb not null,
  issues jsonb not null,
  row_count int not null,
  skipped int not null,
  primary key(asset_id,sheet_no)
);

create table workbook_row (
  asset_id uuid not null,
  sheet_no int not null,
  source_row int not null,
  cells jsonb not null,
  display jsonb not null,
  primary key(asset_id,sheet_no,source_row),
  foreign key(asset_id,sheet_no) references workbook_sheet(asset_id,sheet_no) on delete cascade
);

create table workbook_template (
  id uuid primary key,
  org text not null,
  sheet_name text not null,
  signature text not null,
  header_row int not null,
  header_lines int not null,
  aliases jsonb not null,
  changed_by text not null references actor,
  updated_at timestamptz not null default now(),
  unique(org,sheet_name,signature)
);

