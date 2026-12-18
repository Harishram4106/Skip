-- Applied at every startup, so each statement must be safe to repeat.

create table if not exists users (
    email           text primary key,
    user_id         text not null unique,
    name            text not null,
    password_hash   text not null default '',  -- empty for Google-only accounts
    google_id       text unique,               -- Google's permanent id for the person
    email_verified  boolean not null default false,
    session_version int not null default 0,    -- bumped to end every session
    created_at      timestamptz not null default now()
);

-- What other people see, in lower case. Random until someone picks their own, so it
-- never gives away a name or email.
alter table users add column if not exists username text not null
    default 'user_' || substr(md5(gen_random_uuid()::text), 1, 8);
create unique index if not exists users_username on users (username);

create table if not exists revoked_tokens (
    jti        text primary key,
    expires_at timestamptz not null
);

-- Links sent by email. Holds the token's hash, so a database leak doesn't hand out
-- usable ones.
create table if not exists email_tokens (
    token_hash text primary key,
    purpose    text not null,
    email      text not null,  -- where it was sent: for 'change', the new address
    user_id    text,           -- for 'change', whose address it is
    expires_at timestamptz not null,
    used       boolean not null default false,
    created_at timestamptz not null default now()
);

alter table email_tokens drop constraint if exists email_tokens_purpose_check;

-- Filled by app/import_places.py from OpenStreetMap.
create table if not exists places (
    place_id      text primary key,
    name          text not null,
    type          text not null,
    latitude      double precision not null,
    longitude     double precision not null,
    address       text not null default '',
    phone         text,
    timezone      text not null,
    opening_hours text  -- OpenStreetMap syntax, e.g. "Mo-Fr 09:00-17:00"; null if not listed
);
-- Native 2D index for the map and search bounding boxes.
create index if not exists places_geo on places using gist (point(longitude, latitude));
create index if not exists places_name_id on places (name, place_id);
-- Other spellings from the same OpenStreetMap object, e.g. its Tamil name.
alter table places add column if not exists alternate_names text[] not null default '{}';

-- One row per user, so nobody can be in two queues at once. A place's queue is
-- simply the number of its unexpired rows here.
create table if not exists active_checkins (
    user_id     text primary key,
    place_id    text not null references places on delete cascade,
    check_in_id text not null,
    timestamp   timestamptz not null default now(),
    expires_at  timestamptz not null
);
create index if not exists active_checkins_place on active_checkins (place_id);

create table if not exists checkins (
    check_in_id text primary key,
    user_id     text not null,
    place_id    text not null references places on delete cascade,
    status      text not null,
    timestamp   timestamptz not null default now()
);
create index if not exists checkins_user on checkins (user_id, timestamp desc);
-- On check-in: the wait shown then, and that place's average that day. Null if closed.
alter table checkins add column if not exists wait_minutes int;
alter table checkins add column if not exists usual_minutes int;

create table if not exists favorites (
    user_id    text not null,
    place_id   text not null references places on delete cascade,
    created_at timestamptz not null default now(),
    primary key (user_id, place_id)
);

-- One per user per place: reviewing again replaces the old review.
create table if not exists reviews (
    place_id  text not null references places on delete cascade,
    user_id   text not null,
    rating    int not null check (rating between 1 and 5),
    comment   text not null default '',
    timestamp timestamptz not null default now(),
    primary key (place_id, user_id)
);
create index if not exists reviews_user on reviews (user_id, timestamp desc);
-- hidden: reported by several people, waiting for a decision. kept: looked at and fine.
alter table reviews add column if not exists status text not null default 'visible'
    check (status in ('visible', 'hidden', 'kept'));
alter table reviews add column if not exists review_id text not null default gen_random_uuid()::text;
alter table users add column if not exists suspended boolean not null default false;

-- The files are in storage, named after photo_id.
create table if not exists photos (
    photo_id  text primary key,
    place_id  text not null references places on delete cascade,
    user_id   text not null,
    status    text not null default 'visible' check (status in ('visible', 'hidden', 'kept')),
    timestamp timestamptz not null default now()
);
create index if not exists photos_place on photos (place_id, timestamp desc);
create index if not exists photos_user on photos (user_id, timestamp desc);

-- Files whose photo is gone. Listed until storage confirms, so none is left public.
create table if not exists deleted_files (
    name text primary key
);

create table if not exists content_reports (
    kind        text not null check (kind in ('review', 'photo')),
    content_id  text not null,
    reporter_id text not null,
    reason      text not null,
    timestamp   timestamptz not null default now(),
    primary key (kind, content_id, reporter_id)
);

-- user_id doesn't want to see anything from blocked_id.
create table if not exists blocks (
    user_id    text not null,
    blocked_id text not null,
    primary key (user_id, blocked_id)
);

-- Also the model's training data.
create table if not exists reports (
    id             bigint generated always as identity primary key,
    place_id       text not null references places on delete cascade,
    user_id        text not null,
    wait_minutes   int not null,
    people_in_line int,
    queue_count    int not null default 0,  -- app check-ins at the time, as predictions see it
    timestamp      timestamptz not null default now()
);
create index if not exists reports_place on reports (place_id, timestamp desc);
create index if not exists reports_user on reports (user_id, timestamp desc);
-- What Skip showed just before this report, to measure how close it gets. Null if it
-- can't be compared: the place was closed, or this person had just reported there.
alter table reports add column if not exists estimated_wait int;

create index if not exists reports_comparable on reports (place_id, timestamp desc)
    include (estimated_wait, wait_minutes) where estimated_wait is not null;
create index if not exists reviews_visible on reviews (place_id, timestamp desc)
    include (rating) where status <> 'hidden';

-- Atomic, versioned serving snapshots. Only numeric predictions and aggregate
-- metrics are stored here, never Python objects or individual reports.
create table if not exists wait_models (
    version        bigint generated always as identity primary key,
    published_at   timestamptz not null default clock_timestamp(),
    last_report_id bigint not null,
    metrics        jsonb not null,
    categories     text[] not null,
    starts         integer[] not null,
    predictions    bytea not null,
    checksum       text not null
);
alter table wait_models enable row level security;

-- Supabase serves tables in this schema over a public API unless row level
-- security is on. With no policies that API sees nothing; the backend owns the
-- tables and is unaffected.
alter table users           enable row level security;
alter table revoked_tokens  enable row level security;
alter table email_tokens    enable row level security;
alter table places          enable row level security;
alter table active_checkins enable row level security;
alter table checkins        enable row level security;
alter table favorites       enable row level security;
alter table reviews         enable row level security;
alter table reports         enable row level security;
alter table photos          enable row level security;
alter table deleted_files   enable row level security;
alter table content_reports enable row level security;
alter table blocks          enable row level security;
