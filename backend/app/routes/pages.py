"""Web pages: the policies Google Play asks for, help, and the two account forms."""

import os
from datetime import datetime
from html import escape
from pathlib import Path
from string import Template
from urllib.parse import quote
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Request
from fastapi.responses import FileResponse, HTMLResponse

from app.services import places_service
from app.utils import storage

router = APIRouter(include_in_schema=False)

_DIR = Path(__file__).parent.parent / "pages"
_LAYOUT = Template((_DIR / "layout.html").read_text())
_TITLES = {
    "privacy": "Privacy Policy",
    "terms": "Terms of Service",
    "help": "Help Center",
    "reset-password": "Choose a new password",
    "delete-account": "Delete your Skip account",
    "verify-email": "Confirm your email",
    "moderate": "Reported post",
}
_HEADERS = {
    "Content-Security-Policy": (
        "default-src 'none'; style-src 'unsafe-inline'; script-src 'self'; connect-src 'self'; "
        "form-action 'none'; frame-ancestors 'none'; base-uri 'none'; "
        f"img-src {storage.public_origin()}"
    ),
    "Referrer-Policy": "no-referrer",
}


def is_contact_set() -> bool:
    return bool(os.getenv("CONTACT_EMAIL"))


def _contact() -> str:
    address = escape(os.getenv("CONTACT_EMAIL", ""))
    return f'<a href="mailto:{address}">{address}</a>' if address else "our contact address (coming soon)"


def _page(name: str):
    def page():
        operator = escape(os.getenv("OPERATOR_NAME", ""))
        body = Template((_DIR / f"{name}.html").read_text()).substitute(
            contact=_contact(), run_by=f"Skip is run by {operator}. " if operator else ""
        )
        return HTMLResponse(_LAYOUT.substitute(title=_TITLES[name], body=body), headers=_HEADERS)

    return page


for _name in _TITLES:
    router.add_api_route(f"/{_name}", _page(_name), methods=["GET"])


@router.get("/place/{place_id}")
def place_page(place_id: str):
    """What a shared link opens for someone who may not have the app."""
    place = places_service.get_place(place_id)
    hours = "Open now" if place.isOpen else "Closed now" if place.hoursListed else "Probably closed now"
    source = "Typical wait"
    if place.latestReportAt:
        count = place.recentReportCount
        latest = datetime.fromisoformat(place.latestReportAt).astimezone(ZoneInfo(place.timezone))
        source = f"{count} recent report{'s' if count != 1 else ''} · latest at {latest:%-I:%M %p %Z}"
    # Everything here comes from a map anyone can edit, hence the escaping.
    body = Template((_DIR / "place.html").read_text()).substitute(
        address=escape(place.address),
        status=f"About {place.estimatedWait} min wait" if place.isOpen else hours,
        detail=f"{hours} · {source}" if place.isOpen else "",
        place_id=quote(place.placeId, safe=""),
    )
    return HTMLResponse(_LAYOUT.substitute(title=escape(place.name), body=body), headers=_HEADERS)


@router.get("/forms.js")
@router.get("/moderate.js")
def script(request: Request):
    return FileResponse(_DIR / request.url.path.lstrip("/"), media_type="text/javascript")
