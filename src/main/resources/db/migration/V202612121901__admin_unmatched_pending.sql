-- admin: the opinions of an unmatched old movie wait here until an admin picks its TMDB title.

alter table unmatched_title
    add column pending jsonb;
