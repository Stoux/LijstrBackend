-- A new e-mail address waiting for its confirm link. One per person: a new request replaces it.
create table email_change (
    user_id    bigint primary key references app_user (id),
    new_email  citext      not null,
    token_hash bytea       not null unique,
    created_at timestamptz not null default now(),
    expires_at timestamptz not null
);
