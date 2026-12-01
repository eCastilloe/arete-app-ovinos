from pathlib import Path
from fastapi import FastAPI
from fastapi.staticfiles import StaticFiles
from sqlalchemy import text
from app.db import engine
from app.almacenamiento import AlmacenamientoNoConfigurado, ErrorAlmacenamiento
from app.routers import auth, animales, correcciones, encargados, fotos, partos, ranchos, pesajes, reproduccion, bajas
from app.routers import bitacora, pesos
from app.routers import panel
from app.routers import panel_hu30
from app.routers import panel_hu32

app = FastAPI(title="Arete API", description="API del sistema de control de ranchos ovinos", version="0.1.0")
from fastapi.responses import JSONResponse
from sqlalchemy.exc import DBAPIError

OV = {
    "OV001": (403, "El parto está bloqueado y no se puede modificar"),
    "OV002": (409, "Fuera de la ventana de registro: solicita el alta a la Asociación"),
    "OV003": (422, "El número de crías no coincide"),
    "OV004": (422, "Falta la foto de evidencia"),
    "OV005": (422, "Los datos de una cría son inconsistentes"),
    "OV006": (422, "La madre o el semental no son válidos"),
    "OV007": (422, "La corrección no es válida"),
    "OV008": (403, "No se permite borrar registros"),
    "OV009": (409, "El animal no está disponible"),
    "OV010": (403, "No tienes permiso para esta acción"),
}

# HU-21: mismos códigos que lanza fn_validar_baja, con mensajes de la baja (POST /animales/{id}/baja).
OV_BAJA = {
    "OV006": (422, "La fecha de baja no puede ser anterior al nacimiento"),
    "OV009": (409, "El animal ya fue dado de baja o no está activo"),
}


# Índices únicos → campo del formulario y mensaje (HU-17, CA-05.2)
UNICOS = {
    "animal_folio_uq": ("folio", "Ya existe un animal con ese folio en este rancho"),
    "animal_siniiga_uq": ("siniiga", "Ese chip SINIIGA ya está registrado"),
    "animal_registro_uq": ("registro_uno", "Ese folio de registro ya está registrado"),
    "animal_pkey": ("id", "Ya existe un animal con ese id"),
    "usuario_email_uq": ("email", "Ya existe una cuenta con ese correo"),             # HU-11
    "membresia_rancho_uq": ("usuario_id", "Esa persona ya pertenece a este rancho"),  # HU-11
    "pesaje_hito_uq": ("tipo", "Este animal ya tiene un pesaje de ese tipo"),         # HU-33
    "pesaje_pkey": ("id", "Ya existe un pesaje con ese id"),                          # HU-33
    "destete_cria_uq": ("cria_id", "Esta cría ya fue destetada"),                     # HU-33
    "destete_pkey": ("id", "Ya existe un destete con ese id"),                        # HU-33
    "foto_evidencia_pkey": ("foto_id", "Ya existe una foto con ese id"),             # HU-05
    "foto_ruta_uq": ("foto_id", "Ya existe una foto en esa ruta"),                   # HU-05
    "baja_pkey": ("id", "Ya existe una baja con ese id"),                             # HU-21
    "baja_animal_uq": ("animal_id", "Este animal ya tiene una baja registrada"),     # HU-21
}


@app.exception_handler(DBAPIError)
async def errores_bd(request, exc):
    code = getattr(exc.orig, "sqlstate", None) or getattr(exc.orig, "pgcode", None)
    if code == "OV001" and request.url.path.startswith("/animales"):
        # En la ficha, OV001 viene del candado de nacimiento de una cría, no de un parto.
        return JSONResponse(status_code=403, content={
            "codigo": code,
            "detalle": "Los datos de nacimiento de esta cría están bloqueados; "
                       "solo la Asociación puede corregirlos"})
    if code in OV_BAJA and request.url.path.endswith("/baja"):
        # HU-21: fn_validar_baja usa OV006/OV009 con un sentido propio de la baja.
        status, msg = OV_BAJA[code]
        return JSONResponse(status_code=status, content={"codigo": code, "detalle": msg})
    if code in OV:
        status, msg = OV[code]
        return JSONResponse(status_code=status, content={"codigo": code, "detalle": msg})
    diag = getattr(exc.orig, "diag", None)
    restriccion = getattr(diag, "constraint_name", None)
    if code == "23505":  # valor repetido
        campo, msg = UNICOS.get(restriccion, (None, "El registro ya existe"))
        return JSONResponse(status_code=409,
                            content={"codigo": "DUPLICADO", "campo": campo, "detalle": msg})
    if code == "23514":  # CHECK de la BD (categoría/sexo, estado reproductivo…)
        return JSONResponse(status_code=422, content={
            "codigo": "DATOS_INVALIDOS", "restriccion": restriccion,
            "detalle": "Los datos no son coherentes (categoría, sexo o estado reproductivo)"})
    if code == "23503":  # llave foránea: raza o progenitor que no existe
        return JSONResponse(status_code=422, content={
            "codigo": "REFERENCIA_INVALIDA", "restriccion": restriccion,
            "detalle": "La raza o el progenitor no existe"})
    if code == "23502":  # NOT NULL: un campo obligatorio llegó vacío
        return JSONResponse(status_code=422, content={
            "codigo": "CAMPO_OBLIGATORIO", "campo": getattr(diag, "column_name", None),
            "detalle": "Falta un campo obligatorio"})
    raise exc


# HU-05: fallas de Supabase Storage. El mensaje nunca incluye la llave ni la respuesta.
@app.exception_handler(AlmacenamientoNoConfigurado)
async def almacenamiento_no_configurado(request, exc):
    return JSONResponse(status_code=503, content={
        "codigo": "ALMACENAMIENTO_NO_CONFIGURADO",
        "detalle": "El almacenamiento de fotos no está configurado"})


@app.exception_handler(ErrorAlmacenamiento)
async def error_almacenamiento(request, exc):
    return JSONResponse(status_code=502, content={
        "codigo": "ALMACENAMIENTO_NO_DISPONIBLE",
        "detalle": "No se pudo contactar el almacenamiento de fotos; inténtalo de nuevo"})


# HU-16: panel web de la Asociación (Jinja2 + estáticos servidos por la misma API).
STATIC_PANEL = Path(__file__).resolve().parent / "static" / "panel"
app.mount("/panel/static", StaticFiles(directory=str(STATIC_PANEL)), name="panel_static")
app.include_router(panel.router)
app.include_router(panel_hu30.router)
app.include_router(panel_hu32.router)
app.include_router(auth.router)
app.include_router(animales.router)
app.include_router(encargados.router)
app.include_router(partos.router)
app.include_router(correcciones.router)
app.include_router(ranchos.router)
app.include_router(pesajes.router)
app.include_router(reproduccion.router)
app.include_router(fotos.router)
app.include_router(bajas.router)
app.include_router(bitacora.router)
app.include_router(pesos.router)

@app.get("/salud", tags=["Sistema"])
def salud():
    try:
        with engine.connect() as con:
            con.execute(text("SELECT 1"))
        bd = "ok"
    except Exception:
        bd = "sin conexión"
    return {"estado": "ok", "bd": bd}
