"""HU-39 · Parámetros del rancho para los avisos locales (RF-11, RF-21).

  GET /ranchos/{rancho_id}/parametros   días de aviso de parto y de destete, zona horaria, etc.

Solo lectura: cualquier miembro del rancho, porque los avisos corren en el celular de cada uno.
Antes la app solo podía leerlos bajando todo el rancho con /sync/pull.
"""
from uuid import UUID

from fastapi import APIRouter
from sqlalchemy import text

from app.deps import DbUsuario, validar_rancho
from app.schemas.parametros import ParametrosRancho

router = APIRouter(tags=["Ranchos"])

CAMPOS = [c for c in ParametrosRancho.model_fields if c != "rancho_id"]

EJEMPLO = {"rancho_id": "0b3f6c0e-6f5d-4c0e-9d1b-2f3a4b5c6d7e", "zona_horaria": "America/Mexico_City",
           "dias_gestacion": 150, "ventana_parto_dias": 2, "aviso_parto_dias_antes": 7,
           "dias_alerta_destete": 75, "horas_gracia_sync": 48, "intervalo_min_partos": 120}


@router.get(
    "/ranchos/{rancho_id}/parametros", response_model=ParametrosRancho,
    summary="Parámetros del rancho para los avisos de parto y destete",
    description=(
        "Lo que la app necesita para calcular los avisos sin internet (HU-39): días de aviso "
        "antes de la ventana de parto, edad de destete (60, 75 o 90 días) y zona horaria.\n\n"
        "- Cualquier miembro del rancho puede leerlos.\n"
        "- Si el rancho no tiene fila de parámetros, regresa los valores por omisión de la BD."
    ),
    responses={
        200: {"content": {"application/json": {"example": EJEMPLO}}},
        404: {"description": "El rancho no existe o no tienes acceso a él (HU-10)."},
    },
)
def parametros_rancho(rancho_id: UUID, conn: DbUsuario):
    validar_rancho(conn, rancho_id)  # lectura: cualquier miembro; 404 si es de otro rancho
    fila = conn.execute(
        text(f"SELECT {', '.join(CAMPOS)} FROM parametros_rancho WHERE rancho_id = :r"),
        {"r": rancho_id},
    ).mappings().first()
    return ParametrosRancho(rancho_id=rancho_id, **(fila or {}))
