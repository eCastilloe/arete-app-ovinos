"""Host HU-32 exclusivamente local, con datos simulados y sin BD ni credenciales.

Desde api/: python -m uvicorn tests.hu32_preview:app --host 127.0.0.1 --port 8032
No se importa ni monta desde app.main. No desplegar este host de revisión.
"""

from datetime import datetime, timedelta, timezone
from pathlib import Path
import re
import secrets
from typing import Literal
from urllib.parse import parse_qs, urlencode, urlsplit
from uuid import UUID

from fastapi import FastAPI, HTTPException, Query, Request
from fastapi.responses import RedirectResponse
from fastapi.staticfiles import StaticFiles
from fastapi.templating import Jinja2Templates
from jinja2 import ChoiceLoader, Environment, FileSystemLoader, select_autoescape

from app.panel.hu32 import ActiveRanch, PanelError, PanelReader
from tests.fixtures.hu32.data import (
    CUTOFF_DATE, PHOTO_ORIGIN, PHOTO_URL, RANCHES, SCENARIOS,
    audit_page, expected_births,
)


API_ROOT = Path(__file__).resolve().parents[1]
FIXTURES = API_ROOT / "tests" / "fixtures" / "hu32"
environment = Environment(
    loader=ChoiceLoader([
        FileSystemLoader(FIXTURES),
        FileSystemLoader(API_ROOT / "app" / "templates" / "panel"),
    ]),
    autoescape=select_autoescape(["html"]),
)
templates = Jinja2Templates(env=environment)
app = FastAPI(title="HU-32 · Revisión local con datos simulados")
app.mount("/panel/static", StaticFiles(directory=API_ROOT / "app" / "static" / "panel", check_dir=False), name="panel_static")
app.mount("/fixture", StaticFiles(directory=FIXTURES), name="fixture")
app.mount("/fonts", StaticFiles(directory=API_ROOT.parent / "android" / "app" / "src" / "main" / "res" / "font"), name="fonts")

Scenario = Literal["normal", "empty", "denied", "expired", "error", "pending", "foreign"]


class FixtureTransport:
    """Respuestas en memoria con los contratos HU-31, HU-37 y HU-05."""

    def __init__(self, ranch_key: str = "a", scenario: str = "normal"):
        self.ranch_key = ranch_key
        self.scenario = scenario
        self.calls: list[str] = []

    async def get_json(self, path: str) -> dict | list:
        self.calls.append(path)
        if self.scenario == "denied":
            raise PanelError(403, "No tienes permiso para consultar estos datos.")
        if self.scenario == "expired":
            raise PanelError(401, "Tu sesión venció. Vuelve a iniciar sesión.")
        if self.scenario == "error":
            raise PanelError(503, "El servicio no está disponible. Inténtalo de nuevo.")

        parsed = urlsplit(path)
        if parsed.scheme or parsed.netloc:
            raise PanelError(502, "La prueba local solo acepta rutas de ejemplo.")
        ranch = RANCHES[self.ranch_key]
        birth_match = re.fullmatch(r"/partos/([\da-f-]+)/bitacora", parsed.path)
        if birth_match:
            if birth_match.group(1) != ranch["birth_id"]:
                raise PanelError(404, "No encontrado.")
            query = parse_qs(parsed.query)
            return audit_page(
                self.ranch_key,
                offset=int(query.get("desplazamiento", [0])[0]),
                limit=int(query.get("limite", [10])[0]),
                empty=self.scenario == "empty", pending=self.scenario == "pending",
                foreign=self.scenario == "foreign",
            )

        if parsed.path == f"/ranchos/{ranch['id']}/partos-esperados" and not parsed.query:
            if self.scenario == "foreign":
                # HU-37 no devuelve rancho_id: el servidor debe rechazar acceso ajeno.
                raise PanelError(404, "No se encontró información para el rancho activo.")
            return expected_births(self.ranch_key, empty=self.scenario == "empty")

        photo_match = re.fullmatch(r"/fotos/([\da-f-]+)/url", parsed.path)
        if photo_match:
            known_ids = {
                photo["id"]
                for entry in audit_page(self.ranch_key)["items"]
                for photo in entry["fotos"]
            }
            if photo_match.group(1) not in known_ids:
                raise PanelError(404, "No encontrado.")
            return {
                "foto_id": photo_match.group(1),
                "url": PHOTO_URL,
                "vence_en": (datetime.now(timezone.utc) + timedelta(minutes=5)).isoformat(),
            }
        raise PanelError(404, "La ruta no pertenece a los datos de prueba.")


def preview_url(view: str, ranch: str, scenario: str, *, offset: int = 0, limit: int = 10) -> str:
    return f"/preview/{view}?" + urlencode({
        "ranch": ranch, "scenario": scenario, "offset": offset, "limit": limit,
    })


@app.get("/")
def index():
    return RedirectResponse("/preview/audit")


@app.get("/preview/{view}")
async def preview(request: Request, view: str, ranch: Literal["a", "b"] = "a",
                  scenario: Scenario = "normal", offset: int = Query(default=0, ge=0),
                  limit: int = Query(default=10, ge=1, le=200)):
    if view not in {"audit", "expected"}:
        raise HTTPException(status_code=404)
    ranch_data = RANCHES[ranch]
    active_ranch = ActiveRanch(id=UUID(ranch_data["id"]), name=ranch_data["name"])
    reader = PanelReader(
        FixtureTransport(ranch, scenario).get_json,
        allowed_photo_origins=(PHOTO_ORIGIN,),
    )
    nonce = secrets.token_urlsafe(24)
    context = {
        "ranch": active_ranch, "ranch_name": active_ranch.name,
        "birth_id": ranch_data["birth_id"], "view": view,
        "today": CUTOFF_DATE, "error": None, "audit": None, "schedule": None,
        "csp_nonce": nonce, "scenario_label": dict(SCENARIOS)[scenario],
        "prev_url": None, "next_url": None,
        "preview_navigation": [{
            "label": label, "url": preview_url(target, ranch, scenario), "active": target == view,
        } for target, label in (("audit", "Bitácora"), ("expected", "Partos esperados"))],
        "preview_ranches": [{
            "label": data["name"], "url": preview_url(view, key, scenario), "active": key == ranch,
        } for key, data in RANCHES.items()],
        "preview_scenarios": [{
            "label": label, "url": preview_url(view, ranch, key), "active": key == scenario,
        } for key, label in SCENARIOS],
        "preview_pagination_url": preview_url("audit", ranch, scenario, limit=1),
    }
    status = 200
    try:
        if view == "audit":
            context["audit"] = await reader.audit(
                active_ranch, UUID(ranch_data["birth_id"]), offset=offset, limit=limit,
            )
            total = context["audit"]["total"]
            if offset > 0:
                context["prev_url"] = preview_url(view, ranch, scenario, offset=max(0, offset - limit), limit=limit)
            if offset + limit < total:
                context["next_url"] = preview_url(view, ranch, scenario, offset=offset + limit, limit=limit)
            context["audit"]["previous_url"] = context["prev_url"]
            context["audit"]["next_url"] = context["next_url"]
            for entry in context["audit"]["entries"]:
                for photo in entry["photos"]:
                    if photo["url"]:
                        photo["state_label"] = "Evidencia simulada · Ilustración de prueba, no es una foto real"
        else:
            context["schedule"] = await reader.expected(active_ranch, CUTOFF_DATE)
    except PanelError as exc:
        context["error"] = exc
        status = exc.status

    return templates.TemplateResponse(
        request=request, name=f"hu32/{view}.html", context=context, status_code=status,
        headers={
            "Cache-Control": "no-store",
            "Content-Security-Policy": (
                "default-src 'self'; "
                f"style-src 'self' 'nonce-{nonce}'; "
                f"img-src 'self' {PHOTO_ORIGIN}; "
                "font-src 'self'; script-src 'none'; connect-src 'none'; "
                "object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'"
            ),
            "Referrer-Policy": "no-referrer",
            "X-Content-Type-Options": "nosniff",
        },
    )


if __name__ == "__main__":
    import uvicorn

    uvicorn.run(app, host="127.0.0.1", port=8032)
