"""HU-30: formulario de corrección conectado al contrato de HU-28.

Reutiliza la sesión de HU-16 y las autorizaciones del panel. Cada operación
vuelve a comprobar rancho, parto, corrección y evidencia antes de llamar a la
API; las reglas, la transacción y la auditoría siguen siendo de HU-28.
"""
from urllib.parse import urlsplit
from uuid import UUID

from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import JSONResponse
from pydantic import ValidationError
from starlette.concurrency import run_in_threadpool

from app.routers import panel, panel_hu30
from app.schemas.animal import hoy_jalisco
from app.schemas.correccion import CorreccionCrear, CorreccionSalida, PartoCorregidoSalida
from app.schemas.foto import FirmaEntrada
from app.schemas.parto import PartoSalida

router = APIRouter(prefix="/panel/correcciones", tags=["Panel web"],
                   route_class=panel_hu30.SessionRoute)


def parse_response(response, model):
    try:
        return model.model_validate(response.json()).model_dump(mode="json")
    except (ValueError, ValidationError) as exc:
        raise HTTPException(502, "No se pudo verificar la respuesta. Consulta el registro antes de reintentar.") from exc


def response_object(response):
    """Una respuesta inesperada nunca se toma como confirmación de escritura."""
    try:
        value = response.json()
        if not isinstance(value, dict):
            raise ValueError("Se esperaba un objeto JSON")
        return value
    except ValueError as exc:
        raise HTTPException(502, "No se pudo verificar la respuesta. Consulta el registro antes de reintentar.") from exc


def api_result(response):
    # SessionRoute agrega no-store y elimina cookies cuando la API responde 401.
    return JSONResponse(response_object(response), status_code=response.status_code)


async def correction_context(request, *, writing=False):
    data, ranch_id, headers = await panel_hu30.context(request, writing=writing)
    # También protege consultas de estado iniciadas por una pestaña anterior.
    if not writing and request.headers.get("X-Rancho-Id") != ranch_id:
        raise HTTPException(409, "Cambió el rancho activo. Recarga el formulario antes de continuar.")
    return data, ranch_id, headers


async def load_birth(request, birth_id, ranch_id, headers):
    response = await panel.api(request, "GET", f"/partos/{birth_id}", headers=headers)
    panel_hu30.require_ok(response)
    birth = parse_response(response, PartoSalida)
    if birth["id"] != str(birth_id) or birth["rancho_id"] != ranch_id:
        raise HTTPException(404, "El parto no está disponible en el rancho activo.")
    return birth


async def load_correction(request, correction_id, ranch_id, headers):
    response = await panel.api(request, "GET", f"/correcciones/{correction_id}", headers=headers)
    panel_hu30.require_ok(response)
    correction = parse_response(response, CorreccionSalida)
    if (correction["id"] != str(correction_id) or correction["rancho_id"] != ranch_id
            or correction["tipo"] != "correccion_datos"):
        raise HTTPException(404, "La corrección no está disponible en el rancho activo.")
    await load_birth(request, correction["parto_id"], ranch_id, headers)
    return correction


def verify_photo(correction, photo_id):
    photo = next((photo for photo in correction["fotos"] if photo["id"] == str(photo_id)), None)
    if photo is None:
        raise HTTPException(404, "La foto no pertenece a esta corrección.")
    return photo


@router.get("/partos/{birth_id}", include_in_schema=False)
async def correction_form(request: Request, birth_id: UUID):
    data = None
    try:
        data = await run_in_threadpool(panel.sesion, request)
        data, ranch_id, headers = await panel_hu30.context(request, data=data)
        birth = await load_birth(request, birth_id, ranch_id, headers)
        if birth["estado"] == "anulado":
            raise HTTPException(409, "Este parto está anulado y no puede corregirse.")
        available = await panel_hu30.mothers(request, ranch_id, headers)
        if not any(mother["id"] == birth["madre_id"] for mother in available):
            # Una madre dada de baja sigue siendo la madre del registro histórico.
            response = await panel.api(request, "GET", f"/animales/{birth['madre_id']}", headers=headers)
            panel_hu30.require_ok(response)
            mother = response_object(response)
            if (mother.get("id") != birth["madre_id"] or mother.get("rancho_id") != ranch_id
                    or mother.get("sexo") != "H" or mother.get("es_externo")):
                raise HTTPException(404, "La madre no está disponible en el rancho activo.")
            available.append({"id": birth["madre_id"],
                              "label": f"{birth['madre_folio']} · Madre del registro original"})
    except HTTPException as exc:
        if exc.status_code == 401:
            return panel.salida(request)
        if data is None:
            return panel.pagina(request, "hu30/error.html", exc.status_code, message=exc.detail)
        return panel.pagina_con_sesion(request, "hu30/error.html", data, exc.status_code,
                                      message=exc.detail)

    initial = {
        "id": birth["id"], "ranchId": ranch_id, "motherId": birth["madre_id"],
        "birthDate": birth["fecha_parto"],
        "lambs": [{"key": f"original-{lamb['orden']}", "order": lamb["orden"],
                   "id": lamb["cria_id"], "original": True, "sex": lamb["sexo"],
                   "alive": lamb["nacio_vivo"], "weight": lamb["peso_nacimiento_kg"],
                   "folio": lamb["folio"] or "", "observations": lamb.get("observaciones")}
                  for lamb in birth["crias"]],
    }
    origin = panel_hu30.storage_origin()
    response = panel.pagina_con_sesion(
        request, "hu30/birth_form.html", data,
        mode="correction", today=hoy_jalisco().isoformat(), ranch_name=data[3]["nombre"],
        can_correct=True, correction_available=True, mothers=available,
        original_mother=birth["madre_folio"], live_panel=True, storage_origin=origin,
        initial=initial,
    )
    source = f" {origin}" if origin else ""
    response.headers["Content-Security-Policy"] = (
        panel.CSP + f"; connect-src 'self'{source}; img-src 'self' blob:{source}; object-src 'none'")
    response.headers["X-Content-Type-Options"] = "nosniff"
    return response


@router.post("/partos/{birth_id}", include_in_schema=False)
async def create_correction(request: Request, birth_id: UUID, body: CorreccionCrear):
    _, ranch_id, headers = await correction_context(request, writing=True)
    await load_birth(request, birth_id, ranch_id, headers)
    response = await panel.api(request, "POST", f"/partos/{birth_id}/correcciones",
                               headers=headers, json=body.model_dump(mode="json", exclude_unset=True))
    if response.is_success:
        correction = parse_response(response, CorreccionSalida)
        if (response.status_code != 201 or correction["parto_id"] != str(birth_id)
                or correction["rancho_id"] != ranch_id or correction["tipo"] != "correccion_datos"
                or correction["estado"] != "solicitada"):
            raise HTTPException(502, "No se pudo verificar la solicitud. Consulta el registro antes de reintentar.")
    return api_result(response)


@router.get("/{correction_id}", include_in_schema=False)
async def correction_status(request: Request, correction_id: UUID):
    _, ranch_id, headers = await correction_context(request)
    return await load_correction(request, correction_id, ranch_id, headers)


@router.post("/{correction_id}/firma", include_in_schema=False)
async def sign_correction_photo(request: Request, correction_id: UUID, body: FirmaEntrada):
    _, ranch_id, headers = await correction_context(request, writing=True)
    correction = await load_correction(request, correction_id, ranch_id, headers)
    photo = verify_photo(correction, body.foto_id)
    if (body.entidad != "correccion" or str(body.entidad_id) != str(correction_id)
            or body.mime != photo["mime"]):
        raise HTTPException(404, "La evidencia no pertenece a esta corrección.")
    response = await panel.api(request, "POST", "/fotos/firma", headers=headers,
                               json=body.model_dump(mode="json"))
    if response.is_success:
        signature = response_object(response)
        try:
            parsed = urlsplit(signature.get("url_subida", ""))
        except (TypeError, ValueError) as exc:
            raise HTTPException(502, "No se pudo verificar el destino de la foto.") from exc
        origin = panel_hu30.storage_origin()
        if (response.status_code != 200 or not origin or f"{parsed.scheme}://{parsed.netloc}" != origin
                or parsed.username or parsed.password or parsed.fragment
                or signature.get("metodo") != "PUT" or signature.get("foto_id") != str(body.foto_id)
                or signature.get("encabezados") != {"content-type": body.mime}):
            raise HTTPException(502, "No se pudo verificar el destino de la foto.")
    return api_result(response)


@router.post("/{correction_id}/fotos/{photo_id}/confirmar", include_in_schema=False)
async def confirm_correction_photo(request: Request, correction_id: UUID, photo_id: UUID):
    _, ranch_id, headers = await correction_context(request, writing=True)
    correction = await load_correction(request, correction_id, ranch_id, headers)
    verify_photo(correction, photo_id)
    response = await panel.api(request, "POST", f"/fotos/{photo_id}/confirmar", headers=headers)
    if response.is_success and response_object(response).get("foto_id") != str(photo_id):
        raise HTTPException(502, "No se pudo verificar la confirmación de la evidencia.")
    return api_result(response)


@router.post("/{correction_id}/aplicar", include_in_schema=False)
async def apply_correction(request: Request, correction_id: UUID):
    _, ranch_id, headers = await correction_context(request, writing=True)
    correction = await load_correction(request, correction_id, ranch_id, headers)
    response = await panel.api(request, "POST", f"/correcciones/{correction_id}/aplicar", headers=headers)
    if response.is_success:
        birth = parse_response(response, PartoCorregidoSalida)
        if (response.status_code != 200 or birth["id"] != correction["parto_id"]
                or birth["rancho_id"] != ranch_id or birth["correccion_id"] != str(correction_id)
                or birth["estado"] != "corregido"):
            raise HTTPException(502, "No se pudo verificar el resultado. Consulta la corrección antes de reintentar.")
    return api_result(response)
