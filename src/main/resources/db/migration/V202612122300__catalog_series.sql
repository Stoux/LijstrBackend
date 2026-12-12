-- catalog: networks of shows and the effective episode order (a TMDB episode group).

-- TMDB network ids
create table network (
    id        integer primary key,
    name      text not null,
    logo_path text
);

create table title_network (
    title_id   bigint   not null references title (id),
    network_id integer  not null references network (id),
    ord        smallint not null,
    primary key (title_id, network_id)
);

-- Display name of the picked episode group; null while the order is 'aired'.
alter table title
    add column episode_order_name text;

-- Season and number of each episode in the picked group. Only for shows not in aired order;
-- episodes the group leaves out have no row and drop out of the effective order.
create table episode_order_entry (
    episode_id bigint   primary key references episode (id) on delete cascade,
    title_id   bigint   not null references title (id),
    season     smallint not null,
    number     smallint not null
);

create index episode_order_entry_title_idx on episode_order_entry (title_id);

-- The group's season names ("Part 1", "Arc 3"), by effective season number.
create table episode_order_season (
    title_id bigint   not null references title (id),
    season   smallint not null,
    name     text,
    primary key (title_id, season)
);

-- Kept at suggest time, so the admin queue doesn't need TMDB to show it.
alter table episode_order_suggestion
    add column episode_group_name text;

create index episode_order_suggestion_open_idx on episode_order_suggestion (created_at) where resolved is null;

-- Calendar: episodes and releases in a date range.
create index episode_air_date_idx on episode (air_date);
create index title_release_date_idx on title (release_date) where kind = 'movie';
