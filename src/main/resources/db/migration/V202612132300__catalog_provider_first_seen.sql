-- catalog: when a title showed up on an NL provider, for Ontdek's "Nieuw op NL-diensten". Null = it
-- was there before we tracked this, or the title was new to us then: neither is news.

alter table title_provider add column first_seen_at timestamptz;

create index title_provider_first_seen_idx on title_provider (first_seen_at desc)
    where first_seen_at is not null;
