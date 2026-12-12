-- catalog: merged duplicates. The dropped title stays as a row so old links resolve to the kept one;
-- `moved` holds what moved where, so the merge can be undone exactly.

create table title_merge (
    dropped_id bigint primary key references title (id),
    kept_id    bigint      not null references title (id),
    moved      jsonb       not null,
    merged_by  bigint references app_user (id),
    merged_at  timestamptz not null default now(),
    check (dropped_id <> kept_id)
);

create index title_merge_kept_id_idx on title_merge (kept_id);
