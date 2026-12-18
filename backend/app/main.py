from contextlib import asynccontextmanager

from fastapi import Depends, FastAPI
from pydantic import BaseModel

from app.ai import analytics as ai_analytics
from app.ai import explanation as ai_explanation
from app.ai import retraining
from app.ai import prediction as ai_prediction
from app.database import db
from app.routes.auth import router as auth_router
from app.routes.community import router as community_router
from app.routes.pages import is_contact_set, router as pages_router
from app.routes.photos import router as photos_router
from app.routes.places import router as places_router
from app.schemas.place import ActiveCheckInResponse, QueueResponse
from app.services import oauth_service, prediction_service
from app.services.background import start_background_tasks
from app.utils import email as email_utils
from app.utils import storage
from app.utils.deps import get_optional_user


@asynccontextmanager
async def lifespan(app: FastAPI):
    db.init()
    storage.prepare()
    ai_prediction.load_model()
    retraining.refresh()
    ai_analytics.build_cache()
    tasks = start_background_tasks()
    try:
        yield
    finally:
        for task in tasks:
            task.cancel()
        db.close()


app = FastAPI(title="Skip Backend API", lifespan=lifespan)
app.include_router(auth_router)
app.include_router(places_router)
app.include_router(community_router)
app.include_router(pages_router)
app.include_router(photos_router)

# --- Models ---

class PredictionResponse(BaseModel):
    predicted_wait: int
    crowd_level: str
    recent_report_count: int
    latest_report_at: str | None
    estimated_at: str
    confidence: str  # a sentence: how close estimates have come to reports
    reason: str

class HourlySlot(BaseModel):
    at: str
    day: str | None
    hour: str
    wait: int
    crowd_level: str

class BestTimeResponse(BaseModel):
    best_time: str
    best_at: str
    best_day: str | None = None  # None means today
    expected_wait: int
    all_predictions: list[HourlySlot]

class PlaceDetailsResponse(BaseModel):
    queue: QueueResponse
    prediction: PredictionResponse
    bestTime: BestTimeResponse | None
    activeCheckIn: ActiveCheckInResponse


class HealthResponse(BaseModel):
    backend: str
    database: str
    ai_module: str
    model_loaded: bool
    analytics_cached: bool
    llm_explanations: bool
    email_delivery: bool
    contact_address: bool
    photo_storage: bool
    google_sign_in: bool

# --- Endpoints ---

@app.get("/health", response_model=HealthResponse)
def health():
    db_status = db.status()
    return HealthResponse(
        backend="healthy",
        database=db_status,
        ai_module="active" if ai_prediction.is_model_loaded() else "mocked",
        model_loaded=ai_prediction.is_model_loaded(),
        analytics_cached=ai_analytics.is_cache_built(),
        llm_explanations=ai_explanation.is_enabled(),
        email_delivery=email_utils.is_configured(),
        contact_address=is_contact_set(),
        photo_storage=storage.is_configured(),
        google_sign_in=oauth_service.is_enabled(),
    )

@app.get("/places/{place_id}/details", response_model=PlaceDetailsResponse)
def get_details(place_id: str, user: dict | None = Depends(get_optional_user)):
    return prediction_service.details(place_id, user["user_id"] if user else None)


@app.get("/prediction/{place_id}", response_model=PredictionResponse)
def get_prediction(place_id: str):
    return PredictionResponse(**prediction_service.predict_for_place(place_id))

@app.get("/best-time/{place_id}", response_model=BestTimeResponse)
def get_best_time(place_id: str):
    return BestTimeResponse(**prediction_service.best_time_for_place(place_id))

@app.get("/analytics")
def get_analytics():
    return ai_analytics.get_analytics()

@app.get("/model-info")
def model_info():
    """Holdout accuracy of the currently loaded model, and what it was trained on."""
    snapshot = ai_prediction.current()
    if not snapshot.metrics:
        return {"trained": False, "detail": "No metrics recorded; model predates metric tracking."}
    return {"trained": True, "version": snapshot.version, **snapshot.metrics}

if __name__ == "__main__":
    import uvicorn
    uvicorn.run(app, host="0.0.0.0", port=8000)
