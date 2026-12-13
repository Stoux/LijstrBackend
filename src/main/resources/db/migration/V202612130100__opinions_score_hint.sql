-- opinions: a nudge for "Nog een cijfer" from an import that had no real score, like the 2014 site's
-- `---`…`+++` symbols. Never a score: shown as "In 2014: ++", the score input starts at start_score.

create table score_hint (
    user_id     bigint        not null references app_user (id),
    title_id    bigint        not null references title (id),
    source      text          not null check (source in ('site_2014')),
    hint        text          not null,
    start_score numeric(3, 1) check (start_score between 1.0 and 10.0),
    created_at  timestamptz   not null default now(),
    primary key (user_id, title_id, source)
);

create index score_hint_title_id_idx on score_hint (title_id);
