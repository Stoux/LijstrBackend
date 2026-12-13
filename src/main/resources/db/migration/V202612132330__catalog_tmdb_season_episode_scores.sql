-- catalog: TMDB's vote average per season and per episode, next to IMDb on the series pages. Null
-- when nobody voted on TMDB.

alter table season add column tmdb_rating numeric(3, 1);

alter table episode
    add column tmdb_rating numeric(3, 1),
    add column tmdb_votes  integer;
