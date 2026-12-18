import os
import sys
import uuid

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

import psycopg
import pytest
from dotenv import load_dotenv
from fastapi.testclient import TestClient
from psycopg.conninfo import conninfo_to_dict, make_conninfo


def require_test_database(url: str) -> str:
    try:
        config = conninfo_to_dict(url)
    except psycopg.ProgrammingError:
        raise pytest.UsageError("Invalid TEST_DATABASE_URL") from None
    if (config.get("host") not in ("localhost", "127.0.0.1")
            or config.get("dbname") != "skip_test"
            or "service" in config or "hostaddr" in config):
        raise pytest.UsageError("Set TEST_DATABASE_URL to a local skip_test database (see README)")
    return url


# Set the database before importing the app. Never fall back to the development URL.
load_dotenv()
os.environ.pop("PGHOSTADDR", None)
os.environ.pop("PGSERVICE", None)
_test_url = require_test_database(os.getenv("TEST_DATABASE_URL", ""))
os.environ["DATABASE_URL"] = _test_url
os.environ["JWT_SECRET_KEY"] = "local-tests-only"

# Password reset emails go to the log, where tests can read the link.
os.environ["LOG_EMAILS"] = "true"
os.environ["MODEL_RETRAIN_INTERVAL_SECONDS"] = "0"
os.environ["MIN_REAL_ROWS_FOR_TRAINING"] = "500"
for _name in ("SUPABASE_URL", "SUPABASE_SECRET_KEY", "BREVO_API_KEY", "SMTP_HOST", "GOOGLE_CLIENT_ID", "GEMINI_API_KEY"):
    os.environ[_name] = ""  # a second load_dotenv() must not restore real integrations

from app.ai import data_generation, model_training, prediction
from app.database import db
from app.main import app
from app.services import places_service
from app.utils.rate_limit import _buckets

PASSWORD = "hunter2pass"

# Daily hours, so results don't depend on the day the tests run.
SAMPLE_PLACES = [
    ("hosp_001", "City General Hospital", "hospital", 40.7128, -74.0060, "123 Health Ave", "24/7"),
    ("bank_001", "Corner Bank", "bank", 40.7138, -74.0070, "45 Wall St", "09:00-17:00"),
    ("cafe_001", "Corner Coffee", "cafe", 40.7148, -74.0080, "100 Broadway", "07:00-19:00"),
]


@pytest.fixture(scope="session")
def _test_schema():
    # One private schema per run, even when two test processes share skip_test.
    schema = "skip_" + uuid.uuid4().hex
    with psycopg.connect(_test_url, autocommit=True) as admin:
        admin.execute(f"create schema {schema}")
        try:
            os.environ["DATABASE_URL"] = make_conninfo(_test_url, options=f"-csearch_path={schema}")
            yield
        finally:
            db.close()
            os.environ["DATABASE_URL"] = _test_url
            admin.execute(f"drop schema {schema} cascade")


@pytest.fixture(autouse=True, scope="session")
def _sample_places(_test_schema, tmp_path_factory):
    db.init()
    # Train once in isolation, independent of any locally saved model or training data.
    folder = tmp_path_factory.mktemp("skip")
    os.environ["PHOTO_DIR"] = str(folder / "photos")
    data_generation.CSV_PATH = str(folder / "synthetic.csv")
    model_training.MODEL_PATH = prediction.MODEL_PATH = str(folder / "model.joblib")
    model_training.FEATURE_NAMES_PATH = prediction.FEATURE_NAMES_PATH = str(folder / "features.json")
    model_training.METRICS_PATH = str(folder / "metrics.json")
    model_training.train_and_save()
    db.save_places(
        [
            dict(zip(("place_id", "name", "type", "latitude", "longitude", "address", "opening_hours"), p))
            | {"phone": "+12125550100", "timezone": "America/New_York"}
            for p in SAMPLE_PLACES
        ]
    )


@pytest.fixture(autouse=True)
def _reset_rate_limit():
    _buckets.clear()
    yield


@pytest.fixture
def client():
    with TestClient(app) as c:
        yield c


@pytest.fixture
def email():
    addr = f"test-{uuid.uuid4()}@example.com"
    yield addr
    db.run("delete from users where email = %s", addr)


@pytest.fixture
def client2_email():
    """A second, distinct user - for checking per-user isolation."""
    addr = f"other-{uuid.uuid4()}@example.com"
    yield addr
    db.run("delete from users where email = %s", addr)


def signup(client, email, password=PASSWORD, name="Test User", **more):
    return client.post("/signup", json={"name": name, "email": email, "password": password} | more)


def _close_open_checkin(user_id):
    active = db.get_active_checkin(user_id)
    if active:
        places_service.expire_checkin(active)


@pytest.fixture
def auth(client, email):
    """Signs up a fresh user and returns (token, user_id).

    Any open check-in is released on teardown so one test's active check-in
    can't leak into the next.
    """
    body = signup(client, email).json()
    user_id = body["user"]["userId"]
    yield body["token"], user_id
    _close_open_checkin(user_id)


@pytest.fixture
def auth_pair(client, email):
    """Signs up a fresh user and returns the full (access, refresh, user_id)."""
    body = signup(client, email).json()
    user_id = body["user"]["userId"]
    yield body["token"], body["refreshToken"], user_id
    _close_open_checkin(user_id)


def headers_for(token):
    return {"Authorization": f"Bearer {token}"}
