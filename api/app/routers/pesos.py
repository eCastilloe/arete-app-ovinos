"""HU-36 · Historial de pesos y GDP de un animal (RF-15).

  GET /animales/{animal_id}/pesos   pesos del animal y su ganancia diaria por tramo

Solo lectura: cualquier miembro del rancho. Un animal dado de baja conserva su historial
y también se puede consultar (RN-07). Los pesos se registran con HU-33 (pesajes y destete);
el peso al nacer viene del parto.
"""
from uuid import UUID

from fastapi import APIRouter, HTTPException
from sqlalchemy import text

from app.deps import DbUsuario, validar_rancho
from app.gdp import armar_tramos
from app.schemas.pesos import HistorialPesos

router = APIRouter(tags=["Pesos y GDP"])

EJEMPLO = {
    "animal_id": "0b3f6c0e-6f5d-4c0e-9d1b-2f3a4b5c6d7e",
    "folio": "OV-101",
    "fecha_nacimiento": "2026-06-01",
    "pesos": [
        {"tipo": "nacimiento", "fecha": "2026-06-01", "peso_kg": 3.2, "edad_dias": 0, "pesaje_id": None},
        {"tipo": "destete", "fecha": "2026-07-31", "peso_kg": 17.0, "edad_dias": 60,
         "pesaje_id": "5a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"},
    ],
    "tramos": [{"desde_tipo": "nacimiento", "desde_fecha": "2026-06-01", "hasta_tipo": "destete",
                "hasta_fecha": "2026-07-31", "dias": 60, "ganancia_kg": 13.8, "gdp_kg_dia": 0.23}],
    "resumen": {"gdp_nac_destete": 0.23, "gdp_destete_150": None},
}


@router.get(
    "/animales/{animal_id}/pesos", response_model=HistorialPesos,
    summary="Historial de pesos y ganancia diaria (GDP) de un animal",
    description=(
        "Devuelve los pesos del animal de más viejo a más nuevo y la **GDP entre pesajes "
        "consecutivos** (`tramos`), lista para la tabla o gráfica de la ficha.\n\n"
        "- GDP = (peso final − peso inicial) / días, en kg/día con 3 decimales (RF-15).\n"
        "- El peso al nacer sale del parto; si la cría no lo tiene, el primer tramo parte de su "
        "primer pesaje.\n"
        "- Dos pesos del mismo día forman un tramo con `dias = 0` y `gdp_kg_dia = null`.\n"
        "- `resumen` trae las GDP por hito que usa la Sábana (vista `v_pesos_gdp`).\n"
        "- Un animal dado de baja conserva su historial y se puede consultar."
    ),
    responses={
        200: {"content": {"application/json": {"example": EJEMPLO}}},
        404: {"description": "El animal no existe o es de un rancho al que no tienes acceso (HU-10)."},
    },
)
def historial_pesos(animal_id: UUID, conn: DbUsuario):
    # Con RLS, un animal de otro rancho no aparece → 404 (igual que la ficha).
    animal = conn.execute(
        text("""SELECT id, rancho_id, folio, fecha_nacimiento, parto_origen_id
                  FROM animal WHERE id = :id AND eliminado_en IS NULL"""),
        {"id": animal_id},
    ).mappings().first()
    if animal is None:
        raise HTTPException(404, "Animal no encontrado")
    rancho_id = animal["rancho_id"]
    validar_rancho(conn, rancho_id)  # lectura: cualquier miembro del rancho

    fecha_nac = animal["fecha_nacimiento"]
    puntos = []
    if fecha_nac is not None:
        peso_nac = conn.execute(
            text("""SELECT pc.peso_nacimiento_kg FROM parto_cria pc
                      JOIN parto b ON b.id = pc.parto_id AND b.rancho_id = :r
                     WHERE pc.cria_id = :a AND pc.parto_id = :p AND pc.rancho_id = :r
                       AND pc.eliminado_en IS NULL AND b.eliminado_en IS NULL
                     LIMIT 1"""),
            {"a": animal_id, "r": rancho_id, "p": animal["parto_origen_id"]},
        ).scalar()
        if peso_nac is not None:
            puntos.append({"tipo": "nacimiento", "fecha": fecha_nac, "peso_kg": peso_nac,
                           "edad_dias": 0, "pesaje_id": None})

    pesajes = conn.execute(
        text("""SELECT id AS pesaje_id, tipo, fecha, peso_kg, edad_dias FROM pesaje
                 WHERE animal_id = :a AND rancho_id = :r AND eliminado_en IS NULL
                 ORDER BY fecha, creado_en, id"""),
        {"a": animal_id, "r": rancho_id},
    ).mappings().all()
    puntos += [dict(p) for p in pesajes]

    resumen = conn.execute(
        text("SELECT gdp_nac_destete, gdp_destete_150 FROM v_pesos_gdp WHERE animal_id = :a"),
        {"a": animal_id},
    ).mappings().first() or {"gdp_nac_destete": None, "gdp_destete_150": None}

    return {"animal_id": animal_id, "folio": animal["folio"], "fecha_nacimiento": fecha_nac,
            "pesos": puntos, "tramos": armar_tramos(puntos), "resumen": resumen}
