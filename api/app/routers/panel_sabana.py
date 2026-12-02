"""HU-49 · "Generar Sábana" en el panel de la Asociación (RF-13, CU-12).

  GET  /panel/sabana   formulario con el rancho activo de la cabecera
  POST /panel/sabana   descarga el .xlsx de GET /ranchos/{id}/sabana (HU-48)

El formulario y sus validaciones son de app/panel/sabana.py. Aquí solo se conecta con la
sesión, el CSRF y el rancho activo del panel (HU-16). La autorización y la bitácora de
exportación las hace la API, igual que para Android.
"""
from urllib.parse import quote, unquote

from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import JSONResponse, Response
from starlette.concurrency import run_in_threadpool

from app.panel.sabana import ExportContext, ExportDocument, ExportRequest, SabanaError, SabanaPanel, XLSX_MIME
from app.routers import panel

router = APIRouter(prefix="/panel", tags=["Panel web"])

MENSAJES_API = {
    401: "Tu sesión venció. Vuelve a iniciar sesión.",
    403: "No tienes permiso para exportar la Sábana de este rancho.",
    404: "No se encontró el rancho o ya no tienes acceso.",
}


def contexto(datos) -> ExportContext | None:
    token, _, _, activo = datos
    if not activo:
        return None
    # La Asociación siempre puede exportar (RF-13); la API lo vuelve a validar.
    return ExportContext(token, str(activo["id"]), activo["nombre"], True)


class ApiExportService:
    """Llama a HU-48 por ASGI local con el token de la sesión del panel."""

    def __init__(self, request: Request, token: str):
        self.request, self.token = request, token

    async def generate(self, context: ExportContext, pedido: ExportRequest) -> ExportDocument:
        params = {"incluir_bajas": "true" if pedido.include_inactive else "false"}
        if pedido.born_from:
            params["desde"] = pedido.born_from.isoformat()
        if pedido.born_to:
            params["hasta"] = pedido.born_to.isoformat()
        r = await panel.api(self.request, "GET", f"/ranchos/{context.ranch_id}/sabana", params=params,
                            headers={"Authorization": f"Bearer {self.token}"})
        if r.status_code != 200:
            raise SabanaError(r.status_code if r.status_code in MENSAJES_API else 503,
                              MENSAJES_API.get(r.status_code, "No se pudo generar la Sábana. Inténtalo de nuevo."))
        disposicion = r.headers.get("content-disposition", "")
        nombre = unquote(disposicion.split("filename*=UTF-8''", 1)[1]) if "filename*=UTF-8''" in disposicion else "Sabana.xlsx"
        return ExportDocument(nombre, r.content)


def vista(request, datos, error=None, valores=None, status=200):
    return panel.pagina_con_sesion(
        request, "sabana/form.html", datos, status,
        export_context=contexto(datos), preview=False, offline=False, error=error,
        form_action="/panel/sabana", back_url="/panel/ranchos",
        values=valores or {"born_from": "", "born_to": "", "include_inactive": False})


def sesion_vencida(request):
    """Fetch recibe 401, nunca un 303 que termine pareciendo un Excel inválido."""
    if "application/json" in request.headers.get("accept", ""):
        response = JSONResponse({"message": MENSAJES_API[401]}, status_code=401)
        for name in (panel.TOKEN, panel.ACTIVO, panel.CSRF):
            response.delete_cookie(name, path="/panel")
    else:
        response = panel.salida(request)
    response.headers["Cache-Control"] = "no-store"
    return response


def error_respuesta(request, datos, error, valores=None):
    if error.status == 401:
        return sesion_vencida(request)
    if "application/json" in request.headers.get("accept", ""):
        return JSONResponse({"message": error.message}, status_code=error.status,
                            headers={"Cache-Control": "no-store"})
    return vista(request, datos, error=error, valores=valores, status=error.status)


@router.get("/sabana", include_in_schema=False)
async def formulario(request: Request):
    datos, salida = await panel.sesion_o_salida(request)
    if salida:
        return sesion_vencida(request)
    return vista(request, datos)


@router.get("/sabana/contexto", include_in_schema=False)
async def contexto_descarga(request: Request):
    """Consulta nueva, con las cookies actuales, antes de entregar el archivo al navegador."""
    datos, salida = await panel.sesion_o_salida(request)
    if salida:
        return sesion_vencida(request)
    actual = contexto(datos)
    if actual is None:
        return JSONResponse({"message": "Selecciona un rancho y vuelve a abrir la Sábana."},
                            status_code=409, headers={"Cache-Control": "no-store"})
    # Este hash ya está en el formulario; no contiene tokens ni concede permisos.
    return JSONResponse({"context_key": actual.form_key}, headers={"Cache-Control": "no-store"})


@router.post("/sabana", include_in_schema=False)
async def descargar(request: Request):
    datos, salida = await panel.sesion_o_salida(request)
    if salida:
        return sesion_vencida(request)
    form = {k: v for k, v in (await request.form()).items() if isinstance(v, str)}
    valores = {"born_from": form.get("born_from", ""), "born_to": form.get("born_to", ""),
               "include_inactive": form.get("include_inactive") == "on"}
    try:
        panel.verificar_csrf(request, form)
    except HTTPException as error:
        return error_respuesta(request, datos, SabanaError(error.status_code, error.detail), valores)

    async def contexto_actual():
        # Revalida vigencia y acceso. Las cookies pertenecen a esta petición;
        # no permiten detectar por sí solas cambios posteriores en otra pestaña.
        try:
            return contexto(await run_in_threadpool(panel.sesion, request))
        except HTTPException:
            return None

    try:
        documento = await SabanaPanel(contexto_actual, ApiExportService(request, datos[0])).generate(form)
    except SabanaError as error:
        return error_respuesta(request, datos, error, valores)
    return Response(documento.content, media_type=XLSX_MIME, headers={
        "Content-Disposition": f"attachment; filename*=UTF-8''{quote(documento.filename)}",
        "Cache-Control": "no-store",
    })
