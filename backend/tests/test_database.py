"""What the schema itself guarantees."""

from datetime import datetime

import pytest

from app.database import db
from tests.conftest import require_test_database


@pytest.mark.parametrize("url", [
    "", "postgresql://localhost/skip", "postgresql://remote/skip_test",
    "postgresql://localhost/skip_test?hostaddr=192.0.2.1",
    "postgresql://localhost/skip_test?service=other",
])
def test_database_guard_rejects_unsafe_targets(url):
    with pytest.raises(pytest.UsageError):
        require_test_database(url)


def test_tables_are_private_to_this_test_run():
    row = db.one("select current_database() as name, current_schema() as namespace")
    assert row["name"] == "skip_test"
    assert row["namespace"].startswith("skip_")
    assert db.one("select to_regclass('public.places') = 'places'::regclass as shared")["shared"] is not True


def test_startup_is_repeatable_and_keeps_data(client):
    before = db.get_place("bank_001")
    db.init()
    assert db.get_place("bank_001") == before


def test_every_table_has_row_level_security(client):
    """Supabase serves any table without it to anyone holding the public API key."""
    exposed = db.rows(
        "select relname from pg_class where relnamespace = current_schema()::regnamespace "
        "and relkind = 'r' and not relrowsecurity"
    )
    assert exposed == []


def test_rows_use_api_names_and_utc_timestamps(client):
    row = db.one("select timestamptz '2026-12-15 09:00-05' as created_at")
    assert row == {"createdAt": "2026-12-15T14:00:00+00:00"}
    assert datetime.fromisoformat(row["createdAt"]).tzinfo is not None
