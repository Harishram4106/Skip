"""All SQL lives here. Rows come back as dicts with the API's names and types:
camelCase keys, and timestamps as ISO 8601 strings in UTC.
"""

import logging
import os
from datetime import datetime, timezone
from functools import wraps
from math import cos, radians
from pathlib import Path
from time import perf_counter

from dotenv import load_dotenv
from psycopg.errors import UniqueViolation
from psycopg.types.json import Jsonb
from psycopg_pool import ConnectionPool

load_dotenv()

log = logging.getLogger(__name__)
_SLOW_READ_MS = 250
_SCHEMA = Path(__file__).with_name("schema.sql")
_pool: ConnectionPool | None = None


def _monitor_read(fn):
    """Include pool wait and fetch time. Never log parameters, SQL or locations."""
    @wraps(fn)
    def measured(*args, **kwargs):
        started = perf_counter()
        try:
            return fn(*args, **kwargs)
        finally:
            elapsed = (perf_counter() - started) * 1000
            if elapsed >= _SLOW_READ_MS:
                log.warning("Slow database read %s (%.0f ms)", fn.__name__, elapsed)
    return measured


def _camel(name: str) -> str:
    first, *rest = name.split("_")
    return first + "".join(word.capitalize() for word in rest)


def _api_row(cursor):
    names = [_camel(column.name) for column in cursor.description or []]

    def make(values):
        return {
            name: value.astimezone(timezone.utc).isoformat() if isinstance(value, datetime) else value
            for name, value in zip(names, values)
        }

    return make


def connection():
    """A pooled connection. The `with` block is one transaction."""
    global _pool
    if _pool is None:
        url = os.getenv("DATABASE_URL")
        if not url:
            raise RuntimeError("DATABASE_URL is not set (see backend/.env.example)")
        _pool = ConnectionPool(
            url,
            min_size=1,
            max_size=5,
            timeout=15,
            open=True,
            # Hosted databases drop idle connections; replace dead ones quietly.
            check=ConnectionPool.check_connection,
            # No prepared statements: Supabase's transaction pooler can't hold them.
            kwargs={"row_factory": _api_row, "prepare_threshold": None},
        )
    return _pool.connection()


def close() -> None:
    global _pool
    if _pool is not None:
        _pool.close()
        _pool = None


def rows(sql: str, *params) -> list[dict]:
    with connection() as conn:
        return conn.execute(sql, params).fetchall()


def one(sql: str, *params) -> dict | None:
    with connection() as conn:
        return conn.execute(sql, params).fetchone()


def run(sql: str, *params) -> int:
    """Execute a write; returns how many rows it touched."""
    with connection() as conn:
        return conn.execute(sql, params).rowcount


def init() -> None:
    """Create any missing tables.

    One statement per transaction. Together they would lock every table at once, and
    deadlock with the previous version of the server, which still runs during a deploy.
    """
    with connection() as conn:
        for statement in _SCHEMA.read_text().split(";\n"):
            conn.execute(statement)
            conn.commit()


def status() -> str:
    """Best-effort connectivity check for the /health endpoint."""
    try:
        one("select 1 as ok")
        return "connected"
    except Exception:
        return "unreachable"


# ─── Users and sessions ───────────────────────────────────────────────────────

# The same as the column's default, which fills in accounts older than usernames.
_RANDOM_USERNAME = "'user_' || substr(md5(gen_random_uuid()::text), 1, 8)"


def get_user(email: str) -> dict | None:
    return one("select * from users where email = %s", email)


def find_user(login: str) -> dict | None:
    """By email or username. Only an email can contain an @."""
    column = "email" if "@" in login else "username"
    return one(f"select * from users where {column} = %s", login.strip().lower())


def get_user_by_id(user_id: str) -> dict | None:
    return one("select * from users where user_id = %s", user_id)


def get_user_by_google_id(google_id: str) -> dict | None:
    return one("select * from users where google_id = %s", google_id)


def create_user(
    email: str,
    user_id: str,
    name: str,
    password_hash: str,
    google_id: str | None = None,
    email_verified: bool = False,
    username: str | None = None,
) -> dict | None:
    """The new user, or None if the email or username is already taken."""
    return one(
        f"""insert into users
                (email, user_id, name, password_hash, google_id, email_verified, username)
            values (%s, %s, %s, %s, %s, %s, coalesce(%s, {_RANDOM_USERNAME}))
            on conflict do nothing returning *""",
        email, user_id, name, password_hash, google_id, email_verified, username,
    )


def link_google(email: str, google_id: str, name: str) -> dict | None:
    """Attach a Google account to an existing one whose mailbox it has proven to own.

    If that address was never confirmed, anyone could have signed up with it, so the
    password and sessions they set are thrown away. None if another Google account is
    already attached: a company may have given the address to someone new.
    """
    return one(
        f"""update users set
               google_id = %s,
               name = case when email_verified then name else %s end,
               username = case when email_verified then username else {_RANDOM_USERNAME} end,
               password_hash = case when email_verified then password_hash else '' end,
               session_version = session_version + case when email_verified then 0 else 1 end,
               email_verified = true
           where email = %s and google_id is null returning *""",
        google_id, name, email,
    )


def mark_email_verified(email: str) -> None:
    run("update users set email_verified = true where email = %s", email)


def update_user_password(email: str, password_hash: str, confirms_email: bool) -> dict:
    """Set a new password, end every existing session and cancel other emailed links.

    `confirms_email` when the request came through a link sent to the address.
    """
    with connection() as conn:
        conn.execute("delete from email_tokens where email = %s", (email,))
        return conn.execute(
            """update users set password_hash = %s, session_version = session_version + 1,
                                email_verified = email_verified or %s
               where email = %s returning *""",
            (password_hash, confirms_email, email),
        ).fetchone()


def update_profile(user_id: str, name: str | None, username: str | None) -> dict | None:
    """Changes whichever are given. None if someone else has the username."""
    try:
        return one(
            """update users set name = coalesce(%s, name), username = coalesce(%s, username)
               where user_id = %s returning *""",
            name, username, user_id,
        )
    except UniqueViolation:
        return None


def change_email(user_id: str, new_email: str) -> str | None:
    """Move an account to an address it has just confirmed, and return the old one.

    None if the account is gone or someone registered the new address meanwhile.
    """
    try:
        with connection() as conn:
            user = conn.execute(
                "select email from users where user_id = %s for update", (user_id,)
            ).fetchone()
            if user is None:
                return None
            conn.execute(
                "update users set email = %s, email_verified = true where user_id = %s",
                (new_email, user_id),
            )
            # Links sent to the old address must not work on the account any more.
            conn.execute(
                "delete from email_tokens where email = %s or user_id = %s", (user["email"], user_id)
            )
            return user["email"]
    except UniqueViolation:
        return None


def delete_user(user_id: str, email: str) -> None:
    """Erase an account and everything tied to it.

    Reported waits stay, because they improve estimates for everyone, but each gets
    an unrelated id so they can't be linked to the person or to each other.
    """
    with connection() as conn:
        _trash_photos(conn, "user_id", user_id)
        for table in ("active_checkins", "checkins", "favorites", "reviews", "photos", "blocks"):
            conn.execute(f"delete from {table} where user_id = %s", (user_id,))
        conn.execute("delete from blocks where blocked_id = %s", (user_id,))
        conn.execute("delete from content_reports where reporter_id = %s", (user_id,))
        conn.execute(
            "update reports set user_id = gen_random_uuid()::text where user_id = %s", (user_id,)
        )
        conn.execute("delete from email_tokens where email = %s or user_id = %s", (email, user_id))
        conn.execute("delete from users where user_id = %s", (user_id,))


def is_token_live(jti: str, user_id: str, session_version: int) -> bool:
    """Not revoked, its user still exists, and no password reset since it was issued.

    Looked up by id, not email: someone may sign up again with a deleted account's
    address, and the old account's tokens must not open the new one.
    """
    return one(
        """select 1 as ok from users where user_id = %s and session_version = %s
           and not exists (select 1 from revoked_tokens where jti = %s)""",
        user_id, session_version, jti,
    ) is not None


def revoke_token(jti: str, expires_at_epoch: int) -> bool:
    """Returns False if it was already revoked, so only one caller can spend a token."""
    return run(
        "insert into revoked_tokens values (%s, to_timestamp(%s)) on conflict do nothing",
        jti, expires_at_epoch,
    ) == 1


def put_email_token(
    token_hash: str, purpose: str, email: str, expires_at: datetime, user_id: str | None = None
) -> None:
    run(
        """insert into email_tokens (token_hash, purpose, email, expires_at, user_id)
           values (%s, %s, %s, %s, %s)""",
        token_hash, purpose, email, expires_at, user_id,
    )


def email_token_sent_since(email: str, purpose: str, since: datetime) -> bool:
    return one(
        "select 1 as ok from email_tokens where email = %s and purpose = %s and created_at > %s limit 1",
        email, purpose, since,
    ) is not None


def spend_email_token(token_hash: str, *purposes: str) -> dict | None:
    """Mark a live token used and return it. None if unknown, expired or used.

    One statement, so a link works once even if two requests race.
    """
    return one(
        """update email_tokens set used = true
           where token_hash = %s and purpose = any(%s) and not used and expires_at > now()
           returning *""",
        token_hash, list(purposes),
    )


def purge_stale_reports() -> None:
    """Reports about posts that no longer exist."""
    run(
        """delete from content_reports c where not exists
           (select 1 from reviews where c.kind = 'review' and review_id = c.content_id
            union all select 1 from photos where c.kind = 'photo' and photo_id = c.content_id)"""
    )


def purge_expired_tokens() -> None:
    run("delete from revoked_tokens where expires_at < now()")
    run("delete from email_tokens where expires_at < now()")


# ─── Places ───────────────────────────────────────────────────────────────────

def _places(select: str, *params) -> list[dict]:
    """Places picked by `select`, which must add a `sort` column, with live figures.

    Queue and rating are computed, never stored, so they can't drift from the rows
    they summarise.
    """
    return rows(
        f"""select p.*, q.n as current_queue, coalesce(r.rating, 0)::float as rating,
                   r.n as review_count, h.photo_id, h.photo_by
            from ({select}) p
            left join lateral (select count(*) as n from active_checkins a
                               where a.place_id = p.place_id and a.expires_at > now()) q on true
            left join lateral (select round(avg(v.rating), 2) as rating, count(*) as n
                               from reviews v
                               where v.place_id = p.place_id and v.status <> 'hidden') r on true
            left join lateral (select photo_id, user_id as photo_by from photos
                               where place_id = p.place_id and status <> 'hidden'
                               order by timestamp desc limit 1) h on true
            order by p.sort, p.place_id""",
        *params,
    )


def get_place(place_id: str) -> dict | None:
    found = _places("select *, 0 as sort from places where place_id = %s", place_id)
    return found[0] if found else None


@_monitor_read
def wait_context(place_id: str, user_id: str | None) -> dict | None:
    """One read for the wait inputs and the viewer's check-in, without card data."""
    return one(
        """select p.place_id, p.name, p.type, p.timezone, p.opening_hours, p.latitude, p.longitude,
                  (select count(*) from active_checkins q
                   where q.place_id = p.place_id and q.expires_at > now()) as current_queue,
                  a.check_in_id, a.place_id as active_place_id, a.timestamp
           from places p left join active_checkins a on a.user_id = %s
           where p.place_id = %s""", user_id, place_id,
    )


def place_exists(place_id: str) -> bool:
    return one("select 1 from places where place_id = %s", place_id) is not None


@_monitor_read
def find_places(
    origin: tuple[float, float] | None,
    radius_km: float,
    place_type: str | None = None,
    text: str | None = None,
    limit: int = 200,
) -> list[dict]:
    """The nearest matches around `origin`, or the first by name without one."""
    where, params = ["true"], []
    sort, sort_params = "name", []
    if origin:
        lat, lng = origin
        # A degree of longitude shrinks towards the poles. Good enough for ranking
        # within one city; haversine_km gives the distance people see.
        shrink = max(cos(radians(lat)), 0.01)
        d_lat, d_lng = radius_km / 111.0, radius_km / (111.0 * shrink)
        where.append("point(longitude, latitude) <@ box(point(%s, %s), point(%s, %s))")
        params += [lng - d_lng, lat - d_lat, lng + d_lng, lat + d_lat]
        sort = "(latitude - %s) ^ 2 + ((longitude - %s) * %s) ^ 2"
        sort_params = [lat, lng, shrink]
    if place_type:
        where.append("type = %s")
        params.append(place_type)
    if text:
        where.append("""(strpos(lower(name), %s) > 0 or type = %s or strpos(lower(address), %s) > 0
                         or exists (select 1 from unnest(alternate_names) n where strpos(lower(n), %s) > 0))""")
        params += [text, text, text, text]
    return _places(
        f"select *, {sort} as sort from places where {' and '.join(where)} order by sort, place_id limit %s",
        *sort_params, *params, limit,
    )


def save_places(places: list[dict]) -> None:
    """Insert or refresh imported places, keeping everything users attached to them."""
    with connection() as conn:
        conn.cursor().executemany(
            """insert into places (place_id, name, type, latitude, longitude, address, phone,
                                   timezone, opening_hours, alternate_names)
               values (%(place_id)s, %(name)s, %(type)s, %(latitude)s, %(longitude)s, %(address)s,
                       %(phone)s, %(timezone)s, %(opening_hours)s, %(alternate_names)s)
               on conflict (place_id) do update set
                   name = excluded.name, type = excluded.type, latitude = excluded.latitude,
                   longitude = excluded.longitude, address = excluded.address,
                   phone = excluded.phone, timezone = excluded.timezone,
                   opening_hours = excluded.opening_hours, alternate_names = excluded.alternate_names""",
            ({"alternate_names": []} | place for place in places),
        )


def favorite_places(user_id: str) -> list[dict]:
    return _places(
        """select places.*, f.created_at as sort from places
           join favorites f using (place_id) where f.user_id = %s""",
        user_id,
    )


def favorite_ids(user_id: str) -> set[str]:
    return {r["placeId"] for r in rows("select place_id from favorites where user_id = %s", user_id)}


def add_favorite(user_id: str, place_id: str) -> dict:
    """Idempotent: saving a place twice keeps the original date."""
    return one(
        """insert into favorites (user_id, place_id) values (%s, %s)
           on conflict (user_id, place_id) do update set created_at = favorites.created_at
           returning *""",
        user_id, place_id,
    )


def remove_favorite(user_id: str, place_id: str) -> None:
    run("delete from favorites where user_id = %s and place_id = %s", user_id, place_id)


# ─── Check-ins ────────────────────────────────────────────────────────────────

def _record(
    conn, check_in_id: str, user_id: str, place_id: str, status: str,
    wait: int | None = None, usual: int | None = None,
) -> dict:
    return conn.execute(
        """insert into checkins (check_in_id, user_id, place_id, status, wait_minutes, usual_minutes)
           values (%s, %s, %s, %s, %s, %s) returning *""",
        (check_in_id, user_id, place_id, status, wait, usual),
    ).fetchone()


def open_checkin(
    check_in_id: str, user_id: str, place_id: str, expires_at: datetime,
    wait: int | None = None, usual: int | None = None,
) -> dict | None:
    """Join a queue. None if this user already has a check-in open, anywhere."""
    with connection() as conn:
        opened = conn.execute(
            """insert into active_checkins (user_id, place_id, check_in_id, expires_at)
               values (%s, %s, %s, %s) on conflict (user_id) do nothing""",
            (user_id, place_id, check_in_id, expires_at),
        ).rowcount
        if not opened:
            return None
        return _record(conn, check_in_id, user_id, place_id, "checked_in", wait, usual)


def close_checkin(active: dict, new_id: str, status: str) -> dict | None:
    """Leave the queue. None if this exact check-in was already closed."""
    with connection() as conn:
        closed = conn.execute(
            "delete from active_checkins where user_id = %s and check_in_id = %s",
            (active["userId"], active["checkInId"]),
        ).rowcount
        return _record(conn, new_id, active["userId"], active["placeId"], status) if closed else None


def get_active_checkin(user_id: str) -> dict | None:
    return one(
        "select a.*, p.name as place_name from active_checkins a join places p using (place_id) "
        "where a.user_id = %s",
        user_id,
    )


def expired_active_checkins() -> list[dict]:
    return rows("select * from active_checkins where expires_at <= now()")


def recent_checkins_for_user(user_id: str, limit: int = 25) -> list[dict]:
    return rows(
        "select c.*, p.name as place_name from checkins c join places p using (place_id) "
        "where c.user_id = %s order by c.timestamp desc limit %s",
        user_id, limit,
    )


# ─── Reviews and reports ──────────────────────────────────────────────────────

# Usernames are looked up rather than copied onto each row, so changing yours changes it
# everywhere. A report outlives its author's account; a review doesn't.
_REVIEWS = """select r.*, u.username as user_name, p.name as place_name
              from {source} r join users u using (user_id) join places p using (place_id)"""
_PHOTOS = """select r.*, u.username as user_name, p.name as place_name
             from photos r join users u using (user_id) join places p using (place_id)"""
# Leaves out people the viewer has blocked. Nobody is signed in when the viewer is null.
_NOT_BLOCKED = "not exists (select 1 from blocks b where b.user_id = %s and b.blocked_id = r.user_id)"
_REPORTS = "select r.*, p.name as place_name from {source} r join places p using (place_id)"


def put_review(place_id: str, user_id: str, rating: int, comment: str) -> dict:
    """Editing a review makes it a new one to judge, except that a hidden one stays hidden:
    otherwise rewording it would be enough to get it back.
    """
    with connection() as conn:
        conn.execute(
            """delete from content_reports where kind = 'review' and content_id in
               (select review_id from reviews
                where place_id = %s and user_id = %s and status <> 'hidden')""",
            (place_id, user_id),
        )
        return conn.execute(
            """with saved as (
                   insert into reviews (place_id, user_id, rating, comment) values (%s, %s, %s, %s)
                   on conflict (place_id, user_id) do update
                   set rating = excluded.rating, comment = excluded.comment, timestamp = now(),
                       status = case when reviews.status = 'hidden' then 'hidden' else 'visible' end
                   returning *
               ) """
            + _REVIEWS.format(source="saved"),
            (place_id, user_id, rating, comment),
        ).fetchone()


@_monitor_read
def reviews_for_place(place_id: str, viewer_id: str | None, limit: int | None = None, offset: int = 0) -> list[dict]:
    return rows(
        _REVIEWS.format(source="reviews")
        + f" where r.place_id = %s and r.status <> 'hidden' and {_NOT_BLOCKED}"
        " order by r.timestamp desc, r.user_id limit %s offset %s",
        place_id, viewer_id, limit, offset,
    )


def reviews_by_user(user_id: str, limit: int) -> list[dict]:
    return rows(
        _REVIEWS.format(source="reviews") + " where r.user_id = %s order by r.timestamp desc limit %s",
        user_id, limit,
    )


def delete_review(place_id: str, user_id: str) -> bool:
    return run("delete from reviews where place_id = %s and user_id = %s", place_id, user_id) == 1


def put_report(
    place_id: str,
    user_id: str,
    wait_minutes: int,
    people_in_line: int | None = None,
    queue_count: int = 0,
    estimated_wait: int | None = None,
) -> dict:
    return one(
        """with saved as (
               insert into reports
                   (place_id, user_id, wait_minutes, people_in_line, queue_count, estimated_wait)
               values (%s, %s, %s, %s, %s, %s) returning *
           ) """
        + _REPORTS.format(source="saved"),
        place_id, user_id, wait_minutes, people_in_line, queue_count, estimated_wait,
    )


def reports_for_place(place_id: str, limit: int = 20) -> list[dict]:
    return rows(
        _REPORTS.format(source="reports") + " where r.place_id = %s order by r.timestamp desc limit %s",
        place_id, limit,
    )


def reports_by_user(user_id: str, limit: int) -> list[dict]:
    return rows(
        _REPORTS.format(source="reports") + " where r.user_id = %s order by r.timestamp desc limit %s",
        user_id, limit,
    )


def delete_report(report_id: int, user_id: str) -> bool:
    return run("delete from reports where id = %s and user_id = %s", report_id, user_id) == 1


@_monitor_read
def latest_reports(place_ids: list[str], since: datetime) -> list[dict]:
    """Each person's newest report per place, so nobody outvotes others by repeating."""
    return rows(
        """select distinct on (place_id, user_id) place_id, user_id, wait_minutes, timestamp from reports
           where place_id = any(%s) and timestamp >= %s
           order by place_id, user_id, timestamp desc, id desc""",
        place_ids, since,
    )


_TRAINING_ROWS = """
    select r.id, p.type, r.queue_count, r.wait_minutes,
           extract(hour from r.timestamp at time zone p.timezone)::int as hour,
           extract(isodow from r.timestamp at time zone p.timezone)::int - 1 as weekday
    from reports r join places p using (place_id) order by r.id"""


def training_rows() -> list[dict]:
    """Every reported wait, with the hour and weekday on the place's clock."""
    return rows(_TRAINING_ROWS)


def newer_models(version: int) -> list[dict]:
    return rows("select * from wait_models where version > %s order by version desc limit 2", version)


def due_observations(conn, minimum: int, interval: int) -> list[dict]:
    """Only one worker can fit a model. Release the lock on commit or rollback."""
    if not conn.execute("select pg_try_advisory_xact_lock(732412, 1) as acquired").fetchone()["acquired"]:
        return []
    last = conn.execute(
        """select last_report_id, (metrics->>'real_observation_rows')::bigint as n,
                  published_at + make_interval(secs => %s) <= now() as due
           from wait_models order by version desc limit 1""", (interval,)
    ).fetchone()
    if last:
        if not last["due"]:
            return []
        stats = conn.execute("select count(*) as n, max(id) as last_report_id from reports").fetchone()
        if stats["n"] == last["n"] and stats["lastReportId"] == last["lastReportId"]:
            return []
    elif not conn.execute("select 1 from reports limit 1 offset %s", (minimum - 1,)).fetchone():
        return []
    return conn.execute(_TRAINING_ROWS).fetchall()


def publish_model(conn, last_id, metrics, categories, starts, predictions, checksum) -> int:
    saved = conn.execute(
        """insert into wait_models (last_report_id, metrics, categories, starts, predictions, checksum)
           values (%s, %s, %s, %s, %s, %s) returning version""",
        (last_id, Jsonb(metrics), categories, starts, predictions, checksum),
    ).fetchone()
    conn.execute("""delete from wait_models where version in
                    (select version from wait_models order by version desc offset 2)""")
    return saved["version"]


# ─── Stats ────────────────────────────────────────────────────────────────────

def time_saved(user_id: str) -> dict:
    """Counts the first visit to a place each day, and waits longer than usual too."""
    return one(
        """select coalesce(sum(saved), 0)::int as minutes_saved, count(*) as visits
           from (select distinct on (c.place_id, day) c.usual_minutes - c.wait_minutes as saved
                 from checkins c join places p using (place_id),
                      lateral (select (c.timestamp at time zone p.timezone)::date as day) d
                 where c.user_id = %s and c.usual_minutes is not null
                 order by c.place_id, day, c.timestamp) visits""",
        user_id,
    )


def contribution_rank(user_id: str) -> dict:
    """This person's posts in the last 30 days, how many people posted, and how many of
    them posted at least as much. Waits count once per place per day.
    """
    return one(
        """with posts as (
               select user_id, timestamp from reviews where status <> 'hidden'
               union all select user_id, timestamp from photos where status <> 'hidden'
               union all select user_id, max(timestamp) from reports
                         group by user_id, place_id, timestamp::date
           ), counts as (  -- the join leaves out people who deleted their account
               select user_id, count(*) as n from posts join users using (user_id)
               where timestamp > now() - interval '30 days' group by user_id
           ), me as (
               select coalesce(max(n) filter (where user_id = %s), 0) as mine from counts
           )
           select mine, count(n) as people, count(n) filter (where n >= mine) as at_least_mine
           from me left join counts on true group by mine""",
        user_id,
    )


@_monitor_read
def estimate_misses(place_id: str, place_type: str) -> dict:
    """How many minutes off estimates were in 3 reports out of 4, here and at places alike."""
    return one(
        """select count(*) filter (where place_id = %s) as here, count(*) as alike,
                  percentile_disc(0.75) within group (order by abs(wait_minutes - estimated_wait))
                      filter (where place_id = %s) as here_miss,
                  percentile_disc(0.75) within group (order by abs(wait_minutes - estimated_wait))
                      as alike_miss
           from reports r join places p using (place_id)
           where p.type = %s and r.estimated_wait is not null
             and r.timestamp > now() - interval '90 days'""",
        place_id, place_id, place_type,
    )


# ─── Photos ───────────────────────────────────────────────────────────────────

def photo_counts(user_id: str, place_id: str) -> tuple[int, int]:
    """How many this person has at this place, and has added anywhere in the last day."""
    row = one(
        """select count(*) filter (where place_id = %s) as here,
                  count(*) filter (where timestamp > now() - interval '1 day') as today
           from photos where user_id = %s""",
        place_id, user_id,
    )
    return row["here"], row["today"]


def put_photo(photo_id: str, place_id: str, user_id: str) -> dict:
    run("insert into photos (photo_id, place_id, user_id) values (%s, %s, %s)", photo_id, place_id, user_id)
    return one(_PHOTOS + " where r.photo_id = %s", photo_id)


def photos_for_place(place_id: str, viewer_id: str | None) -> list[dict]:
    return rows(
        _PHOTOS + f" where r.place_id = %s and r.status <> 'hidden' and {_NOT_BLOCKED}"
        " order by r.timestamp desc limit 50",
        place_id, viewer_id,
    )


def photos_by_user(user_id: str, limit: int) -> list[dict]:
    return rows(_PHOTOS + " where r.user_id = %s order by r.timestamp desc limit %s", user_id, limit)


def _trash_photos(conn, column: str, value: str) -> None:
    """Lists the files for deletion. `column` is never user input."""
    conn.execute(
        f"""insert into deleted_files
            select photo_id || suffix from photos, unnest(array['.jpg', '_s.jpg']) as suffix
            where {column} = %s on conflict do nothing""",
        (value,),
    )


def delete_photo(photo_id: str, user_id: str) -> bool:
    with connection() as conn:
        mine = conn.execute(
            "select 1 as ok from photos where photo_id = %s and user_id = %s", (photo_id, user_id)
        ).fetchone()
        if mine:
            _trash_photos(conn, "photo_id", photo_id)
            conn.execute("delete from photos where photo_id = %s", (photo_id,))
        return mine is not None


def trash_files(names: list[str]) -> None:
    run("insert into deleted_files select unnest(%s::text[]) on conflict do nothing", names)


def trashed_files() -> list[str]:
    return [r["name"] for r in rows("select name from deleted_files limit 500")]


def forget_files(names: list[str]) -> None:
    run("delete from deleted_files where name = any(%s)", names)


# ─── Reported posts, and blocking ─────────────────────────────────────────────

_POSTS = {"review": ("reviews", "review_id"), "photo": ("photos", "photo_id")}


def get_post(kind: str, post_id: str) -> dict | None:
    if kind == "photo":
        return one(_PHOTOS + " where r.photo_id = %s", post_id)
    return one(_REVIEWS.format(source="reviews") + " where r.review_id = %s", post_id)


def set_post_status(kind: str, post_id: str, status: str) -> None:
    table, key = _POSTS[kind]
    run(f"update {table} set status = %s where {key} = %s", status, post_id)


def remove_post(kind: str, post_id: str) -> None:
    table, key = _POSTS[kind]
    with connection() as conn:
        if kind == "photo":
            _trash_photos(conn, "photo_id", post_id)
        conn.execute(f"delete from {table} where {key} = %s", (post_id,))


def suspend_user(user_id: str) -> None:
    """Removes everything the person has posted and stops them posting again."""
    with connection() as conn:
        _trash_photos(conn, "user_id", user_id)
        for table in ("reviews", "photos", "reports"):
            conn.execute(f"delete from {table} where user_id = %s", (user_id,))
        conn.execute("update users set suspended = true where user_id = %s", (user_id,))


def put_content_report(kind: str, post_id: str, reporter_id: str, reason: str) -> bool:
    """False if this person has already reported it."""
    return run(
        """insert into content_reports (kind, content_id, reporter_id, reason)
           values (%s, %s, %s, %s) on conflict do nothing""",
        kind, post_id, reporter_id, reason,
    ) == 1


def content_reports(kind: str, post_id: str) -> list[dict]:
    return rows(
        "select * from content_reports where kind = %s and content_id = %s order by timestamp", kind, post_id
    )


def blocked_users(user_id: str) -> list[dict]:
    return rows(
        """select u.user_id, u.username as user_name from blocks b join users u on u.user_id = b.blocked_id
           where b.user_id = %s order by u.username""",
        user_id,
    )


def blocked_ids(user_id: str) -> set[str]:
    return {r["blockedId"] for r in rows("select blocked_id from blocks where user_id = %s", user_id)}


def block(user_id: str, blocked_id: str) -> None:
    run("insert into blocks values (%s, %s) on conflict do nothing", user_id, blocked_id)


def unblock(user_id: str, blocked_id: str) -> None:
    run("delete from blocks where user_id = %s and blocked_id = %s", user_id, blocked_id)
