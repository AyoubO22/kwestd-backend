create extension if not exists vector;

-- External play history used to train the model; user_key is the dataset's anonymous id.
create table training_interaction (
    user_key text not null,
    game_id  bigint not null references game on delete cascade,
    hours    real not null check (hours > 0),
    primary key (user_key, game_id)
);

-- `gram` is Y'Y, needed to place a player in the item space without retraining.
create table reco_model (
    id         bigint generated always as identity primary key,
    rank       integer not null,
    lambda     double precision not null,
    alpha      double precision not null,
    gram       double precision[] not null,
    active     boolean not null default false,
    trained_at timestamptz not null default now()
);
create unique index reco_model_one_active on reco_model (active) where active;

create table game_factor (
    model_id bigint not null references reco_model on delete cascade,
    game_id  bigint not null references game on delete cascade,
    factor   vector(32) not null,
    primary key (model_id, game_id)
);

create table game_embedding (
    game_id   bigint primary key references game on delete cascade,
    embedding vector(64) not null
);
