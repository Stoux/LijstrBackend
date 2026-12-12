-- catalog: trigram search over original titles too (title_text.title already has one).

create index title_original_title_trgm_idx on title using gin (original_title gin_trgm_ops);
