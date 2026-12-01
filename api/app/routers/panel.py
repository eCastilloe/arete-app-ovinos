"""HU-16 · Panel web base de la Asociación (RF-02, RF-03, CU-13, CU-14).

  GET  /panel                → redirige a /panel/ranchos
  GET  /panel/login          formulario de inicio de sesión
  POST /panel/login          inicia sesión con POST /auth/login de la API
  GET  /panel/ranchos        listado de ranchos de la asociación + alta
  POST /panel/ranchos        alta de rancho y productor con POST /ranchos de la API
  POST /panel/rancho-activo  cambia el rancho activo de la cabecera (CA-03.1, CA-03.2)
  POST /panel/logout         cierra la sesión

Las plantillas Jinja2 las sirve el mismo FastAPI (sin CORS). El panel no duplica reglas:
llama a la API por ASGI local, con las mismas validaciones, permisos y transacciones
que usa Android.

Pantallas nuevas del panel (HU-30, HU-32…): obtén la sesión con `sesion(request)` y
renderiza con `pagina_con_sesion(...)` sobre una plantilla que extienda base.html; así
heredan la cabecera con el rancho activo sin copiarla.
"""
import secrets
from pathlib import Path

import httpx
from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import RedirectResponse
from fastapi.templating import Jinja2Templates
from sqlalchemy import text
from starlette.concurrency import run_in_threadpool

from app.db import engine
from app.routers.auth import buscar_usuario_por_id
from app.seguridad import decodificar_token

router = APIRouter(prefix="/panel", tags=["Panel web"])
templates = Jinja2Templates(
    directory=str(Path(__file__).resolve().parents[1] / "templates" / "panel"))

TOKEN = "arete_panel_token"
CSRF = "arete_panel_csrf"
ACTIVO = "arete_panel_rancho"

ROLES_CON_ALTA = ("admin", "tecnico")  # misma regla que POST /ranchos (HU-09)
SOLO_ASOCIACION = "Este panel es exclusivo de la Asociación."
ERROR_ALTA = "No se pudo registrar. Revisa los datos e inténtalo de nuevo."

CSP = ("default-src 'self'; style-src 'self'; script-src 'self'; frame-ancestors 'none'; "
       "form-action 'self'; base-uri 'none'")

CAMPOS_ALTA = ("nombre", "domicilio", "municipio", "estado_mx", "clave_upp",
               "asociacion_id", "productor_nombre", "email", "telefono")
CAMPOS_RANCHO = ("nombre", "domicilio", "municipio", "estado_mx", "clave_upp")

ASOCIACIONES_SQL = """
SELECT a.id, a.nombre, m.rol
  FROM membresia_asociacion m
  JOIN asociacion a ON a.id = m.asociacion_id
 WHERE m.usuario_id = :u AND m.activo AND a.activo
 ORDER BY a.nombre
"""

RANCHOS_SQL = """
SELECT r.id, r.nombre, r.municipio, r.estado_mx, r.asociacion_id
  FROM rancho r
  JOIN membresia_asociacion m ON m.asociacion_id = r.asociacion_id
  JOIN asociacion a ON a.id = m.asociacion_id
 WHERE m.usuario_id = :u AND m.activo AND a.activo AND r.activo
   AND r.eliminado_en IS NULL
   AND fn_tiene_acceso(fn_usuario_actual(), r.id)
 ORDER BY r.nombre, r.id
"""


# ---------- Cookies, CSRF y respuestas ----------

def cookie(response, request, name, value, max_age=None):
    # En Render el esquema es https gracias a --proxy-headers (Dockerfile);
    # en localhost se permite http para las pruebas.
    response.set_cookie(name, value, httponly=True, secure=request.url.scheme == "https",
                        samesite="strict", path="/panel", max_age=max_age)


def pagina(request, nombre, status=200, **datos):
    csrf = request.cookies.get(CSRF) or secrets.token_urlsafe(32)
    response = templates.TemplateResponse(request=request, name=nombre,
                                          context={"csrf": csrf, **datos},
                                          status_code=status)
    response.headers["Cache-Control"] = "no-store"
    response.headers["Referrer-Policy"] = "no-referrer"
    response.headers["Content-Security-Policy"] = CSP
    if not request.cookies.get(CSRF):
        cookie(response, request, CSRF, csrf)
    return response


def pagina_con_sesion(request, nombre, datos, status=200, **extra):
    """Página con la cabecera del rancho activo (CA-03.2). `datos` viene de sesion()."""
    _, _, ranchos, activo = datos
    response = pagina(request, nombre, status,
                      sesion={"ranchos": ranchos, "activo": activo}, **extra)
    if activo:
        cookie(response, request, ACTIVO, str(activo["id"]))
    else:
        response.delete_cookie(ACTIVO, path="/panel")
    return response


def verificar_csrf(request, form):
    esperado = request.cookies.get(CSRF, "")
    recibido = form.get("csrf", "")
    if (not esperado or not isinstance(recibido, str)
            or not secrets.compare_digest(esperado, recibido)):
        raise HTTPException(403, "Solicitud inválida. Recarga la página.")


def ruta_interna(valor, por_defecto="/panel/ranchos"):
    """Solo rutas del panel; evita redirecciones abiertas con el campo 'volver'."""
    if isinstance(valor, str) and valor.startswith("/panel/") and "//" not in valor:
        return valor
    return por_defecto


async def api(request, method, path, **kwargs):
    # ASGI local: mismas rutas, validaciones, dependencias y transacciones que Android.
    transporte = httpx.ASGITransport(app=request.app)
    async with httpx.AsyncClient(transport=transporte, base_url="http://arete.internal") as client:
        return await client.request(method, path, **kwargs)


# ---------- Sesión y aislamiento por asociación ----------

def contexto_asociacion(uid):
    """Asociaciones del usuario y ranchos que puede ver. 403 si no es de la Asociación."""
    usuario = buscar_usuario_por_id(uid)
    if not usuario or not usuario["activo"]:
        raise HTTPException(401, "Sesión no válida")
    with engine.begin() as conn:
        conn.execute(text("SELECT set_config('app.usuario_id', :u, true)"), {"u": uid})
        asociaciones = conn.execute(text(ASOCIACIONES_SQL), {"u": uid}).mappings().all()
        if not asociaciones:
            raise HTTPException(403, SOLO_ASOCIACION)
        ranchos = conn.execute(text(RANCHOS_SQL), {"u": uid}).mappings().all()
    return [dict(a) for a in asociaciones], [dict(r) for r in ranchos]


def sesion(request):
    token = request.cookies.get(TOKEN)
    if not token:
        raise HTTPException(401, "Inicia sesión")
    uid = decodificar_token(token, "access")["sub"]
    asociaciones, ranchos = contexto_asociacion(uid)
    elegido = request.cookies.get(ACTIVO)
    activo = next((r for r in ranchos if str(r["id"]) == elegido), None)
    if activo is None and ranchos:
        activo = ranchos[0]
    return token, asociaciones, ranchos, activo


def salida(request):
    response = RedirectResponse("/panel/login", status_code=303)
    for name in (TOKEN, ACTIVO, CSRF):
        response.delete_cookie(name, path="/panel")
    return response


async def sesion_o_salida(request):
    """(datos, None) con sesión válida; (None, redirección a login) si no la hay."""
    try:
        return await run_in_threadpool(sesion, request), None
    except HTTPException as exc:
        if exc.status_code in (401, 403):
            return None, salida(request)
        raise


def vista_ranchos(request, datos, error=None, status=200, valores=None, mensaje=None):
    asociaciones = [a for a in datos[1] if a["rol"] in ROLES_CON_ALTA]
    activo = datos[3]
    # Misma regla que fn_es_autoridad / puede_corregir: admin o técnico de la asociación del rancho.
    puede_alta_atrasada = bool(activo) and activo.get("asociacion_id") is not None and any(
        str(a.get("id")) == str(activo["asociacion_id"]) for a in asociaciones)
    return pagina_con_sesion(request, "ranchos.html", datos, status,
                             asociaciones=asociaciones, error=error,
                             valores=valores or {}, mensaje=mensaje,
                             puede_alta_atrasada=puede_alta_atrasada)


# ---------- Rutas ----------

@router.get("", include_in_schema=False)
def inicio():
    return RedirectResponse("/panel/ranchos", status_code=303)


@router.get("/login", include_in_schema=False)
def login_pagina(request: Request):
    return pagina(request, "login.html", error=None)


@router.post("/login", include_in_schema=False)
async def login_enviar(request: Request):
    form = await request.form()
    verificar_csrf(request, form)
    credenciales = {"email": str(form.get("email", "")),
                    "password": str(form.get("password", ""))}
    result = await api(request, "POST", "/auth/login", json=credenciales)
    if result.status_code != 200:
        return pagina(request, "login.html", 401 if result.status_code == 401 else 400,
                      error="No se pudo iniciar sesión. Revisa tus credenciales.")
    tokens = result.json()
    uid = decodificar_token(tokens["access_token"], "access")["sub"]
    try:
        await run_in_threadpool(contexto_asociacion, uid)
    except HTTPException as exc:
        return pagina(request, "login.html", exc.status_code, error=exc.detail)
    response = RedirectResponse("/panel/ranchos", status_code=303)
    cookie(response, request, TOKEN, tokens["access_token"], tokens["expira_en"])
    cookie(response, request, CSRF, secrets.token_urlsafe(32))
    response.delete_cookie(ACTIVO, path="/panel")
    return response


@router.get("/ranchos", include_in_schema=False)
async def ranchos_pagina(request: Request):
    datos, redireccion = await sesion_o_salida(request)
    if redireccion:
        return redireccion
    mensaje = "Rancho y productor registrados." if request.query_params.get("alta") == "ok" else None
    return vista_ranchos(request, datos, mensaje=mensaje)


@router.post("/rancho-activo", include_in_schema=False)
async def seleccionar(request: Request):
    form = await request.form()
    verificar_csrf(request, form)
    datos, redireccion = await sesion_o_salida(request)
    if redireccion:
        return redireccion
    elegido = str(form.get("rancho_id", ""))
    if not any(str(r["id"]) == elegido for r in datos[2]):
        raise HTTPException(404, "Rancho no disponible")
    response = RedirectResponse(ruta_interna(form.get("volver")), status_code=303)
    cookie(response, request, ACTIVO, elegido)
    return response


@router.post("/ranchos", include_in_schema=False)
async def alta(request: Request):
    form = await request.form()
    verificar_csrf(request, form)
    datos, redireccion = await sesion_o_salida(request)
    if redireccion:
        return redireccion
    token, asociaciones, _, _ = datos
    permitidas = {str(a["id"]) for a in asociaciones if a["rol"] in ROLES_CON_ALTA}
    if not permitidas:
        raise HTTPException(403, "No tienes permiso para esta acción")

    valores = {k: str(form.get(k, "")) for k in CAMPOS_ALTA}
    asociacion = valores["asociacion_id"]
    if not asociacion and len(permitidas) == 1:
        asociacion = next(iter(permitidas))
    if asociacion not in permitidas:
        return vista_ranchos(request, datos, "Selecciona una asociación autorizada.", 422, valores)

    body = {k: valores[k] for k in CAMPOS_RANCHO}
    body["asociacion_id"] = asociacion
    body["propietario"] = {
        "nombre": valores["productor_nombre"],
        "email": valores["email"],
        "telefono": valores["telefono"],
        "password": str(form.get("password", "")),
    }
    result = await api(request, "POST", "/ranchos", json=body,
                       headers={"Authorization": f"Bearer {token}"})
    if result.status_code == 401:
        return salida(request)
    if result.status_code != 201:
        # Nunca mostrar el input de validación: podría contener la contraseña.
        es_json = result.headers.get("content-type", "").startswith("application/json")
        payload = result.json() if es_json else {}
        detalle = payload.get("detalle") or payload.get("detail")
        conocido = isinstance(detalle, str) and result.status_code in (403, 409, 422)
        return vista_ranchos(request, datos, detalle if conocido else ERROR_ALTA,
                             result.status_code, valores)
    return RedirectResponse("/panel/ranchos?alta=ok", status_code=303)


@router.post("/logout", include_in_schema=False)
async def logout(request: Request):
    verificar_csrf(request, await request.form())
    return salida(request)
