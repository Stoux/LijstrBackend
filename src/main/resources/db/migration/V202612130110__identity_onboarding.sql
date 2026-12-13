-- Welkom: new = made through an invite and not through the welcome yet, existing = imported or
-- older and hasn't seen it, done = seen it.
alter table app_user
    add column onboarding text not null default 'existing'
        check (onboarding in ('new', 'existing', 'done'));
