"""HU-32: consultas del panel con sesión, rancho y transporte de HU-16.

No sustituye permisos de la API ni agrega endpoints REST. La agenda se habilita
cuando HU-37 esté registrada en esta misma aplicación.
"""
from datetime import datetime
from urllib.parse import urlencode, urlsplit
from uuid import UUID

from fastapi import APIRouter, Query, Request
from pydantic import TypeAdapter, ValidationError

from app.config import settings
from app.panel.hu32 import ActiveRanch, MEXICO, PanelError, PanelReader, format_date
from app.routers import panel
from app.schemas.parto import PartoResumen

router = APIRouter(prefix="/panel", tags=["Panel web"])


def server_date():
    """El corte siempre procede del servidor y de la zona de las reglas de Arete."""
    return datetime.now(MEXICO).date()


def photo_origins():
    value = settings.supabase_url or ""
    try:
        parsed = urlsplit(value)
        if (parsed.scheme != "https" or not parsed.hostname or parsed.username
                or parsed.password or parsed.query or parsed.fragment
                or parsed.path not in ("", "/") or "*" in value
                or any(char.isspace() for char in value)):
            return ()
        return (f"https://{parsed.netloc}",)
    except ValueError:
        return ()


def expected_available(request):
    # Desde FastAPI 0.163, app.routes ya no lista las rutas de los routers incluidos (quedan
    # dentro de _IncludedRouter); el esquema OpenAPI sí las trae y FastAPI lo guarda en caché.
    paths = request.app.openapi().get("paths", {})
    return "get" in paths.get("/ranchos/{rancho_id}/partos-esperados", {})


def reader_for(request, session):
    token = session[0]

    async def get_json(path):
        result = await panel.api(request, "GET", path,
                                 headers={"Authorization": f"Bearer {token}"})
        if result.status_code != 200:
            messages = {
                401: "Tu sesión venció. Vuelve a iniciar sesión.",
                403: "No tienes permiso para consultar estos datos.",
                404: "No se encontró esta información en el rancho activo.",
            }
            status = result.status_code if result.status_code in messages else 503
            raise PanelError(status, messages.get(status, "No se pudo cargar la información. Vuelve a intentarlo."))
        try:
            return result.json()
        except ValueError as exc:
            raise PanelError(502, "La respuesta no tiene el formato esperado.") from exc

    return PanelReader(get_json, allowed_photo_origins=photo_origins())


def active_ranch(session):
    selected = session[3]
    if not selected:
        raise PanelError(404, "Selecciona un rancho autorizado para consultar sus datos.")
    return ActiveRanch(UUID(str(selected["id"])), selected["nombre"])


def render(request, template, session, error=None, **context):
    if error and error.status == 401:
        return panel.salida(request)
    selected = session[3]
    ranch = ActiveRanch(UUID(str(selected["id"])), selected["nombre"]) if selected else None
    response = panel.pagina_con_sesion(
        request, template, session, error.status if error else 200,
        ranch=ranch, error=error, **context,
    )
    origins = " ".join(photo_origins())
    response.headers["Content-Security-Policy"] = (
        panel.CSP + f"; img-src 'self' {origins}; object-src 'none'"
    )
    response.headers["X-Content-Type-Options"] = "nosniff"
    return response


@router.get("/partos", include_in_schema=False)
async def births_page(request: Request, pagina: int = Query(1, ge=1),
                      tamano: int = Query(20, ge=1, le=100)):
    session, redirect = await panel.sesion_o_salida(request)
    if redirect:
        return redirect
    births, error, can_correct = [], None, False
    try:
        ranch = active_ranch(session)
        raw = await reader_for(request, session)._get(
            f"/ranchos/{ranch.id}/partos?pagina={pagina}&tamano={tamano}")
        births = TypeAdapter(list[PartoResumen]).validate_python(raw)
        # HU-30: el enlace usa el permiso real para ESTE rancho; la ruta de
        # corrección vuelve a comprobarlo en cada consulta y escritura.
        permissions = await reader_for(request, session)._get("/auth/yo")
        can_correct = any(row.get("rancho_id") == str(ranch.id)
                          and row.get("puede_corregir") is True
                          for row in permissions.get("ranchos", []))
    except ValidationError:
        error = PanelError(502, "La lista de partos no tiene el formato esperado.")
    except PanelError as exc:
        error = exc
    previous = f"/panel/partos?{urlencode({'pagina': pagina - 1, 'tamano': tamano})}" if pagina > 1 else None
    following = f"/panel/partos?{urlencode({'pagina': pagina + 1, 'tamano': tamano})}" if len(births) == tamano else None
    return render(request, "hu32/births.html", session, error, births=births,
                  format_date=format_date, previous_url=previous, next_url=following,
                  can_correct=can_correct)


@router.get("/partos/{birth_id}/bitacora", include_in_schema=False)
async def audit_page(request: Request, birth_id: UUID,
                     desplazamiento: int = Query(0, ge=0), limite: int = Query(10, ge=1, le=200)):
    session, redirect = await panel.sesion_o_salida(request)
    if redirect:
        return redirect
    audit, error = None, None
    try:
        audit = await reader_for(request, session).audit(
            active_ranch(session), birth_id, offset=desplazamiento, limit=limite)
        path = f"/panel/partos/{birth_id}/bitacora?"
        if audit["has_previous"]:
            audit["previous_url"] = path + urlencode({"desplazamiento": max(0, desplazamiento - limite), "limite": limite})
        if audit["has_next"]:
            audit["next_url"] = path + urlencode({"desplazamiento": desplazamiento + limite, "limite": limite})
    except PanelError as exc:
        error = exc
    return render(request, "hu32/audit.html", session, error, audit=audit)


@router.get("/partos-esperados", include_in_schema=False)
async def expected_page(request: Request):
    session, redirect = await panel.sesion_o_salida(request)
    if redirect:
        return redirect
    schedule, error = None, None
    try:
        ranch = active_ranch(session)
        if not expected_available(request):
            raise PanelError(503, "La consulta de partos esperados todavía no está disponible. Vuelve a intentarlo más tarde.")
        schedule = await reader_for(request, session).expected(ranch, server_date())
    except PanelError as exc:
        error = exc
    return render(request, "hu32/expected.html", session, error, schedule=schedule)
