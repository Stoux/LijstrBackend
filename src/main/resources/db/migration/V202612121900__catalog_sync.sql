-- catalog: bookkeeping for the TMDB, IMDb, MDBList and TVmaze jobs.

alter table title
    add column tvmaze_id          integer,
    -- last MDBList lookup, null = never
    add column mdblist_at         timestamptz,
    -- last full season + episode sync (shows), null = only the cheap pass so far
    add column episodes_synced_at timestamptz;

-- UTC air time when TVmaze knows it (broadcasts); air_date stays the NL date.
-- air_date_tvmaze: TVmaze set air_date, so a TMDB refresh leaves it alone.
alter table episode
    add column air_instant     timestamptz,
    add column air_date_tvmaze boolean not null default false;

-- Old movie ids (up to ~2,000) are kept on import; titles added before cutover start well above them.
alter table title
    alter column id restart with 100000;
