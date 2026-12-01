"""Host de revisión local HU30. NO se importa ni monta desde app.main.

Desde api/: python -m uvicorn tests.hu30_preview:app --host 127.0.0.1 --port 8030
Los datos y los envíos son simulados. No usa BD, JWT, Render ni Supabase.
"""
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo

from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import RedirectResponse
from fastapi.staticfiles import StaticFiles
from fastapi.templating import Jinja2Templates
from jinja2 import ChoiceLoader, Environment, FileSystemLoader, select_autoescape

API_ROOT = Path(__file__).resolve().parents[1]
FIXTURES = API_ROOT / "tests" / "fixtures" / "hu30"
environment = Environment(
    loader=ChoiceLoader([
        FileSystemLoader(FIXTURES),
        FileSystemLoader(API_ROOT / "app" / "templates" / "panel"),
    ]),
    autoescape=select_autoescape(["html"]),
)
templates = Jinja2Templates(env=environment)
app = FastAPI(title="HU30 · Prueba local sin datos reales")
app.mount("/panel/static/hu30", StaticFiles(directory=API_ROOT / "app" / "static" / "panel" / "hu30"))
app.mount("/fixture", StaticFiles(directory=FIXTURES))
app.mount("/fonts", StaticFiles(directory=API_ROOT.parent / "android" / "app" / "src" / "main" / "res" / "font"))

RANCH_ID = "00000000-0000-4000-8000-000000000030"
MOTHER_ID = "00000000-0000-4000-8000-000000000079"
OTHER_MOTHER_ID = "00000000-0000-4000-8000-000000000080"


def preview_context(mode: str, can_correct: bool = True):
    today = datetime.now(ZoneInfo("America/Mexico_City")).date()
    previous_month = today.replace(day=1).toordinal() - 1
    birth_date = today.fromordinal(previous_month).replace(day=12).isoformat()
    return {
        "mode": mode,
        "today": today.isoformat(),
        "ranch_name": "Rancho de ejemplo",
        "can_correct": can_correct,
        "correction_available": False,
        "original_mother": "79 · Lucera",
        "mothers": [
            {"id": MOTHER_ID, "label": "79 · Lucera"},
            {"id": OTHER_MOTHER_ID, "label": "80 · Canela"},
        ],
        "initial": {
            "id": "00000000-0000-4000-8000-000000000031",
            "ranchId": RANCH_ID,
            "motherId": MOTHER_ID if mode == "correction" else "",
            "birthDate": birth_date if mode == "correction" else "",
            "lambs": [
                {
                    "key": f"original-{index}",
                    "id": f"00000000-0000-4000-8000-00000000010{index}",
                    "sex": "H" if index == 1 else "M",
                    "alive": True,
                    "weight": 3.2 if mode == "correction" else "",
                    "folio": f"79-{index}" if mode == "correction" else "",
                    "original": mode == "correction",
                }
                for index in range(1, 4 if mode == "correction" else 2)
            ],
        },
    }


@app.get("/")
def index():
    return RedirectResponse("/preview/late")


@app.get("/preview/{mode}")
def preview(request: Request, mode: str, denied: bool = False, fail_photo: bool = False):
    if mode not in {"late", "correction"}:
        raise HTTPException(404)
    return templates.TemplateResponse(
        request=request,
        name="hu30/birth_form.html",
        context={**preview_context(mode, not denied), "fail_photo": fail_photo},
        headers={
            "Cache-Control": "no-store",
            "Content-Security-Policy": "default-src 'self'; img-src 'self' blob:; object-src 'none'; frame-ancestors 'none'",
        },
    )
