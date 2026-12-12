-- groups: the group list (what the group has seen), filled by explicit adds.

create table group_title (
    group_id bigint      not null references user_group (id),
    title_id bigint      not null references title (id),
    added_by bigint references app_user (id),
    added_at timestamptz not null default now(),
    primary key (group_id, title_id)
);

create index group_title_title_id_idx on group_title (title_id);
