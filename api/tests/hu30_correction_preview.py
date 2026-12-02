"""Ensayo visual HU-30 con rutas reales y datos de prueba en memoria.

Desde api/: python -m uvicorn tests.hu30_correction_preview:app --host 127.0.0.1 --port 8131
Abrir /__preview (reinicia los ejemplos) o /__preview?scenario=photo-fail.
Escenarios: normal, photo-fail, apply-fail, lost-apply, denied, inactive-mother.

NO importar desde app.main ni desplegar. No usa una BD ni conecta con Storage.
Solo sustituye el transporte externo: panel.api devuelve contratos ficticios y
un módulo de arranque exclusivo de este host desvía el PUT firmado a una ruta
local que comprueba tamaño y SHA-256. El formulario, servicio de corrección,
transporte y rutas del panel son los de producción. Esto no acredita RLS,
Supabase/CORS ni las transacciones reales de HU-28.
"""
import copy
import hashlib
import os
from datetime import datetime, timedelta, timezone
from urllib.parse import urlsplit
from uuid import uuid4

# Un host de pruebas nunca debe reutilizar credenciales del entorno del equipo.
os.environ["DATABASE_URL"] = "postgresql+psycopg://preview:preview@127.0.0.1:1/preview"
os.environ["JWT_SECRET"] = "hu30-preview-local-sin-datos-reales-123456789"
os.environ["SUPABASE_URL"] = "https://hu30-preview.invalid"
os.environ["SUPABASE_SERVICE_KEY"] = ""

import httpx
from fastapi import HTTPException, Request
from fastapi.responses import HTMLResponse, JSONResponse, RedirectResponse, Response

from app.config import settings
from app.main import app
from app.routers import panel
from app.schemas.animal import hoy_jalisco
from app.seguridad import crear_access_token

RANCH_A = "00000000-0000-4000-8000-000000000030"
RANCH_B = "00000000-0000-4000-8000-000000000040"
BIRTH_A = "00000000-0000-4000-8000-000000000031"
BIRTH_B = "00000000-0000-4000-8000-000000000041"
MOTHER_A = "00000000-0000-4000-8000-000000000079"
MOTHER_B = "00000000-0000-4000-8000-000000000080"
OTHER_MOTHER = "00000000-0000-4000-8000-000000000081"
USER = "00000000-0000-4000-8000-000000000001"
ASSOCIATION = "00000000-0000-4000-8000-000000000002"
ORIGIN = "https://hu30-preview.invalid"
CSRF = "csrf-exclusivo-de-prueba-local"
RANCHES = [
    {"id": RANCH_A, "nombre": "Rancho de prueba A", "asociacion_id": ASSOCIATION},
    {"id": RANCH_B, "nombre": "Rancho de prueba B", "asociacion_id": ASSOCIATION},
]
SCENARIOS = {"normal", "photo-fail", "apply-fail", "lost-apply", "denied", "inactive-mother"}
state = {"scenario": "normal", "births": {}, "corrections": {}, "photos": {},
         "signature_failures": 0, "apply_failures": 0, "events": []}


def now():
    return datetime.now(timezone.utc).isoformat()


def snapshot(birth):
    return {"parto": {k: copy.deepcopy(v) for k, v in birth.items() if k not in {"crias", "fotos"}},
            "crias": [dict(c, id=f"00000000-0000-4000-8000-0000000002{c['orden']:02d}",
                           parto_id=birth["id"], rancho_id=birth["rancho_id"])
                      for c in birth["crias"]]}


def reset(scenario="normal"):
    date = (hoy_jalisco().replace(day=1) - timedelta(days=1)).replace(day=12).isoformat()
    births = {}
    for birth_id, ranch_id, mother_id, folio in (
            (BIRTH_A, RANCH_A, MOTHER_A, "79"), (BIRTH_B, RANCH_B, MOTHER_B, "80")):
        births[birth_id] = {
            "id": birth_id, "rancho_id": ranch_id, "madre_id": mother_id,
            "madre_folio": folio, "fecha_parto": date, "tipo_parto": "triple",
            "crias_nacidas": 3, "crias_vivas": 3, "estado": "registrado",
            "alta_extemporanea": False, "evento_reproductivo_id": None,
            "correccion_origen_id": None, "bloqueado": True,
            "resumen": "3 crías vivas", "fotos": [],
            "crias": [
                {"orden": order, "sexo": "H" if order == 1 else "M", "nacio_vivo": True,
                 "peso_nacimiento_kg": round(3.2 + index / 10, 1),
                 "cria_id": f"00000000-0000-4000-8000-0000000001{order:02d}",
                 "folio": f"{folio}-{order}",
                 "observaciones": "Vigilar lactancia" if order == 1 else None}
                for index, order in enumerate((1, 3, 5))
            ],
        }
    state.update(scenario=scenario, births=births, corrections={}, photos={},
                 signature_failures=0, apply_failures=0, events=[])


def response(status, payload):
    return httpx.Response(status, json=copy.deepcopy(payload))


def failure(status, detail, code=None, **extra):
    return response(status, {"detalle": detail, **({"codigo": code} if code else {}), **extra})


def find_photo(photo_id):
    return next((p for c in state["corrections"].values() for p in c["fotos"] if p["id"] == photo_id), None)


async def simulated_api(request, method, path, **kwargs):
    """Doble del contrato: no llama a la API ni a la BD reales."""
    clean = urlsplit(path).path
    parts = clean.strip("/").split("/")
    body = kwargs.get("json") or {}
    active = request.cookies.get(panel.ACTIVO, RANCH_A)
    state["events"].append({"method": method, "path": clean})
    if clean == "/auth/yo":
        return response(200, {"ranchos": [
            {"rancho_id": ranch["id"], "puede_corregir": state["scenario"] != "denied"}
            for ranch in RANCHES]})
    if parts[0] == "ranchos" and len(parts) == 3 and parts[2] == "animales":
        ranch = parts[1]
        mother = MOTHER_A if ranch == RANCH_A else MOTHER_B
        animals = [{"id": mother, "rancho_id": ranch, "folio": "79" if ranch == RANCH_A else "80",
                    "nombre": "Lucera de prueba", "sexo": "H", "situacion": "activo", "es_externo": False},
                   {"id": OTHER_MOTHER, "rancho_id": ranch, "folio": "81", "nombre": "Canela de prueba",
                    "sexo": "H", "situacion": "activo", "es_externo": False}]
        if state["scenario"] == "inactive-mother":
            animals = animals[1:]
        return response(200, {"rancho_id": ranch, "items": animals, "total": len(animals)})
    if parts[0] == "animales" and len(parts) == 2:
        ranch = RANCH_A if parts[1] == MOTHER_A else RANCH_B
        return response(200, {"id": parts[1], "rancho_id": ranch, "folio": "79" if ranch == RANCH_A else "80",
                              "nombre": "Lucera de prueba", "sexo": "H", "situacion": "vendido",
                              "es_externo": False})
    if parts[0] == "ranchos" and len(parts) == 3 and parts[2] == "partos":
        return response(200, [b for b in state["births"].values() if b["rancho_id"] == parts[1]])
    if parts[0] == "partos" and len(parts) >= 2:
        birth = state["births"].get(parts[1])
        if birth is None:
            return failure(404, "Parto de prueba no encontrado")
        if len(parts) == 2 and method == "GET":
            return response(200, birth)
        if len(parts) == 3 and parts[2] == "correcciones" and method == "POST":
            if birth["rancho_id"] != active:
                return failure(404, "Parto de otro rancho")
            pending = next((c for c in state["corrections"].values()
                            if c["parto_id"] == birth["id"] and c["estado"] == "solicitada"), None)
            if pending:
                return failure(409, "Este parto ya tiene una corrección pendiente", "CORRECCION_EN_CURSO",
                               correccion_id=pending["id"])
            correction_id = str(uuid4())
            proposed = {k: copy.deepcopy(v) for k, v in body.items() if k not in {"motivo", "fotos"}}
            correction = {
                "id": correction_id, "rancho_id": birth["rancho_id"], "parto_id": birth["id"],
                "tipo": "correccion_datos", "estado": "solicitada", "motivo": body["motivo"],
                "datos_antes": snapshot(birth), "datos_propuestos": proposed, "datos_despues": None,
                "solicitada_por": USER, "solicitada_en": now(), "resuelta_por": None,
                "resuelta_en": None, "comentario_resolucion": None, "aplicada_en": None,
                "fotos": [{"id": p["id"], "mime": p["mime"], "estado_subida": "pendiente"}
                          for p in body["fotos"]],
            }
            state["corrections"][correction_id] = correction
            for photo in body["fotos"]:
                state["photos"][photo["id"]] = {**photo, "uploaded": False}
            return response(201, correction)
        if len(parts) == 3 and parts[2] == "bitacora":
            entries = [{"id": c["id"], "tipo": c["tipo"], "datos_antes": c["datos_antes"],
                        "datos_despues": c["datos_despues"], "motivo": c["motivo"],
                        "aprobada_por": {"id": USER, "nombre": "Técnico de prueba"},
                        "aprobada_en": c["resuelta_en"], "aplicada_en": c["aplicada_en"],
                        "fotos": [{**p, "url_consulta": f"/fotos/{p['id']}/url"}
                                  for p in c["fotos"]]}
                       for c in state["corrections"].values()
                       if c["parto_id"] == birth["id"] and c["estado"] == "aplicada"]
            return response(200, {"parto_id": birth["id"], "rancho_id": birth["rancho_id"],
                                  "total": len(entries), "limite": 10, "desplazamiento": 0, "items": entries})
    if parts[0] == "correcciones" and len(parts) >= 2:
        correction = state["corrections"].get(parts[1])
        if correction is None:
            return failure(404, "Corrección de prueba no encontrada")
        if len(parts) == 2 and method == "GET":
            return response(200, correction)
        if len(parts) == 3 and parts[2] == "aplicar" and method == "POST":
            if correction["estado"] != "solicitada":
                return failure(409, "La corrección ya se aplicó", "CORRECCION_CERRADA")
            if any(p["estado_subida"] != "subida" for p in correction["fotos"]):
                return failure(409, "Falta subir la evidencia", "FOTO_PENDIENTE")
            if state["scenario"] == "apply-fail" and state["apply_failures"] == 0:
                state["apply_failures"] += 1
                return failure(503, "Fallo simulado antes de aplicar")
            birth = state["births"][correction["parto_id"]]
            proposed = correction["datos_propuestos"]
            previous = {c["orden"]: c for c in birth["crias"]}
            if proposed.get("madre_id"):
                birth["madre_id"] = proposed["madre_id"]
                birth["madre_folio"] = "81" if proposed["madre_id"] == OTHER_MOTHER else birth["madre_folio"]
            if proposed.get("fecha_parto"):
                birth["fecha_parto"] = proposed["fecha_parto"]
            removed = []
            if proposed.get("crias") is not None:
                kept = {c["orden"] for c in proposed["crias"] if c.get("orden") is not None}
                removed = [order for order in previous if order not in kept]
                free = iter(order for order in range(1, 6) if order not in kept)
                final = []
                for lamb in proposed["crias"]:
                    order = lamb.get("orden") or next(free)
                    old = previous.get(order) if lamb.get("orden") else None
                    final.append({"orden": order, "sexo": lamb["sexo"], "nacio_vivo": lamb["nacio_vivo"],
                                  "peso_nacimiento_kg": lamb.get("peso_nacimiento_kg"),
                                  "cria_id": (old or {}).get("cria_id") or str(uuid4()) if lamb["nacio_vivo"] else None,
                                  "folio": (old or {}).get("folio") or lamb.get("folio") or f"79-nueva-{order}",
                                  "observaciones": lamb.get("observaciones")})
                birth["crias"] = sorted(final, key=lambda c: c["orden"])
            birth.update(estado="corregido", crias_nacidas=len(birth["crias"]),
                         crias_vivas=sum(c["nacio_vivo"] for c in birth["crias"]))
            birth["tipo_parto"] = {1: "simple", 2: "doble", 3: "triple", 4: "cuadruple", 5: "quintuple"}[len(birth["crias"])]
            correction.update(estado="aplicada", resuelta_por=USER, resuelta_en=now(), aplicada_en=now(),
                              comentario_resolucion="Ensayo local", datos_despues=snapshot(birth))
            if state["scenario"] == "lost-apply":
                return failure(504, "Respuesta perdida después de aplicar (simulado)")
            return response(200, {**birth, "correccion_id": correction["id"], "motivo": correction["motivo"],
                                  "aprobada_por": USER, "aplicada_en": correction["aplicada_en"],
                                  "crias_anuladas": removed})
    if clean == "/fotos/firma" and method == "POST":
        photo = find_photo(body.get("foto_id"))
        if photo is None:
            return failure(404, "Foto no encontrada")
        if state["scenario"] == "photo-fail" and state["signature_failures"] == 0:
            state["signature_failures"] += 1
            return failure(503, "Fallo simulado al autorizar la foto")
        if photo["estado_subida"] == "subida":
            return failure(409, "La foto ya se recibió", "FOTO_YA_SUBIDA")
        return response(200, {"foto_id": photo["id"], "metodo": "PUT",
                              "url_subida": f"{ORIGIN}/upload/{photo['id']}",
                              "vence_en": (datetime.now(timezone.utc) + timedelta(minutes=5)).isoformat(),
                              "encabezados": {"content-type": photo["mime"]}})
    if parts[0] == "fotos" and len(parts) == 3 and parts[2] == "confirmar":
        photo = find_photo(parts[1])
        if photo is None or not state["photos"][parts[1]]["uploaded"]:
            return failure(409, "La foto todavía no se recibió", "FOTO_NO_RECIBIDA")
        photo["estado_subida"] = "subida"
        return response(200, {"foto_id": photo["id"], "estado_subida": photo["estado_subida"]})
    if parts[0] == "fotos" and len(parts) == 3 and parts[2] == "url":
        return failure(503, "Fotos externas no disponibles en este ensayo local")
    return failure(404, "Ruta no simulada en este ensayo local")


PREVIEW_ENTRY = """
import {mountBirthForm} from './form.mjs';
import {createCorrectionService} from './correction-service.mjs';
import {createCorrectionTransport} from './correction-transport.mjs';
import {createLateBirthService} from './late-birth-service.mjs';
import {createPanelTransport} from './panel-transport.mjs';
const root = document.querySelector('[data-birth-editor]');
const configNode = root?.querySelector('[data-birth-config]');
if (configNode) {
  const config = JSON.parse(configNode.textContent);
  const previewFetch = (url, options) => {
    if (String(url).startsWith('https://hu30-preview.invalid/upload/')) {
      const photoId = new URL(url).pathname.split('/').pop();
      return fetch('/__preview/upload/' + photoId, {...options, method: 'POST'});
    }
    return fetch(url, options);
  };
  const options = {ranchId: config.initial.ranchId, birthId: config.initial.id,
    csrf: config.csrf, storageOrigin: config.storageOrigin, fetcher: previewFetch};
  mountBirthForm(root, {
    correctionService: createCorrectionService(createCorrectionTransport(options)),
    lateBirthService: createLateBirthService(createPanelTransport(options)),
  });
  // Ayuda exclusiva de este host: activa el mismo manejador de File del formulario.
  // No sustituye una prueba del selector de archivos ni de una fotografía real.
  const photoInput = root.querySelector('#evidence');
  const testPhoto = document.createElement('button');
  testPhoto.type = 'button';
  testPhoto.className = 'birth-secondary';
  testPhoto.textContent = 'Usar foto ficticia de prueba';
  photoInput.after(testPhoto);
  testPhoto.addEventListener('click', async () => {
    const canvas = document.createElement('canvas');
    canvas.width = 480; canvas.height = 240;
    const ctx = canvas.getContext('2d');
    ctx.fillStyle = '#eef0ea'; ctx.fillRect(0, 0, 480, 240);
    ctx.fillStyle = '#17201c'; ctx.font = '24px sans-serif';
    ctx.fillText('FOTO FICTICIA', 30, 85);
    ctx.fillText('Prueba local HU-30', 30, 125);
    ctx.font = '17px sans-serif';
    ctx.fillText('No representa animales reales', 30, 165);
    const blob = await new Promise(resolve => canvas.toBlob(resolve, 'image/jpeg', 0.8));
    const transfer = new DataTransfer();
    transfer.items.add(new File([blob], 'foto-ficticia-hu30.jpg', {type:'image/jpeg'}));
    photoInput.files = transfer.files;
    photoInput.dispatchEvent(new Event('change', {bubbles:true}));
  });
}
"""


@app.middleware("http")
async def local_entry_only(request, call_next):
    if request.url.path == "/panel/static/hu30/panel.mjs":
        return Response(PREVIEW_ENTRY, media_type="text/javascript", headers={"Cache-Control": "no-store"})
    return await call_next(request)


@app.post("/__preview/upload/{photo_id}", include_in_schema=False)
async def fake_upload(photo_id: str, request: Request):
    photo = state["photos"].get(photo_id)
    if photo is None:
        raise HTTPException(404)
    content = await request.body()
    if (len(content) != photo["tamano_bytes"] or hashlib.sha256(content).hexdigest() != photo["sha256"]
            or request.headers.get("content-type") != photo["mime"]):
        raise HTTPException(422, "Los bytes de prueba no coinciden con los metadatos")
    photo["uploaded"] = True
    return Response(status_code=200)


@app.get("/__preview", include_in_schema=False)
def start(request: Request, scenario: str = "normal"):
    if scenario not in SCENARIOS:
        raise HTTPException(422, "Escenario no disponible")
    reset(scenario)
    target = f"/panel/correcciones/partos/{BIRTH_A}"
    result = RedirectResponse(target, status_code=303)
    panel.cookie(result, request, panel.TOKEN, crear_access_token(USER))
    panel.cookie(result, request, panel.CSRF, CSRF)
    panel.cookie(result, request, panel.ACTIVO, RANCH_A)
    return result


@app.get("/__preview/state", include_in_schema=False)
def inspect_state():
    return JSONResponse(copy.deepcopy(state), headers={"Cache-Control": "no-store"})


@app.get("/__preview/menu", include_in_schema=False)
def menu():
    links = "".join(f'<li><a href="/__preview?scenario={s}">{s}</a></li>' for s in sorted(SCENARIOS))
    return HTMLResponse(f"<h1>HU-30 · Prueba local con API simulada</h1><p>No escribe en ranchos reales.</p><ul>{links}</ul>")


settings.supabase_url = ORIGIN
settings.jwt_access_minutos = 240
panel.contexto_asociacion = lambda uid: ([{"id": ASSOCIATION, "rol": "tecnico"}], RANCHES)
panel.templates.env.globals["hu30_preview_warning"] = True
panel.api = simulated_api
reset()
