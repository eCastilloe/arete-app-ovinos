"""HU-48 · Endpoint de exportación de la Sábana (RF-13, RF-04, CA-13.5).

  GET /ranchos/{rancho_id}/sabana?desde=&hasta=&incluir_bajas=   descarga el .xlsx

- Solo con permiso de exportación: productor, encargado con puede_exportar y la Asociación
  del rancho (403 sin permiso; 404 si el rancho no es accesible, RN-01).
- Una fila por animal del rancho (v_sabana: sin externos ni eliminados), filtrable por rango
  de fechas de nacimiento; las bajas solo con incluir_bajas.
- F, G y X salen de la misma consulta: la edad se calcula a la fecha de corte (CA-13.4).
- Cada descarga queda en exportacion_sabana con el periodo, las filas y el SHA-256 del archivo.
"""
import hashlib
import re
import unicodedata
from datetime import date
from urllib.parse import quote
from uuid import UUID

from fastapi import APIRouter, HTTPException, Query, Response
from sqlalchemy import text

from app.deps import DbUsuario, validar_rancho
from app.sabana import generar_xlsx
from app.schemas.animal import ZONA

router = APIRouter(tags=["Sábana"])

XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

# v_sabana no expone el id del animal; el folio es único por rancho entre los animales
# vigentes no externos (animal_folio_uq), que son justo los que incluye la vista.
SABANA_SQL = """
SELECT v.*
  FROM v_sabana v
  JOIN animal a ON a.rancho_id = v.rancho_id AND lower(a.folio) = lower(v."A_folio")
               AND a.eliminado_en IS NULL AND NOT a.es_externo
 WHERE v.rancho_id = :r
   AND (CAST(:incluir_bajas AS boolean) OR a.situacion = 'activo')
   AND (CAST(:desde AS date) IS NULL OR v."D_fecha_nacimiento" >= CAST(:desde AS date))
   AND (CAST(:hasta AS date) IS NULL OR v."D_fecha_nacimiento" <= CAST(:hasta AS date))
 ORDER BY lower(v."A_folio")
"""


def nombre_archivo(rancho: str, corte: date) -> tuple[str, str]:
    """(nombre ASCII para filename, nombre UTF-8 para filename*). CA-13.5: Sabana_<rancho>_<fecha>.xlsx."""
    limpio = re.sub(r"[^\w\- ]", "", rancho, flags=re.UNICODE).strip()
    limpio = re.sub(r"\s+", "_", limpio) or "rancho"
    utf8 = f"Sabana_{limpio}_{corte.isoformat()}.xlsx"
    ascii_ = unicodedata.normalize("NFKD", utf8).encode("ascii", "ignore").decode("ascii")
    return ascii_, utf8


@router.get(
    "/ranchos/{rancho_id}/sabana",
    response_class=Response,
    summary="Descargar la Sábana del rancho en Excel (.xlsx, 24 columnas A–X)",
    description=(
        "Genera la Sábana del rancho con el formato de la Asociación (SRS §3.4.1).\n\n"
        "- `desde` / `hasta`: rango de **fechas de nacimiento** (opcionales). Con rango, los "
        "animales sin fecha de nacimiento no se incluyen.\n"
        "- `incluir_bajas`: también los animales vendidos, muertos, de desecho o transferidos.\n"
        "- Requiere permiso de exportación; la Asociación exporta los ranchos de su asociación.\n"
        "- Cada descarga se registra en `exportacion_sabana`."
    ),
    responses={
        200: {"content": {XLSX: {}}, "description": "Archivo Sabana_<rancho>_<AAAA-MM-DD>.xlsx"},
        403: {"description": "Sin permiso de exportación"},
        404: {"description": "Rancho inexistente o sin acceso"},
        422: {"description": "Rango de fechas inválido"},
    },
)
def exportar_sabana(
    rancho_id: UUID,
    conn: DbUsuario,
    desde: date | None = Query(None, description="Fecha de nacimiento desde (AAAA-MM-DD)"),
    hasta: date | None = Query(None, description="Fecha de nacimiento hasta (AAAA-MM-DD)"),
    incluir_bajas: bool = Query(False, description="Incluir animales dados de baja"),
):
    validar_rancho(conn, rancho_id, "puede_exportar")
    if desde and hasta and desde > hasta:
        raise HTTPException(422, "La fecha inicial no puede ser posterior a la final")

    filas = [dict(f) for f in conn.execute(text(SABANA_SQL), {
        "r": rancho_id, "desde": desde, "hasta": hasta, "incluir_bajas": incluir_bajas}).mappings()]
    corte = conn.execute(text("SELECT now()")).scalar_one().astimezone(ZONA)
    # Todas las filas llevan el mismo corte (now() es fijo en la transacción).
    archivo, total = generar_xlsx(filas)

    nacimientos = [f["D_fecha_nacimiento"] for f in filas if f.get("D_fecha_nacimiento")]
    periodo_hasta = hasta or corte.date()
    periodo_desde = desde or min(nacimientos + [periodo_hasta])
    conn.execute(text("""
        INSERT INTO exportacion_sabana (rancho_id, periodo_desde, periodo_hasta, generada_por, filas, sha256)
        VALUES (:r, :desde, :hasta, fn_usuario_actual(), :filas, :sha)"""),
        {"r": rancho_id, "desde": min(periodo_desde, periodo_hasta), "hasta": periodo_hasta,
         "filas": total, "sha": hashlib.sha256(archivo).hexdigest()})

    rancho = conn.execute(text("SELECT nombre FROM rancho WHERE id = :r"), {"r": rancho_id}).scalar_one()
    ascii_, utf8 = nombre_archivo(rancho, corte.date())
    return Response(content=archivo, media_type=XLSX, headers={
        "Content-Disposition": f"attachment; filename=\"{ascii_}\"; filename*=UTF-8''{quote(utf8)}",
        "Cache-Control": "no-store",
        "X-Sabana-Filas": str(total),
    })

