-- Players who signed in on the app's main server (PocketBase) have no credentials here.
alter table app_user alter column email drop not null;
alter table app_user alter column password_hash drop not null;
alter table app_user add column linked_seen_at timestamptz;
alter table app_user add constraint app_user_credentials check (
    (linked_seen_at is null and email is not null and password_hash is not null)
    or (linked_seen_at is not null and email is null and password_hash is null));
create index app_user_linked on app_user (linked_seen_at) where linked_seen_at is not null;
