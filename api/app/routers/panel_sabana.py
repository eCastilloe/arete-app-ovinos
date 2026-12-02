"""HU-49 · "Generar Sábana" en el panel de la Asociación (CU-12, RF-13).

  GET  /panel/sabana   formulario con el rancho activo de la cabecera (HU-16)
  POST /panel/sabana   genera el .xlsx con GET /ranchos/{id}/sabana (HU-48) y lo descarga

El panel no duplica reglas: la API vuelve a validar el permiso de exportación, filtra y
registra la exportación. Aquí se usan la sesión, el CSRF y el rancho activo de HU-16, y el
componente SabanaPanel revisa que el rancho no haya cambiado entre abrir el formulario y
recibir el archivo.
"""
import unicodedata
from urllib.parse import quote, unquote
import re

from fastapi import APIRouter, HTTPException, Request
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import JSONResponse, Response

from app.panel.sabana import ExportContext, ExportDocument, ExportRequest, SabanaError, SabanaPanel, XLSX_MIME
from app.routers import panel
from app.seguridad import decodificar_token

router = APIRouter(prefix="/panel", tags=["Panel web"])

SIN_SESION = "Tu sesión venció. Vuelve a iniciar sesión."
SIN_RANCHO = "Selecciona un rancho en la cabecera para generar su Sábana."


def contexto(sesion) -> ExportContext | None:
    """Rancho activo de la cabecera. La Asociación exporta los ranchos de su asociación;
    la API lo vuelve a comprobar con puede_exportar."""
    token, _, _, activo = sesion
    if not activo:
        return None
    usuario = decodificar_token(token, "access")["sub"]
    return ExportContext(session_key=str(usuario), ranch_id=str(activo["id"]),
                         ranch_name=activo["nombre"], can_export=True)


class ApiExportService:
    """Llama al endpoint de HU-48 por ASGI local, con el token del técnico."""

    def __init__(self, request: Request, token: str):
        self.request = request
        self.token = token

    async def generate(self, context: ExportContext, peticion: ExportRequest) -> ExportDocument:
        params = {"incluir_bajas": "true" if peticion.include_inactive else "false"}
        if peticion.born_from and peticion.born_to:
            params |= {"desde": peticion.born_from.isoformat(), "hasta": peticion.born_to.isoformat()}
        r = await panel.api(self.request, "GET", f"/ranchos/{context.ranch_id}/sabana", params=params,
                            headers={"Authorization": f"Bearer {self.token}"})
        if r.status_code == 401:
            raise SabanaError(401, SIN_SESION)
        if r.status_code == 403:
            raise SabanaError(403, "No tienes permiso para exportar la Sábana de este rancho.")
        if r.status_code == 404:
            raise SabanaError(404, "No se encontró el rancho activo. Vuelve a elegirlo en la cabecera.")
        if r.status_code != 200:
            raise SabanaError(502, "No se pudo generar la Sábana. Inténtalo de nuevo.")
        return ExportDocument(nombre_de(r.headers.get("content-disposition", ""), context.ranch_name), r.content)


def nombre_de(disposicion: str, rancho: str) -> str:
    utf8 = re.search(r"filename\*=UTF-8''([^;]+)", disposicion, re.IGNORECASE)
    if utf8:
        return unquote(utf8.group(1).strip())
    simple = re.search(r'filename="?([^";]+)"?', disposicion, re.IGNORECASE)
    return simple.group(1).strip() if simple else f"Sabana_{rancho}.xlsx"


def _pagina(request: Request, sesion, error: SabanaError | None = None, valores: dict | None = None):
    ctx = contexto(sesion)
    if ctx is None and error is None:
        error = SabanaError(404, SIN_RANCHO)
    return panel.pagina_con_sesion(
        request, "sabana/form.html", sesion, error.status if error else 200,
        export_context=ctx, error=error, values=valores or {}, offline=False, preview=False,
        form_action="/panel/sabana", back_url="/panel/ranchos")


@router.get("/sabana", include_in_schema=False)
async def sabana_pagina(request: Request):
    sesion, salida = await panel.sesion_o_salida(request)
    if salida:
        return salida
    return _pagina(request, sesion)


def _json(status: int, mensaje: str, request: Request | None = None) -> JSONResponse:
    respuesta = JSONResponse(status_code=status, content={"message": mensaje})
    if status == 401 and request is not None:
        # Igual que panel.salida: sin sesión válida no quedan cookies del panel.
        for nombre in (panel.TOKEN, panel.ACTIVO, panel.CSRF):
            respuesta.delete_cookie(nombre, path="/panel")
    return respuesta


@router.post("/sabana", include_in_schema=False)
async def sabana_generar(request: Request):
    # El formulario se envía con fetch: los errores regresan como JSON con "message".
    try:
        sesion = await run_in_threadpool(panel.sesion, request)
    except HTTPException as exc:
        return _json(401 if exc.status_code == 401 else 403, SIN_SESION if exc.status_code == 401
                     else panel.SOLO_ASOCIACION, request)
    form = await request.form()
    try:
        panel.verificar_csrf(request, form)
    except HTTPException as exc:
        return _json(exc.status_code, str(exc.detail))

    async def actual():
        # Se vuelve a leer la cabecera: si en otra pestaña cambió el rancho, el envío se rechaza.
        try:
            return contexto(await run_in_threadpool(panel.sesion, request))
        except HTTPException:
            return None

    try:
        documento = await SabanaPanel(actual, ApiExportService(request, sesion[0])).generate(
            {k: v for k, v in form.items() if isinstance(v, str)})
    except SabanaError as exc:
        return _json(exc.status, exc.message, request)

    ascii_ = unicodedata.normalize("NFKD", documento.filename).encode("ascii", "ignore").decode("ascii")
    return Response(documento.content, media_type=XLSX_MIME, headers={
        "Content-Disposition": f"attachment; filename=\"{ascii_}\"; filename*=UTF-8''{quote(documento.filename)}",
        "Cache-Control": "no-store",
    })
