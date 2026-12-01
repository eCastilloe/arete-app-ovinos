"""HU-31 · Consulta de auditoría de un parto (RF-19, CA-19.1 a CA-19.3).

GET /partos/{parto_id}/bitacora: correcciones aplicadas, en orden cronológico.
No define operaciones de escritura ni consulta global de bitacora_auditoria.
El rancho se obtiene del parto y se valida antes de consultar su historial.
"""
from uuid import UUID

from fastapi import APIRouter, HTTPException, Query, Response
from sqlalchemy import text

from app.deps import DbUsuario, validar_rancho
from app.schemas.bitacora import BirthAuditPage

router = APIRouter(tags=["Bitácora"])

APPLIED_FILTER = """
    c.parto_id = :parto_id AND c.rancho_id = :rancho_id
    AND c.estado = 'aplicada' AND c.eliminado_en IS NULL
"""

AUDIT_SQL = """
SELECT c.id, c.tipo, c.datos_antes, c.datos_despues, c.motivo,
       jsonb_build_object('id', u.id, 'nombre', u.nombre) AS aprobada_por,
       c.resuelta_en AS aprobada_en, c.aplicada_en,
       COALESCE((
           SELECT jsonb_agg(jsonb_build_object(
               'id', f.id,
               'mime', f.mime,
               'estado_subida', f.estado_subida,
               'url_consulta', CASE WHEN f.estado_subida = 'subida'
                   THEN '/fotos/' || f.id::text || '/url' ELSE NULL END
           ) ORDER BY f.creado_en, f.id)
           FROM foto_evidencia f
           WHERE f.correccion_id = c.id AND f.rancho_id = :rancho_id
             AND f.eliminado_en IS NULL
       ), '[]'::jsonb) AS fotos
FROM correccion c
JOIN usuario u ON u.id = c.resuelta_por
WHERE """ + APPLIED_FILTER + """
ORDER BY c.aplicada_en ASC, c.id ASC
LIMIT :limite OFFSET :desplazamiento
"""


def _authorize_reader(conn, ranch_id: UUID):
    """RF-19: productor del rancho o autoridad de su Asociación; no basta leerlo."""
    validar_rancho(conn, ranch_id)
    allowed = conn.execute(text("""
        SELECT fn_es_autoridad(fn_usuario_actual(), :rancho_id)
            OR EXISTS (
                SELECT 1 FROM membresia_rancho
                WHERE usuario_id = fn_usuario_actual() AND rancho_id = :rancho_id
                  AND rol = 'productor' AND activo AND eliminado_en IS NULL
            )
    """), {"rancho_id": ranch_id}).scalar()
    if not allowed:
        raise HTTPException(403, "Solo el Productor del rancho o la Asociación/Técnico "
                                 "pueden consultar esta bitácora")


@router.get(
    "/partos/{parto_id}/bitacora",
    response_model=BirthAuditPage,
    summary="Consultar la bitácora de un parto (solo lectura)",
    description="Devuelve únicamente correcciones aplicadas, desde la más antigua. "
                "Incluye los valores originales y finales, motivo, aprobador, fechas "
                "y referencias a fotos. El Productor consulta su rancho; la Asociación "
                "y el Técnico consultan los ranchos autorizados. Encargados y Veterinarios "
                "sin otra membresía habilitante reciben 403 (RF-19). "
                "No permite crear, editar ni eliminar auditoría.",
    responses={
        401: {"description": "Sesión ausente, inválida o vencida"},
        403: {"description": "Acceso al rancho pero sin rol de consulta de auditoría"},
        404: {"description": "Parto inexistente o fuera del rancho autorizado"},
    },
)
def get_birth_audit(
    parto_id: UUID,
    conn: DbUsuario,
    response: Response,
    limite: int = Query(50, ge=1, le=200),
    desplazamiento: int = Query(0, ge=0),
):
    # RLS limita esta primera lectura. validar_rancho añade defensa explícita,
    # incluso si una configuración de desarrollo utiliza un rol sin RLS.
    birth = conn.execute(text("""
        SELECT id, rancho_id FROM parto
        WHERE id = :parto_id AND eliminado_en IS NULL
    """), {"parto_id": parto_id}).mappings().first()
    if birth is None:
        raise HTTPException(404, "No encontrado")
    ranch_id = birth["rancho_id"]
    _authorize_reader(conn, ranch_id)

    parameters = {"parto_id": parto_id, "rancho_id": ranch_id,
                  "limite": limite, "desplazamiento": desplazamiento}
    total = conn.execute(text("SELECT count(*) FROM correccion c WHERE " + APPLIED_FILTER),
                         parameters).scalar_one()
    entries = conn.execute(text(AUDIT_SQL), parameters).mappings().all()
    response.headers["Cache-Control"] = "no-store"
    return {
        "parto_id": parto_id,
        "rancho_id": ranch_id,
        "total": total,
        "limite": limite,
        "desplazamiento": desplazamiento,
        "items": [dict(entry) for entry in entries],
    }
