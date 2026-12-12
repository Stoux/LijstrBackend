-- opinions: replies hang on a person per title (also on "niet gezien" / "wil zien" without a
-- rating); rating_id keeps which version they answered. Discussion = neither set.

alter table comment
    add column on_user_id bigint references app_user (id);

create index comment_thread_idx on comment (title_id, on_user_id) where deleted_at is null;
