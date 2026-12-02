"""HU-48 · Exportación de la Sábana (RF-13, RF-04).

  GET /ranchos/{rancho_id}/sabana?desde=&hasta=&incluir_bajas=   descarga el .xlsx del rancho

Productor, Encargado con permiso de exportación y Asociación/Técnico. Sin permiso → 403;
rancho ajeno → 404 (CA-04.2). El archivo lo arma HU-47 (app/sabana.py) en memoria y cada
exportación queda en exportacion_sabana, en la misma transacción que la consulta.
"""
import hashlib
import re
import unicodedata
from datetime import date, datetime
from urllib.parse import quote
from uuid import UUID

from fastapi import APIRouter, HTTPException, Query, Response
from sqlalchemy import text

from app.deps import DbUsuario, validar_rancho
from app.sabana import ZONA, consultar_filas, generar_sabana

router = APIRouter(tags=["Sábana"])

XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"


def nombre_archivo(rancho: str, fecha: date) -> str:
    """Sabana_<rancho>_<AAAA-MM-DD>.xlsx (CA-13.5), solo con letras, números y guiones bajos."""
    ascii_ = unicodedata.normalize("NFKD", rancho).encode("ascii", "ignore").decode()
    limpio = re.sub(r"[^A-Za-z0-9]+", "_", ascii_).strip("_") or "rancho"
    return f"Sabana_{limpio}_{fecha.isoformat()}.xlsx"


@router.get(
    "/ranchos/{rancho_id}/sabana",
    summary="Descargar la Sábana (.xlsx) del rancho",
    description=(
        "Genera la Sábana con las 24 columnas A–X (HU-47) y la entrega como archivo.\n\n"
        "- `desde` y `hasta` filtran por **fecha de nacimiento** (inclusive); se pueden usar solos o juntos.\n"
        "- Sin `incluir_bajas` solo salen los animales activos.\n"
        "- Requiere el permiso de exportación del rancho (el Productor y la Asociación lo tienen siempre).\n"
        "- Cada descarga queda registrada en la bitácora de exportaciones con el número de filas y el SHA-256 del archivo."
    ),
    response_class=Response,
    responses={
        200: {"content": {XLSX_MIME: {}}, "description": "El archivo .xlsx"},
        403: {"description": "Sin permiso de exportación en este rancho (CA-04.2)."},
        404: {"description": "El rancho no existe o no tienes acceso a él (HU-10)."},
        422: {"description": "`desde` es posterior a `hasta`."},
    },
)
def exportar_sabana(
    rancho_id: UUID,
    conn: DbUsuario,
    desde: date | None = Query(None, description="Fecha de nacimiento inicial (AAAA-MM-DD)"),
    hasta: date | None = Query(None, description="Fecha de nacimiento final (AAAA-MM-DD)"),
    incluir_bajas: bool = Query(False, description="Incluir animales muertos, vendidos, de desecho o transferidos"),
):
    if desde and hasta and desde > hasta:
        raise HTTPException(422, "La fecha inicial no puede ser posterior a la final")
    validar_rancho(conn, rancho_id, "puede_exportar")

    corte = datetime.now(ZONA)
    filas = consultar_filas(conn, rancho_id, desde, hasta, incluir_bajas)
    contenido = generar_sabana(filas, corte)

    # La bitácora pide un periodo: sin filtros, va del nacimiento más antiguo a la fecha de corte.
    nacimientos = [f["D_fecha_nacimiento"] for f in filas if f.get("D_fecha_nacimiento")]
    periodo_hasta = hasta or corte.date()
    periodo_desde = min(desde or min(nacimientos, default=periodo_hasta), periodo_hasta)
    conn.execute(
        text("""INSERT INTO exportacion_sabana (rancho_id, periodo_desde, periodo_hasta, generada_por, filas, sha256)
                VALUES (:r, :d, :h, fn_usuario_actual(), :n, :s)"""),
        {"r": rancho_id, "d": periodo_desde, "h": periodo_hasta, "n": len(filas),
         "s": hashlib.sha256(contenido).hexdigest()},
    )

    rancho = conn.execute(text("SELECT nombre FROM rancho WHERE id = :r"), {"r": rancho_id}).scalar_one()
    nombre = nombre_archivo(rancho, corte.date())
    return Response(contenido, media_type=XLSX_MIME, headers={
        "Content-Disposition": f"attachment; filename=\"{nombre}\"; filename*=UTF-8''{quote(nombre)}",
        "Cache-Control": "no-store",
    })
