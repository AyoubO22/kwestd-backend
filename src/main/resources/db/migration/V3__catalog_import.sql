create table import_run (
    id          uuid primary key,
    source      text not null,
    file_sha256 text not null,
    status      text not null check (status in ('STAGING', 'SUCCEEDED', 'QUALITY_FAILED')),
    last_record bigint not null default 0,
    staged      integer not null default 0,
    rejected    integer not null default 0,
    merged      integer,
    failure     text,
    started_at  timestamptz not null default now(),
    finished_at timestamptz,
    unique (source, file_sha256)
);

create table staging_game (
    run_id       uuid not null references import_run on delete cascade,
    record_no    bigint not null,
    dedup_key    text not null,
    title        text not null,
    release_date date not null,
    developer    text not null,
    genres       text[] not null,
    tags         text[] not null,
    positive     integer not null,
    negative     integer not null,
    primary key (run_id, record_no)
);

create table import_reject (
    run_id    uuid not null references import_run on delete cascade,
    record_no bigint not null,
    reason    text not null,
    raw       text not null,
    primary key (run_id, record_no)
);
