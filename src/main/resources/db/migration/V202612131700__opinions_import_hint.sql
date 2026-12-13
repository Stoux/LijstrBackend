-- opinions: the score hint becomes the whole imported line, shown as one card (Leon, 13 Dec: the 2014
-- data is too old to lead). Seen, how far, symbol score and comment, never your answer, progress or
-- review.

alter table score_hint rename to import_hint;
alter index score_hint_pkey rename to import_hint_pkey;
alter index score_hint_title_id_idx rename to import_hint_title_id_idx;

alter table import_hint
    alter column hint drop not null,
    add column seen        text check (seen in ('yes', 'no')),
    add column progress    text check (progress in ('all', 'upto', 'tv', 'unsure')),
    add column upto_season smallint check (upto_season > 0),
    add column seasons     smallint check (seasons > 0),
    add column comment     text;
