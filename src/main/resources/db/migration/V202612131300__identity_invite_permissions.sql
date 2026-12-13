-- What the new account may see (Films, Series), picked on the invite. Links made before this got both.
alter table invite
    add column permissions text[] not null default '{movies,shows}'
        check (permissions <@ array ['movies', 'shows']::text[]);
