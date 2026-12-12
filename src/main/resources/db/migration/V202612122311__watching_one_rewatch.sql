-- watching: at most one running rewatch per person per show.

create unique index rewatch_run_active_uq on rewatch_run (user_id, title_id) where finished_at is null;

create index watch_run_id_idx on watch (run_id) where run_id is not null;
