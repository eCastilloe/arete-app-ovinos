"""HU-30: alta extemporánea en el panel de HU-16; no implementa HU-28.

El navegador solo llama a rutas concretas del panel, con CSRF. La sesión y el
rancho salen de HU-16; la API conserva la validación final de permisos/RLS.
"""
from urllib.parse import urlsplit
from uuid import UUID, uuid4

from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import JSONResponse
from fastapi.routing import APIRoute
from starlette.concurrency import run_in_threadpool

from app.config import settings
from app.routers import panel
from app.schemas.animal import hoy_jalisco
from app.schemas.foto import FirmaEntrada
from app.schemas.parto import AltaExtemporaneaCrear

class SessionRoute(APIRoute):
    """El cierre de sesión de HU-16 también aplica a las peticiones JSON."""
    def get_route_handler(self):
        original = super().get_route_handler()

        async def handle(request):
            try:
                response = await original(request)
            except HTTPException as exc:
                if exc.status_code != 401:
                    raise
                response = JSONResponse({"detail": "La sesión venció. Inicia sesión de nuevo."},
                                        status_code=401)
            if response.status_code == 401:
                for name in (panel.TOKEN, panel.ACTIVO, panel.CSRF):
                    response.delete_cookie(name, path="/panel")
            response.headers["Cache-Control"] = "no-store"
            return response

        return handle


router = APIRouter(prefix="/panel/altas-extemporaneas", tags=["Panel web"], route_class=SessionRoute)


def storage_origin():
    """CSP y subida limitadas al origen HTTPS configurado; nunca a comodines."""
    value = settings.supabase_url or ""
    parts = urlsplit(value)
    if (parts.scheme != "https" or not parts.hostname or parts.username
            or parts.password or parts.query or parts.fragment
            or parts.path not in ("", "/") or "*" in value):
        return None
    return f"https://{parts.netloc}"


async def context(request, *, writing=False, data=None):
    if writing:
        panel.verificar_csrf(request, {"csrf": request.headers.get("X-CSRF-Token", "")})
    if data is None:
        data = await run_in_threadpool(panel.sesion, request)
    token, _, _, active = data
    if not active:
        raise HTTPException(404, "Selecciona un rancho disponible.")
    ranch_id = str(active["id"])
    if writing and request.headers.get("X-Rancho-Id") != ranch_id:
        raise HTTPException(409, "Cambió el rancho activo. Recarga el formulario antes de guardar.")
    headers = {"Authorization": f"Bearer {token}"}
    result = await panel.api(request, "GET", "/auth/yo", headers=headers)
    require_ok(result)
    authorized = next((r for r in result.json().get("ranchos", [])
                       if r.get("rancho_id") == ranch_id), None)
    if not authorized:
        raise HTTPException(404, "Rancho no disponible.")
    if authorized.get("puede_corregir") is not True:
        raise HTTPException(403, "Solo la Asociación o un Técnico autorizado puede corregir o registrar partos atrasados.")
    return data, ranch_id, headers


def require_ok(response):
    if response.status_code >= 400:
        status = response.status_code
        messages = {401: "La sesión venció. Inicia sesión de nuevo.",
                    403: "No tienes permiso para esta acción.",
                    404: "El registro no está disponible en el rancho activo."}
        raise HTTPException(status, messages.get(status, "No se pudo consultar el servicio. Inténtalo de nuevo."))


def result_response(request, response):
    """Solo JSON de la API; nunca propaga encabezados ni cookies internos."""
    result = JSONResponse(response.json(), status_code=response.status_code,
                          headers={"Cache-Control": "no-store"})
    if response.status_code == 401:
        for name in (panel.TOKEN, panel.ACTIVO, panel.CSRF):
            result.delete_cookie(name, path="/panel")
    return result


async def mothers(request, ranch_id, headers):
    items = []
    page = 1
    while True:
        response = await panel.api(request, "GET", f"/ranchos/{ranch_id}/animales",
                                   headers=headers,
                                   params={"situacion": "activo", "pagina": page, "tamano": 1000})
        require_ok(response)
        payload = response.json()
        if payload.get("rancho_id") != ranch_id:
            raise HTTPException(502, "No se pudo verificar el rancho de las madres.")
        rows = payload["items"]
        for animal in rows:
            if animal.get("rancho_id") != ranch_id:
                raise HTTPException(502, "No se pudo verificar el rancho de las madres.")
            if animal.get("sexo") == "H" and animal.get("situacion") == "activo" and not animal.get("es_externo"):
                label = animal["folio"]
                if animal.get("nombre"):
                    label += f" · {animal['nombre']}"
                items.append({"id": animal["id"], "label": label})
        if page * 1000 >= payload["total"]:
            return items
        if not rows or page >= 100:
            raise HTTPException(502, "No se pudo completar la lista de madres.")
        page += 1


@router.get("", include_in_schema=False)
async def form_page(request: Request):
    data = None
    try:
        data = await run_in_threadpool(panel.sesion, request)
        data, ranch_id, headers = await context(request, data=data)
        available = await mothers(request, ranch_id, headers)
    except HTTPException as exc:
        if exc.status_code == 401:
            return panel.salida(request)
        if data is None:  # sin sesión de la Asociación no hay cabecera que mostrar
            return panel.pagina(request, "hu30/error.html", exc.status_code, message=exc.detail)
        return panel.pagina_con_sesion(request, "hu30/error.html", data, exc.status_code,
                                       message=exc.detail)
    origin = storage_origin()
    response = panel.pagina_con_sesion(
        request, "hu30/birth_form.html", data,
        mode="late", today=hoy_jalisco().isoformat(), ranch_name=data[3]["nombre"],
        can_correct=True, correction_available=False, mothers=available,
        live_panel=True, storage_origin=origin,
        initial={"id": str(uuid4()), "ranchId": ranch_id, "motherId": "", "birthDate": "",
                 "lambs": [{"key": str(uuid4()), "id": str(uuid4()), "sex": "H",
                            "alive": True, "weight": "", "folio": ""}]})
    source = f" {origin}" if origin else ""
    response.headers["Content-Security-Policy"] = (
        panel.CSP + f"; connect-src 'self'{source}; img-src 'self' blob:{source}; object-src 'none'")
    return response


@router.post("/guardar", include_in_schema=False)
async def save_birth(request: Request, body: AltaExtemporaneaCrear):
    _, ranch_id, headers = await context(request, writing=True)
    response = await panel.api(request, "POST", f"/ranchos/{ranch_id}/altas-extemporaneas",
                               headers=headers, json=body.model_dump(mode="json", exclude_none=True))
    return result_response(request, response)


async def birth_in_context(request, birth_id, ranch_id, headers, photo_id):
    response = await panel.api(request, "GET", f"/partos/{birth_id}", headers=headers)
    require_ok(response)
    birth = response.json()
    if (birth.get("id") != str(birth_id) or birth.get("rancho_id") != ranch_id
            or birth.get("alta_extemporanea") is not True
            or not any(p.get("id") == str(photo_id) for p in birth.get("fotos", []))):
        raise HTTPException(404, "La evidencia no pertenece al alta del rancho activo.")
    return birth


@router.post("/{birth_id}/firma", include_in_schema=False)
async def sign_photo(request: Request, birth_id: UUID, body: FirmaEntrada):
    _, ranch_id, headers = await context(request, writing=True)
    birth = await birth_in_context(request, birth_id, ranch_id, headers, body.foto_id)
    if (body.entidad != "correccion"
            or str(body.entidad_id) != birth.get("correccion_origen_id")):
        raise HTTPException(404, "La evidencia no pertenece a esta alta.")
    response = await panel.api(request, "POST", "/fotos/firma", headers=headers,
                               json=body.model_dump(mode="json"))
    if response.status_code == 200:
        signature = response.json()
        parsed = urlsplit(signature.get("url_subida", ""))
        origin = storage_origin()
        if (not origin or f"{parsed.scheme}://{parsed.netloc}" != origin
                or parsed.username or parsed.password or parsed.fragment
                or signature.get("metodo") != "PUT"
                or signature.get("foto_id") != str(body.foto_id)
                or signature.get("encabezados") != {"content-type": body.mime}):
            raise HTTPException(502, "No se pudo verificar el destino de la foto.")
    return result_response(request, response)


@router.post("/{birth_id}/fotos/{photo_id}/confirmar", include_in_schema=False)
async def confirm_photo(request: Request, birth_id: UUID, photo_id: UUID):
    _, ranch_id, headers = await context(request, writing=True)
    await birth_in_context(request, birth_id, ranch_id, headers, photo_id)
    response = await panel.api(request, "POST", f"/fotos/{photo_id}/confirmar", headers=headers)
    return result_response(request, response)
