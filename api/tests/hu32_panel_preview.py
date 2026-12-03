"""Revisión visual del router HU-32 real, con sesión/datos ficticios SOLO locales.

python -m uvicorn tests.hu32_panel_preview:app --host 127.0.0.1 --port 8033
Entrar en /fixture/login. No desplegar ni importar desde app.main.
"""
import os
from datetime import date
from urllib.parse import parse_qs, urlsplit
from uuid import UUID

os.environ["DATABASE_URL"] = "postgresql+psycopg://x:x@localhost/x"
os.environ["JWT_SECRET"] = "hu32-preview-local-sin-credenciales-123456789"

import httpx
from fastapi import Request
from fastapi.responses import RedirectResponse

from app.main import app
from app.routers import panel, panel_hu32
from app.seguridad import crear_access_token
from tests.fixtures.hu32.data import RANCHES, audit_page, expected_births

UID = "11111111-1111-1111-1111-111111111111"
RANCH_ROWS = [{"id": UUID(row["id"]), "nombre": row["name"], "municipio": None,
               "estado_mx": "Jalisco"} for row in RANCHES.values()]
panel.contexto_asociacion = lambda uid: ([{"id": UUID(UID), "nombre": "Asociación simulada", "rol": "tecnico"}], RANCH_ROWS)
panel.templates.env.globals["preview"] = True
panel_hu32.server_date = lambda: date(2026, 11, 29)
panel_hu32.expected_available = lambda request: request.query_params.get("scenario") != "unavailable"


async def fixture_api(request, method, path, **kwargs):
    assert method == "GET", "Este host solo permite consultas simuladas"
    scenario = request.query_params.get("scenario")
    if scenario in ("denied", "expired", "error"):
        return httpx.Response({"denied": 403, "expired": 401, "error": 503}[scenario], json={})
    parsed = urlsplit(path)
    query = parse_qs(parsed.query)
    if parsed.path == "/auth/yo":
        return httpx.Response(200, json={"ranchos": [
            {"rancho_id": ranch["id"], "puede_corregir": False}
            for ranch in RANCHES.values()]})
    for key, ranch in RANCHES.items():
        if parsed.path == f"/partos/{ranch['birth_id']}/bitacora":
            return httpx.Response(200, json=audit_page(key,
                offset=int(query["desplazamiento"][0]), limit=int(query["limite"][0]),
                pending=True, empty=scenario == "empty"))
        if parsed.path == f"/ranchos/{ranch['id']}/partos-esperados":
            rows = expected_births(key, empty=scenario == "empty")
            if scenario == "only-overdue":
                rows = [row for row in rows if row["alerta"] == "vencido_sin_parto"]
            elif scenario == "only-week":
                rows = [row for row in rows if row["alerta"] != "vencido_sin_parto"]
            return httpx.Response(200, json=rows)
        if parsed.path == f"/ranchos/{ranch['id']}/partos":
            return httpx.Response(200, json=[] if scenario == "empty" else [{
                "id": ranch["birth_id"], "madre_id": ranch["mother_id"],
                "madre_folio": ranch["folio"], "fecha_parto": "2026-11-12",
                "tipo_parto": "gemelar", "crias_nacidas": 2, "crias_vivas": 2,
                "estado": "corregido", "alta_extemporanea": True,
            }])
    return httpx.Response(404, json={})


panel.api = fixture_api


@app.get("/fixture/login", include_in_schema=False)
def fixture_login(request: Request):
    response = RedirectResponse("/panel/partos", status_code=303)
    panel.cookie(response, request, panel.TOKEN, crear_access_token(UID))
    panel.cookie(response, request, panel.CSRF, "csrf-solo-prueba-local")
    response.delete_cookie(panel.ACTIVO, path="/panel")
    return response
