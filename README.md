# Skip

Skip is an Android app that helps you decide **where to go and when to visit** when a
queue could change your plans. Open the nearby map to compare cafés, restaurants, banks,
and other places by estimated wait. If you already know where you're going, look it up
and check whether a quieter time is coming up.

Each estimate starts with a typical wait for that kind of place and time of day. Recent
community reports help adjust it, and Skip shows how many reports contributed and how
recent they are. When there are no recent reports, the app labels the estimate as a
typical wait.

| Nearby | Search | Saved | Profile |
| --- | --- | --- | --- |
| <img src="docs/screenshots/nearby.png" alt="Map and nearby wait times" width="190"> | <img src="docs/screenshots/search.png" alt="Search filters and wait estimates" width="190"> | <img src="docs/screenshots/saved.png" alt="Saved places and quiet alerts" width="190"> | <img src="docs/screenshots/profile.png" alt="Profile and visit activity" width="190"> |

The screenshots use a sample account and sample waits.

## What Skip does

- **Compare nearby places.** Browse the map or a ranked list to see estimated wait
  times and crowd levels before choosing where to go.
- **Find a specific place.** Search by name, including Tamil and English variants
  where OpenStreetMap has both, and narrow results by place type.
- **Pick a quieter time.** Compare hourly estimates during opening hours and see
  which time Skip recommends.
- **Save places you visit often.** Keep them in one list and enable alerts for
  quieter periods.
- **Share what you see.** Check in, submit wait reports, and leave reviews or
  photos. See your visit history and contributions in your profile.

## Project layout

| Folder | What it is |
|---|---|
| `app/` | Android app (Kotlin, Jetpack Compose) |
| `backend/` | API (Python, FastAPI) with Postgres and a scikit-learn wait model |
| `render.yaml` | Backend deployment to Render |

The map is [MapLibre](https://maplibre.org) with free tiles from
[OpenFreeMap](https://openfreemap.org). Neither needs a key.

## Run it locally

Install Docker with Compose for the backend, and Android Studio with the Android 37.1 SDK
for the app. Use JDK 21 for the Gradle wrapper and Python 3.12 for local imports and tests.

**Backend.** With Docker running:

```bash
docker compose up --build
```

The API listens on [localhost:8000](http://localhost:8000), with interactive docs at
[`/docs`](http://localhost:8000/docs). The default configuration is for local development.
For optional Gemini explanations, copy the root `.env.example` to `.env` and set
`GEMINI_API_KEY`. Keep credentials and signing files private.

**Places.** A new database has none. Load a city from OpenStreetMap, once:

```bash
curl -O https://download.bbbike.org/osm/bbbike/NewYork/NewYork.osm.pbf
```

```bash
cd backend
python3.12 -m venv .venv
source .venv/bin/activate
python -m pip install -r requirements-import.txt
test -f .env || cp .env.example .env
python -m app.import_places ../NewYork.osm.pbf
```

It writes to the `DATABASE_URL` in `backend/.env`. About 22,000 places take up 6 MB. Any
extract from [BBBike](https://download.bbbike.org/osm/bbbike/) (cities) or
[Geofabrik](https://download.geofabrik.de) (countries) works. Cities add up, so load as
many as you like.

For Chennai, this Overpass query fetches the supported place types. Import the
resulting `Chennai.osm` file with the same command. The bounding box lists the
south, west, north and east edges.

```bash
curl https://overpass-api.de/api/interpreter -o Chennai.osm --data-urlencode 'data=[out:xml][timeout:180][bbox:12.75,79.95,13.30,80.36];(nwr[amenity~"^(hospital|bank|cafe|restaurant|fast_food|townhall|post_office)$"][~"^name(:(ta|en))?$"~"."];nwr[shop=mall][~"^name(:(ta|en))?$"~"."];);(._;>;);out body;'
```

Place data is © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright).
The map shows the required attribution.

The importer keeps OpenStreetMap's `name`, `name:ta` and `name:en` spellings.
Reimport an existing extract to populate alternate names for previously loaded
places. This updates the same place IDs and keeps saved places, reviews and reports.
Search shows 20 results at a time. Tap **Show more** to continue through the
nearest 200 matches ranked by the server.

**App.** Open the project in Android Studio and run it on an emulator. It finds the
backend on this machine by itself. On Android 17, tap **Allow local network access**
on the connection screen and allow the system permission when prompted.

**On a real phone**, on the same Wi-Fi as your Mac, with Postgres running locally:

```bash
createdb skip
```

```bash
./phone-test.sh
```

It builds the app for your Mac's current address, starts the server and prints a link to
open on the phone. Import places into that database too, as above. Run it again when the
Mac's address changes. This is for testing only: the connection isn't encrypted, and
anyone on the same Wi-Fi can reach the server while it runs.

Debug builds identify local addresses and `.local` names automatically. If your local
server uses another DNS name, pass `-PskipLocalBackend=true` alongside `-PskipApiUrl`.

## Test it

Backend tests use a separate local PostgreSQL database. With the Docker setup,
create it once from the project root.

```bash
docker compose up -d --wait db
docker compose exec db createdb -U skip skip_test
```

Set `TEST_DATABASE_URL` in `backend/.env` as shown in `backend/.env.example` or
pass it when running the tests. For a native Postgres installation, use
`createdb skip_test` and your local credentials.

```bash
cd backend
TEST_DATABASE_URL=postgresql://skip:skip@localhost:5432/skip_test python -m pytest tests -q
```

Each run creates and removes its own schema. The suite refuses to run without
a local `skip_test` URL and never uses the app's `DATABASE_URL`.

```bash
./gradlew testDebugUnitTest lintDebug
```

Android builds use the Android 37.1 SDK. Install it from Android Studio's SDK Manager.

`./gradlew connectedDebugAndroidTest` covers encrypted token storage and needs a device
or emulator. It uninstalls the app from that device afterwards.

## How the wait is estimated

`backend/app/services/wait_service.py` produces every wait shown in the app. It starts
from the model's typical wait for that kind of place and hour, then blends in reports from
the last two hours.

“Typical wait” means there are no recent reports for this place. Otherwise the app
shows how many people's reports contributed and when the newest one arrived. Each
person counts once per place. Times are shown on the place's own clock.

“Best time to go” covers up to 12 slots in the current or next opening session.
It starts now or at opening, then checks each hour until closing. The chart scrolls
to the server's recommended slot and you can tap another bar to compare.

Quiet alerts use the saved place's typical wait averaged over its open hours
from 8 AM to 9 PM local time. An open place qualifies when the wait is under
15 minutes or at least 30% below that average. If the average is unavailable,
only the 15-minute rule applies. Alerts are limited to one per place per day.

### Model updates

The Docker image includes a synthetic fallback (version 0). While running, the API
checks for training data at startup and every 15 minutes. Once 500 reports are
available, a background worker fits the forest on those reports plus the synthetic
data. Subsequent updates require changed report data and at least 24 hours since
publication. A sleeping host catches up when it wakes. A PostgreSQL transaction
lock lets only one replica train at a time.

Each candidate must beat the mean-wait baseline on a mixed holdout. This check
doesn't guarantee an improvement on real waits. Check `GET /model-info` for the
active version, training time, row counts, overall error and `real_mae` (minutes
of average absolute error on held-out reports, when available).

The trainer computes the forest's result for each category, weekday, hour and
queue interval. The API looks up those values and still blends in recent reports
on every request. PostgreSQL keeps the two newest versions of the prediction
table and metrics. The publishing worker switches after commit, and other workers
pick up updates on their next check. Deploys can reuse them without writing files
inside the image. If training fails, the current model stays active.

Configure `MIN_REAL_ROWS_FOR_TRAINING` (default 500) and
`MODEL_RETRAIN_INTERVAL_SECONDS` (default 86400) in the backend environment.
Set the interval to 0 to pause scheduled training. Startup still loads the latest
valid version. `python -m app.ai.model_training` builds the local fallback only.

### Place details and search

`GET /places/{place_id}/details` returns the queue, prediction, recommended time
and the signed-in viewer's active check-in. When no opening is known for the next
week, `bestTime` is null. Android separately loads photos, reports and the first
two reviews. The original endpoints remain available. Review pages accept
`limit` (1–100) and `offset`, and retain the overall rating and count.

The API creates a native PostgreSQL GiST index for nearby searches and partial
indexes for visible reviews and comparable wait reports at startup. No database
extensions are required. Searches and common detail reads taking at least
250 ms log the operation name and elapsed time. Logs omit SQL and parameters
to keep locations and search terms private.

## Deploy the backend for free

1. Push this repo to GitHub.
2. Create a [Supabase](https://supabase.com) project in an East US region. Under
   **Connect**, copy the **Session pooler** address and fill in the database password.
3. In [Render](https://render.com), choose **New > Blueprint** and pick the repo. Paste
   the address as `DATABASE_URL`.
4. Open `https://<your-service>.onrender.com/health`. `database` should say `connected`.

5. Load places: set `DATABASE_URL` in `backend/.env` to the Supabase address and run the
   import above. Point it back at your local database afterwards.

Tables are created on first start. On the free plans the
backend sleeps after 15 quiet minutes and takes about a minute to wake, and Supabase
pauses a project after a week with little activity.

### Email, privacy policy and Google Play

The backend also serves these pages, which Google Play asks for:

| Page | Where Play Console wants it |
|---|---|
| `/privacy` | Privacy policy |
| `/delete-account` | Data safety > account deletion link |
| `/terms`, `/help` | Linked from the app |

Set these in Render. `/health` shows whether the first three are in place:

| Variable | What it does |
|---|---|
| `CONTACT_EMAIL` | Contact address on those pages. It is public, so don't use a private one. Reports about posts are emailed here too |
| `BREVO_API_KEY`, `EMAIL_FROM` | Sends confirmation and password reset links through [Brevo](https://www.brevo.com). Until they are set, password reset is unavailable and nobody has to confirm their email |
| `SUPABASE_URL`, `SUPABASE_SECRET_KEY` | Stores photos, see below |
| `GOOGLE_CLIENT_ID` | Turns on Google sign-in, see below |
| `OPERATOR_NAME` | Optional: the person or company running Skip |

### Photos and reported posts

Photos go into the Supabase project that already holds the database. Under **Settings >
API Keys**, copy the project URL and a *secret* key (`sb_secret_...`) into `SUPABASE_URL`
and `SUPABASE_SECRET_KEY`. The server makes the bucket itself. Until both are set, adding
a photo says photos aren't available.

People can report reviews and photos. The first report sends an email to `CONTACT_EMAIL`
with a private link to keep the post, remove it, or remove everything from that person
and stop them posting. After three people report a post it is hidden until you decide.
Google Play expects reports to be handled promptly, so use an inbox you read.

### Google sign-in

Free, set up once in [Google Cloud](https://console.cloud.google.com/apis/credentials):

1. Create a project and fill in the consent screen with the `/privacy` and `/terms` links.
2. Create an OAuth client of type **Web application**. Its ID is the one used below.
3. Create another of type **Android**, with the app's ID (`applicationId` in
   `app/build.gradle.kts`) and its signing certificate's SHA-1, which
   `./gradlew signingReport` prints. Add one for debug and one for release; with Play App
   Signing, the release SHA-1 is in Play Console. Nothing needs copying from these.
4. Set the web client ID as `GOOGLE_CLIENT_ID` on the backend, and build the app with
   `-PskipGoogleClientId=<the same ID>`. Without it the app leaves the button out.

### Keep the policy true

The policy describes what the code does today. Update it whenever that changes, and have
a lawyer read it and the terms before launch.

## Build a release

```bash
KEYSTORE_PATH=/path/to/key.jks STORE_PASSWORD=... KEY_PASSWORD=... ./gradlew bundleRelease -PskipApiUrl=https://your-server/ -PskipGoogleClientId=your-web-client-id
```

The build stops if the address is missing or isn't HTTPS. The key alias must be `upload`.

## Licenses and attribution

Skip's source code is available under the [MIT License](LICENSE).

The bundled [Outfit font](app/src/main/assets/licenses/outfit.txt) and
[MapLibre Native notices](app/src/main/assets/licenses/maplibre-native.txt) include their
license terms. Map tiles come from [OpenFreeMap](https://openfreemap.org/), and
OpenStreetMap's [data license and attribution](https://www.openstreetmap.org/copyright)
apply to the imported place data.
