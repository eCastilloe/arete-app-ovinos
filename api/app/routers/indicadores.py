"""HU-50 · API de indicadores productivos (RF-10).

  GET /ranchos/{rancho_id}/indicadores   % preñez, % partos, prolificidad, mortalidad y peso al destete

Solo lectura: cualquier miembro del rancho. Este endpoint solo reúne los conteos del periodo
en la BD; las fórmulas están en app/indicadores.py.
"""
from datetime import date
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, HTTPException, Query
from sqlalchemy import text

from app.deps import DbUsuario, validar_rancho
from app.indicadores import calcular_indicadores
from app.schemas.animal import hoy_jalisco
from app.schemas.indicadores import Indicadores

router = APIRouter(tags=["Indicadores"])

EJEMPLO = {
    "rancho_id": "0b3f6c0e-6f5d-4c0e-9d1b-2f3a4b5c6d7e", "desde": "2026-01-01", "hasta": "2026-11-12",
    "pct_prenez": {"valor": 90.0, "texto": "90.0 %", "numerador": 9, "denominador": 10},
    "pct_partos": {"valor": 88.9, "texto": "88.9 %", "numerador": 8, "denominador": 9},
    "prolificidad": {"valor": 1.5, "texto": "1.50", "numerador": 12, "denominador": 8},
    "pct_mortalidad_nac_destete": {"valor": 8.3, "texto": "8.3 %", "numerador": 1, "denominador": 12},
    "peso_promedio_destete_kg": {"valor": 17.5, "texto": "17.5 kg", "numerador": 35, "denominador": 2},
    "conteos": {"expuestas": 10, "prenadas": 9, "paridas": 8, "hembras_paridas_periodo": 8,
                "partos_periodo": 8, "crias_nacidas": 12, "nacidas_muertas": 0, "muertas_antes_destete": 1,
                "destetadas": 2},
}

SQL_EMPADRES = """
SELECT count(DISTINCT hembra_id) AS expuestas,
       count(DISTINCT hembra_id) FILTER (WHERE prenez_estado = 'gestante'
                                            OR resultado IN ('parida', 'aborto')) AS prenadas,
       count(DISTINCT hembra_id) FILTER (WHERE resultado = 'parida') AS paridas
  FROM evento_reproductivo
 WHERE rancho_id = :r AND eliminado_en IS NULL AND fecha_inicio BETWEEN :d AND :h"""

SQL_CRIAS = """
SELECT count(DISTINCT p.madre_id) AS hembras_paridas_periodo,
       count(DISTINCT p.id) AS partos_periodo,
       count(*) AS crias_nacidas,
       count(*) FILTER (WHERE NOT pc.nacio_vivo) AS nacidas_muertas,
       count(*) FILTER (WHERE pc.nacio_vivo AND EXISTS (
           SELECT 1 FROM baja b
            WHERE b.animal_id = pc.cria_id AND b.tipo = 'muerte' AND b.eliminado_en IS NULL
              AND NOT EXISTS (SELECT 1 FROM destete d
                               WHERE d.cria_id = pc.cria_id AND d.eliminado_en IS NULL)
       )) AS muertas_antes_destete
  FROM parto p
  JOIN parto_cria pc ON pc.parto_id = p.id AND pc.eliminado_en IS NULL
 WHERE p.rancho_id = :r AND p.eliminado_en IS NULL AND p.estado <> 'anulado'
   AND p.fecha_parto BETWEEN :d AND :h"""

SQL_DESTETE = """
SELECT count(*) AS destetadas, coalesce(sum(ps.peso_kg), 0) AS suma_peso_destete
  FROM pesaje ps
  JOIN parto_cria pc ON pc.cria_id = ps.animal_id AND pc.eliminado_en IS NULL
  JOIN parto p ON p.id = pc.parto_id AND p.eliminado_en IS NULL AND p.estado <> 'anulado'
 WHERE ps.tipo = 'destete' AND ps.eliminado_en IS NULL AND ps.rancho_id = :r
   AND p.rancho_id = :r AND p.fecha_parto BETWEEN :d AND :h"""


@router.get(
    "/ranchos/{rancho_id}/indicadores", response_model=Indicadores,
    summary="Indicadores productivos del rancho por periodo",
    description=(
        "Calcula para el rancho y el periodo elegido (por defecto, del 1 de enero de este año a hoy):\n\n"
        "- **% de preñez** = preñadas / expuestas\n"
        "- **% de partos** = paridas / preñadas\n"
        "- **Prolificidad** = crías nacidas / partos (una hembra que pare dos veces en el periodo cuenta dos partos)\n"
        "- **% de mortalidad nacimiento–destete** = crías muertas antes del destete / crías nacidas "
        "(cuenta las que nacieron muertas y las que murieron antes de destetarse)\n"
        "- **Peso promedio al destete** (kg)\n\n"
        "**Qué entra en el periodo.** Preñez y partos cuentan los empadres o servicios que "
        "*iniciaron* en el periodo (`desde`–`hasta`, inclusive). Prolificidad, mortalidad y peso al "
        "destete cuentan las crías de los partos con *fecha de parto* en el periodo.\n\n"
        "Si no hay con qué calcular un indicador (por ejemplo, un periodo sin hembras expuestas), "
        "su `valor` es `null` y su `texto` es \"Sin datos\"; nunca hay una división entre cero. "
        "Cada indicador trae su numerador y denominador para poder revisarlo."
    ),
    responses={
        200: {"content": {"application/json": {"example": EJEMPLO}}},
        404: {"description": "El rancho no existe o no tienes acceso a él (HU-10)."},
        422: {"description": "`desde` no puede ser posterior a `hasta`, o una fecha no es válida."},
    },
)
def indicadores_del_rancho(
    rancho_id: UUID,
    conn: DbUsuario,
    desde: Annotated[date | None, Query(description="Inicio del periodo (AAAA-MM-DD). Por defecto, 1 de enero de este año")] = None,
    hasta: Annotated[date | None, Query(description="Fin del periodo (AAAA-MM-DD), inclusive. Por defecto, hoy")] = None,
):
    validar_rancho(conn, rancho_id)  # lectura: cualquier miembro del rancho (RF-10)
    hoy = hoy_jalisco()
    desde = desde or date(hoy.year, 1, 1)
    hasta = hasta or hoy
    if desde > hasta:
        raise HTTPException(422, "La fecha 'desde' no puede ser posterior a 'hasta'")

    params = {"r": rancho_id, "d": desde, "h": hasta}
    conteos = {**conn.execute(text(SQL_EMPADRES), params).mappings().one(),
               **conn.execute(text(SQL_CRIAS), params).mappings().one(),
               **conn.execute(text(SQL_DESTETE), params).mappings().one()}
    indicadores = calcular_indicadores({
        "expuestas": conteos["expuestas"], "prenadas": conteos["prenadas"], "paridas": conteos["paridas"],
        "partos": conteos["partos_periodo"], "crias_nacidas": conteos["crias_nacidas"],
        "nacidas_muertas": conteos["nacidas_muertas"], "muertas_predestete": conteos["muertas_antes_destete"],
        "destetadas": conteos["destetadas"], "suma_peso_destete": conteos["suma_peso_destete"],
    })
    return {"rancho_id": rancho_id, "desde": desde, "hasta": hasta, **indicadores,
            "conteos": {k: conteos[k] for k in (
                "expuestas", "prenadas", "paridas", "hembras_paridas_periodo", "partos_periodo", "crias_nacidas",
                "nacidas_muertas", "muertas_antes_destete", "destetadas")}}
