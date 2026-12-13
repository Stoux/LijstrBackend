-- Your avatar colour (Settings › Account); null = derived from your id like before.
alter table app_user
    add column color text check (color ~ '^#[0-9a-f]{6}$');
