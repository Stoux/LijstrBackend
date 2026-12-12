-- opinions: "bewerkt" on reviews, admin hiding of comments, one mention row per person per source.

alter table rating
    add column edited_at timestamptz;

alter table comment
    add column hidden_at timestamptz,
    add column hidden_by bigint references app_user (id);

create unique index mention_source_user_uq on mention (source, source_id, user_id);
