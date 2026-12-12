-- opinions: per-show specials toggle (null = the user's default) and the personal iCal feed.

alter table title_state
    add column include_specials boolean;

-- One secret feed URL per user; a new token replaces the old one, deleting the row revokes it.
create table calendar_feed (
    user_id    bigint primary key references app_user (id),
    token      text        not null unique,
    created_at timestamptz not null default now()
);
