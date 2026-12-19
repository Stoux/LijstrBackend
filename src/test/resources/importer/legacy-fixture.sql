-- A tiny legacy Lijstr database: the old schema (columns the importer reads) with fictional people.

create table user (
    id bigint not null auto_increment primary key,
    created datetime, last_modified datetime, approved_for int, avatar bit(1) not null default 0,
    display_name varchar(255), email varchar(255), hashed_password varchar(255) not null,
    old_site_user varchar(255), username varchar(255), validating_key int not null default 0
);
create table permission (id bigint not null auto_increment primary key, name varchar(255));
create table granted_permission (
    id bigint not null auto_increment primary key, created datetime, last_modified datetime,
    user_id bigint, permission_id bigint
);
create table login_attempt (
    id bigint not null auto_increment primary key, success bit(1) not null, timestamp datetime,
    username varchar(255), user_id bigint
);
create table movie (
    id bigint not null auto_increment primary key, created datetime, last_modified datetime,
    dutch_title varchar(255), imdb_id varchar(255) not null, title varchar(255), year int, added_by_id bigint
);
create table movie_rating (
    id bigint not null auto_increment primary key, created datetime, last_modified datetime,
    comment varchar(2500), latest bit(1) not null, rating decimal(3, 1), seen int not null,
    user_id bigint, movie_id bigint
);
create table movie_user_meta (
    id bigint not null auto_increment primary key, created datetime, last_modified datetime,
    want_to_watch bit(1) not null, user_id bigint, movie_id bigint
);
create table movie_comment (
    id bigint not null auto_increment primary key, created datetime, last_modified datetime,
    comment varchar(2500) not null, user_id bigint, movie_id bigint
);
create table movie_collection (
    id bigint not null auto_increment primary key, created datetime, last_modified datetime,
    description varchar(255), keywords varchar(1000), title varchar(255)
);
create table movie_collection_movies (collections_id bigint not null, movies_id bigint not null);
create table field_history (
    id bigint not null auto_increment primary key, created datetime, class_name varchar(255),
    field varchar(255), new_value varchar(255), object_id bigint, old_value varchar(255)
);
create table meme_quote (id bigint not null auto_increment primary key, approved_for int, quote varchar(255));
create table meme_image (
    id bigint not null auto_increment primary key, approved_for int not null, img_height int not null,
    img_src varchar(255) not null, img_subtitle varchar(255), img_width int not null
);
create table user_email_settings (
    id bigint not null auto_increment primary key, last_update datetime, next_scheduled_update datetime,
    preferred_day_of_month int, preferred_day_of_week varchar(255), update_interval varchar(255) not null,
    user_id bigint
);

insert into user (id, created, display_name, email, hashed_password, username) values
    (1, '2017-02-09 13:00:00', 'Anna Admin', 'anna@example.test', '$2a$10$fixturefixturefixturefixtureAAAA', 'anna'),
    (2, '2017-02-10 20:00:00', 'Bram Bios', 'bram@example.test', '$2a$10$fixturefixturefixturefixtureBBBB', 'bram'),
    (3, '2018-05-01 09:30:00', null, 'cees@example.test', '$2a$10$fixturefixturefixturefixtureCCCC', 'cees');

insert into permission (id, name) values (1, 'ROLE_USER'), (2, 'ROLE_MOVIE'), (3, 'ROLE_MOVIE_MOD'), (4, 'ROLE_ADMIN');
insert into granted_permission (created, user_id, permission_id) values
    ('2017-02-09 13:00:00', 1, 1), ('2017-02-09 13:00:00', 1, 2), ('2017-02-09 13:00:00', 1, 3),
    ('2017-02-09 13:00:00', 1, 4), ('2017-02-10 20:00:00', 2, 1), ('2017-02-10 20:00:00', 2, 2),
    ('2018-05-01 09:30:00', 3, 1);

insert into login_attempt (success, timestamp, username, user_id) values
    (1, '2026-12-01 21:00:00', 'anna', 1), (0, '2026-12-02 21:00:00', 'anna', 1), (1, '2025-01-01 10:00:00', 'bram', 2);

-- 10 and 11 match TMDB, 12 is already in the catalog on the second run, 13 has no TMDB movie.
insert into movie (id, created, dutch_title, imdb_id, title, year, added_by_id) values
    (10, '2017-02-09 14:00:00', null, 'tt0000010', 'Fixture One', 1995, 1),
    (11, '2017-03-01 21:00:00', 'Proefje Twee', 'tt0000011 ', 'Fixture Two', 2019, null),
    (12, '2019-06-01 21:00:00', null, 'tt0000012', 'Fixture Three', 2010, 2),
    (13, '2020-04-01 21:00:00', null, 'tt0000013', 'Fixture Concert', 2020, 99);

insert into movie_rating (id, created, last_modified, comment, latest, rating, seen, user_id, movie_id) values
    -- anna: yes + score + review on 10, with an older score; no on 11 with a "why not"; yes without score on 13
    (1, '2017-02-09 14:00:00', '2017-02-09 14:00:00', null, 0, 6.5, 0, 1, 10),
    (2, '2017-02-09 14:00:00', '2019-03-03 22:00:00', 'Nog steeds goed 😭', 1, 7.5, 0, 1, 10),
    (3, '2017-03-01 21:00:00', '2017-03-01 21:00:00', 'Te eng', 1, null, 1, 1, 11),
    (4, '2020-04-01 21:00:00', '2020-04-01 21:00:00', null, 1, 8.0, 0, 1, 13),
    -- bram: unsure on 10, history without score or review, blank comment; yes on 12 after a no
    (5, '2017-02-10 20:00:00', '2017-02-10 20:00:00', null, 0, null, 1, 2, 10),
    (6, '2017-02-10 20:00:00', '2018-01-01 20:00:00', '', 1, null, 2, 2, 10),
    (7, '2019-06-01 21:00:00', '2019-06-01 21:00:00', null, 0, null, 1, 2, 12),
    (8, '2019-06-01 21:00:00', '2019-07-01 21:00:00', null, 1, 9.0, 0, 2, 12),
    -- cees: two rows flagged latest (the newest wins), and an orphan without a movie
    (9, '2018-05-02 09:30:00', '2018-05-02 09:30:00', null, 1, 5.0, 0, 3, 11),
    (10, '2018-05-02 09:30:00', '2018-06-02 09:30:00', 'Toch matig', 1, 5.5, 0, 3, 11),
    (11, '2018-05-02 09:30:00', '2018-05-02 09:30:00', null, 1, null, 1, 3, null);

insert into movie_user_meta (last_modified, want_to_watch, user_id, movie_id) values
    ('2018-01-02 20:00:00', 1, 2, 10), ('2019-01-01 20:00:00', 1, 3, 12), ('2019-01-01 20:00:00', 0, 3, 10);

insert into movie_comment (created, comment, user_id, movie_id) values
    ('2017-04-01 20:00:00', 'Wie kijkt mee?', 2, 10), ('2017-04-02 20:00:00', '  ', 2, 10);

insert into movie_collection (id, created, description, keywords, title) values
    (5, '2018-01-01 12:00:00', 'Voor de kerst', 'kerst', 'Kerstfilms'),
    (6, '2018-02-01 12:00:00', null, null, 'Kerstfilms'),
    (7, '2018-03-01 12:00:00', '', null, null);
insert into movie_collection_movies (collections_id, movies_id) values (5, 11), (5, 10), (5, 13), (6, 12), (7, 404);

insert into field_history (created, class_name, field, new_value, object_id, old_value) values
    ('2017-05-01 12:00:00', 'Movie', 'title', 'Fixture One', 10, 'Fixture 1'),
    ('2017-05-01 12:00:00', 'Movie', 'year', '2020', 13, '2019'),
    ('2017-05-01 12:00:00', 'User', 'email', 'x', 1, 'y');

insert into meme_quote (id, approved_for, quote) values (1, 0, 'Popcorn!'), (2, 0, null);
insert into meme_image (id, approved_for, img_height, img_src, img_subtitle, img_width) values
    (3, 0, 200, 'https://example.test/meme.png', 'Ja', 300);

insert into user_email_settings (preferred_day_of_month, preferred_day_of_week, update_interval, user_id) values
    (null, 'MONDAY', 'WEEKLY', 1), (31, null, 'MONTHLY', 2), (null, null, 'NEVER', 3);
