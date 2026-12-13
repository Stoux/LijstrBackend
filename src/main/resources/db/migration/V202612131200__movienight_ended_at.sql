-- When the night ended (pick, end or the weekly purge); guest tokens stop working a day later.
alter table movie_night add column ended_at timestamptz;

update movie_night set ended_at = updated_at where status = 'done';
