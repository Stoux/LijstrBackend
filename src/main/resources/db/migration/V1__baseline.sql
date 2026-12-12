-- Shared conventions only; every module adds its own tables in later migrations.

-- Case-insensitive usernames and e-mail addresses.
create extension if not exists citext;

-- Trigram indexes for fuzzy title and people search.
create extension if not exists pg_trgm;

-- Attach to every mutable table:
--   create trigger <table>_touch_updated_at before update on <table>
--   for each row execute function touch_updated_at();
create function touch_updated_at() returns trigger
    language plpgsql as
$$
begin
    new.updated_at = now();
    return new;
end;
$$;
