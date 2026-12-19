-- A made-up 2014 site with fictional people: anna and bram are mapped, kim isn't.
create table serie (
    nummer       int primary key,
    naam         varchar(100)  not null,
    beginjaar    int           not null,
    eindjaar     int           not null,
    imdb         decimal(3, 1) not null,
    seasons      int           not null,
    genre        varchar(1000) not null,
    imdbcover    varchar(200)  not null,
    beschrijving varchar(1000) not null,
    imdblink     varchar(200)  not null
);

insert into serie values
    (1, 'Proefserie Een', 2010, 2014, 8.0, 3, '', '', '', 'http://www.imdb.com/title/tt9000001/'),
    (2, 'Proefserie Twee', 2012, 2014, 7.0, 2, '', '', '', 'http://www.imdb.com/title/tt9000002/'),
    (3, 'Niet op TMDB', 2001, 2003, 6.0, 1, '', '', '', 'http://www.imdb.com/title/tt9000003/'),
    (4, 'Niemand wil dit', 2005, 2006, 5.0, 1, '', '', '', 'http://www.imdb.com/title/tt9000004/');

create table annaserie (
    nummer  int primary key,
    gezien  varchar(1)    not null,
    season  varchar(2)    not null,
    rating  int           not null,
    comment varchar(1000) not null
);

insert into annaserie values
    (1, 'J', '3', 9, 'Heel goed'),
    (2, 'J', 'TV', 99, ''),
    (3, 'J', '1', 5, '');

create table bramserie (
    nummer  int primary key,
    gezien  varchar(1)    not null,
    season  varchar(2)    not null,
    rating  int           not null,
    comment varchar(1000) not null
);

insert into bramserie values
    (1, 'J', '1', 0, ''),
    (2, 'N', '', 0, 'Niks voor mij'),
    (3, '/', '', 0, ''),
    (4, 'N', '', 0, '');

create table kimserie (
    nummer  int primary key,
    gezien  varchar(1)    not null,
    season  varchar(2)    not null,
    rating  int           not null,
    comment varchar(1000) not null
);

insert into kimserie values (1, 'J', '?', 7, ''), (4, 'J', '1', 8, '');

create table SerieChanges (
    Datum        datetime      not null,
    Soort        varchar(10)   not null,
    SerieNummer  varchar(5)    not null,
    SerieNaam    varchar(200)  not null,
    Door         varchar(50)   not null,
    OudGezien    varchar(1)    not null,
    OudRating    int           not null,
    OudComment   varchar(1000) not null,
    NieuwGezien  varchar(1)    not null,
    NieuwRating  int           not null,
    NieuwComment varchar(1000) not null,
    primary key (Datum, SerieNummer)
);

insert into SerieChanges values
    ('2013-05-01 20:00:00', 'W', '1', 'Proefserie Een', 'Anna', 'N', 0, '', 'J', 9, 'Heel goed');
