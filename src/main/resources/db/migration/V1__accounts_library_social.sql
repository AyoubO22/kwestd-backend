create table app_user (
    id            uuid primary key,
    email         text not null,
    username      text not null unique check (username ~ '^[a-z0-9_]{3,20}$'),
    password_hash text not null,
    display_name  text not null default '' check (length(display_name) <= 40),
    bio           text not null default '' check (length(bio) <= 160),
    is_public     boolean not null default true,
    created_at    timestamptz not null default now()
);
create unique index app_user_email on app_user (lower(email));

-- Only a hash is stored. Tokens born from the same login share a family: replaying a
-- used token revokes the whole family.
create table refresh_token (
    token_hash bytea primary key,
    user_id    uuid not null references app_user on delete cascade,
    family_id  uuid not null,
    expires_at timestamptz not null,
    used_at    timestamptz
);
create index refresh_token_family on refresh_token (family_id);
create index refresh_token_user on refresh_token (user_id);

create table game (
    id           bigint generated always as identity primary key,
    dedup_key    text not null unique,
    title        text not null,
    release_date date,
    developer    text not null default '',
    genres       text[] not null default '{}',
    tags         text[] not null default '{}',
    positive     integer not null default 0,
    negative     integer not null default 0,
    players      integer not null default 0
);
create index game_popularity on game (players desc, positive desc, id);
create index game_prefix on game (dedup_key text_pattern_ops);

-- Mirror of the collection kept on the player's phone; game_id is the app's own id.
create table library_game (
    user_id      uuid not null references app_user on delete cascade,
    game_id      uuid not null,
    catalog_id   bigint references game on delete set null,
    rawg_id      integer,
    title        text not null check (length(title) between 1 and 200),
    title_key    text not null,
    platform     text,
    release_year text,
    cover_url    text,
    genres       text[] not null default '{}',
    status       text not null check (status in ('none', 'wantToPlay', 'playing', 'completed', 'shelved', 'platinum')),
    rating       numeric(2, 1) not null default 0 check (rating between 0 and 5 and rating * 2 = floor(rating * 2)),
    review       text,
    is_spoiler   boolean not null default false,
    play_minutes integer not null default 0 check (play_minutes >= 0),
    completion   integer not null default 0 check (completion between 0 and 100),
    is_favorite  boolean not null default false,
    completed_at timestamptz,
    updated_at   timestamptz not null default now(),
    primary key (user_id, game_id)
);
create index library_game_catalog on library_game (catalog_id);
create index library_game_unlinked on library_game (title_key) where catalog_id is null;

create table follow (
    follower_id uuid not null references app_user on delete cascade,
    followee_id uuid not null references app_user on delete cascade,
    created_at  timestamptz not null default now(),
    primary key (follower_id, followee_id),
    check (follower_id <> followee_id)
);
create index follow_followee on follow (followee_id);

create table block (
    blocker_id uuid not null references app_user on delete cascade,
    blocked_id uuid not null references app_user on delete cascade,
    created_at timestamptz not null default now(),
    primary key (blocker_id, blocked_id),
    check (blocker_id <> blocked_id)
);
create index block_blocked on block (blocked_id);

create table activity (
    id         uuid primary key,
    user_id    uuid not null references app_user on delete cascade,
    kind       text not null check (kind in ('played', 'completed', 'platinum', 'rated', 'reviewed', 'added')),
    game_title text not null check (length(game_title) between 1 and 200),
    catalog_id bigint references game on delete set null,
    rating     numeric(2, 1) check (rating between 0.5 and 5 and rating * 2 = floor(rating * 2)),
    review     text check (length(review) <= 2000),
    minutes    integer check (minutes >= 0),
    created_at timestamptz not null default now()
);
create index activity_user_time on activity (user_id, created_at desc, id desc);

create table activity_like (
    activity_id uuid not null references activity on delete cascade,
    user_id     uuid not null references app_user on delete cascade,
    created_at  timestamptz not null default now(),
    primary key (activity_id, user_id)
);
create index activity_like_user on activity_like (user_id);
