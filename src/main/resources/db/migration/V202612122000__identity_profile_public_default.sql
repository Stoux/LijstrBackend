-- Profiles are public by default, like on the old site (Leon, 12 Dec); new and imported users alike.
alter table app_user alter column profile_public set default true;
