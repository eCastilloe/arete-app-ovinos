"""QA local del panel HU16/HU30 real con API simulada, sin BD ni Storage.

python -m uvicorn tests.hu30_panel_preview:app --host 127.0.0.1 --port 8130
Abrir /__preview. No importar desde app.main ni desplegar este host.
"""
import os
from uuid import uuid4

os.environ.setdefault("DATABASE_URL", "postgresql+psycopg://x:x@localhost/x")
os.environ.setdefault("JWT_SECRET", "secreto-solo-para-pruebas-con-longitud-suficiente-123")

import httpx
from fastapi import Request
from fastapi.responses import RedirectResponse

from app.config import settings
from app.main import app
from app.routers import panel
from app.seguridad import crear_access_token

RANCH_A = "00000000-0000-4000-8000-000000000030"
RANCH_B = "00000000-0000-4000-8000-000000000040"
MOTHER = "00000000-0000-4000-8000-000000000079"
RANCHES = [{"id": RANCH_A, "nombre": "Rancho de prueba A"}, {"id": RANCH_B, "nombre": "Rancho de prueba B"}]
births = {}
panel.contexto_asociacion = lambda uid: ([{"rol": "tecnico"}], RANCHES)
panel.templates.env.globals["hu30_preview_warning"] = True
settings.supabase_url = "https://prueba.supabase.co"


async def simulated_api(request, method, path, **kwargs):
    if path == "/auth/yo":
        return httpx.Response(200, json={"ranchos": [
            {"rancho_id": r["id"], "puede_corregir": True} for r in RANCHES]})
    if path.endswith("/animales"):
        ranch = path.split("/")[2]
        return httpx.Response(200, json={"rancho_id": ranch, "total": 1, "items": [
            {"id": MOTHER, "rancho_id": ranch, "folio": "79", "nombre": "Lucera de prueba",
             "sexo": "H", "situacion": "activo", "es_externo": False}]})
    if path.endswith("/altas-extemporaneas"):
        body = kwargs["json"]
        birth = {"id": body["id"], "rancho_id": path.split("/")[2], "alta_extemporanea": True,
                 "correccion_origen_id": str(uuid4()), "madre_folio": "79",
                 "fecha_parto": body["fecha_parto"], "crias_nacidas": len(body["crias"]),
                 "fotos": [{**photo, "estado_subida": "pendiente"} for photo in body["fotos"]]}
        births[birth["id"]] = birth
        return httpx.Response(201, json=birth)
    if path.startswith("/partos/"):
        birth = births.get(path.split("/")[-1])
        return httpx.Response(200 if birth else 404, json=birth or {})
    if path == "/fotos/firma":
        # Nunca emite una firma real ni envía el archivo: permite revisar el fallo
        # de evidencia conservando el alta, usando las rutas reales del panel.
        return httpx.Response(503, json={"codigo": "ALMACENAMIENTO_NO_DISPONIBLE"})
    return httpx.Response(404, json={"detail": "Ruta no simulada"})


panel.api = simulated_api


@app.get("/__preview", include_in_schema=False)
def start(request: Request):
    response = RedirectResponse("/panel/altas-extemporaneas", status_code=303)
    panel.cookie(response, request, panel.TOKEN,
                 crear_access_token("00000000-0000-4000-8000-000000000001"))
    panel.cookie(response, request, panel.CSRF, "csrf-solo-para-preview-local")
    panel.cookie(response, request, panel.ACTIVO, RANCH_A)
    return response
