import os


def public_url() -> str:
    """This server's address, for links in emails.

    Render sets RENDER_EXTERNAL_URL itself; PUBLIC_URL is for other hosts and domains.
    """
    url = os.getenv("PUBLIC_URL") or os.getenv("RENDER_EXTERNAL_URL") or "http://localhost:8000"
    return url.rstrip("/")
