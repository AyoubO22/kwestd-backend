-- Written in the same transaction as the business change, then relayed to Kafka.
create table outbox_event (
    seq          bigint generated always as identity primary key,
    event_id     uuid not null unique,
    topic        text not null,
    message_key  text not null,
    payload      text not null,
    created_at   timestamptz not null default now(),
    published_at timestamptz
);
create index outbox_pending on outbox_event (seq) where published_at is null;
create index outbox_published on outbox_event (published_at) where published_at is not null;

-- Kafka delivers at least once: consumers record what they applied, in the same transaction.
create table processed_event (
    consumer     text not null,
    event_id     uuid not null,
    processed_at timestamptz not null default now(),
    primary key (consumer, event_id)
);
create index processed_event_time on processed_event (processed_at);

create table game_daily_activity (
    catalog_id bigint not null references game on delete cascade,
    day        date not null,
    events     integer not null,
    primary key (day, catalog_id)
);
