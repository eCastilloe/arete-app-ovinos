"""HU-21 · Bajas lógicas (RF-17, RN-07).

  POST /animales/{animal_id}/baja   registra la muerte, venta o desecho de un animal

El animal nunca se borra: la BD ya tiene la tabla `baja` y sus triggers. Al insertar la
baja, `fn_aplicar_baja` pone la situación (muerto, vendido o desecho), lo saca del corral y
cierra su ubicación; `fn_validar_baja` rechaza con OV009 a un animal que ya no está activo y
con OV006 una fecha anterior al nacimiento. Esas reglas viven solo en la BD; app/main.py les
pone los mensajes de la baja (OV_BAJA).
Requiere el permiso puede_editar (SRS §2.3, CU-09). No existe DELETE (CA-17.3).
"""
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Body, HTTPException, status
from sqlalchemy import text

from app.deps import DbUsuario, validar_rancho
from app.routers.pesajes import _hermanas_pendientes  # misma regla de "crías pendientes" que el destete
from app.schemas.baja import BajaCrear, BajaSalida
from app.schemas.foto import Conflicto

router = APIRouter(tags=["Bajas"])

EJEMPLOS = {
    "muerte": {
        "summary": "Muerte",
        "description": "La muerte exige causa u observación.",
        "value": {"tipo": "muerte", "fecha": "2026-11-28", "causa": "Neumonía",
                  "etapa": "adulto", "observaciones": "Se encontró en el corral 3"},
    },
    "venta": {
        "summary": "Venta",
        "description": "Comprador y precio solo aplican a una venta.",
        "value": {"tipo": "venta", "fecha": "2026-11-28", "comprador": "Don Pepe",
                  "precio_total": 4200, "peso_kg": 61.5},
    },
    "desecho": {
        "summary": "Desecho",
        "value": {"tipo": "desecho", "fecha": "2026-11-28", "causa": "Mastitis crónica"},
    },
}

RESPUESTAS = {
    403: {"description": "Sin permiso de edición en el rancho (p. ej. Encargado solo de captura)."},
    404: {"description": "El animal no existe o es de un rancho al que no tienes acceso (HU-10)."},
    409: {"model": Conflicto,
          "description": "OV009: el animal ya fue dado de baja o no está activo.",
          "content": {"application/json": {"example": {
              "codigo": "OV009", "detalle": "El animal ya fue dado de baja o no está activo"}}}},
    422: {"description": "Datos inválidos: fecha futura, muerte sin causa, comprador o precio fuera "
                         "de una venta, o fecha anterior al nacimiento (OV006, con `codigo` y `detalle`)."},
}


@router.post(
    "/animales/{animal_id}/baja", response_model=BajaSalida, status_code=status.HTTP_201_CREATED,
    summary="Dar de baja un animal (muerte, venta o desecho)",
    description=(
        "Registra la baja lógica de un animal **activo**: su situación pasa a `muerto`, `vendido` "
        "o `desecho` y sale del inventario activo (consúltalo con `situacion=bajas` en "
        "`GET /ranchos/{rancho_id}/animales`). El animal y todo su historial se conservan; "
        "no existe borrado físico (RN-07).\n\n"
        "- La fecha no puede ser futura ni anterior al nacimiento.\n"
        "- La muerte exige `causa` u `observaciones`.\n"
        "- Requiere permiso de edición: Productor, Encargado con edición o Asociación/Técnico.\n"
        "- Si era la última cría lactante pendiente de su parto, la madre pasa a Mantenimiento "
        "(`madre_en_mantenimiento = true`)."
    ),
    responses=RESPUESTAS,
)
def registrar_baja(
    animal_id: UUID,
    datos: Annotated[BajaCrear, Body(openapi_examples=EJEMPLOS)],
    conn: DbUsuario,
):
    # Con RLS, un animal de otro rancho no aparece → 404 (igual que la ficha).
    # FOR UPDATE: si llegan dos bajas a la vez, la segunda espera a la primera y el trigger
    # la rechaza con OV009 (en lugar de chocar con baja_animal_uq y responder DUPLICADO).
    animal = conn.execute(
        text("""SELECT id, rancho_id, categoria, madre_id, parto_origen_id
                  FROM animal WHERE id = :id AND eliminado_en IS NULL
                   FOR UPDATE"""),
        {"id": animal_id},
    ).mappings().first()
    if animal is None:
        raise HTTPException(404, "Animal no encontrado")
    rancho_id = animal["rancho_id"]
    validar_rancho(conn, rancho_id, "puede_editar")

    baja = conn.execute(
        text("""INSERT INTO baja (id, rancho_id, animal_id, tipo, fecha, causa, etapa, comprador,
                                  precio_total, peso_kg, observaciones)
                VALUES (COALESCE(CAST(:id AS uuid), gen_random_uuid()), :r, :a, :t, :f, :c, :e,
                        :co, :pr, :p, :o)
                RETURNING id, animal_id, tipo, fecha, causa, observaciones, etapa, comprador,
                          precio_total, peso_kg"""),
        {"id": datos.id, "r": rancho_id, "a": animal_id, "t": datos.tipo, "f": datos.fecha,
         "c": datos.causa, "e": datos.etapa, "co": datos.comprador, "pr": datos.precio_total,
         "p": datos.peso_kg, "o": datos.observaciones},
    ).mappings().one()

    situacion = conn.execute(
        text("SELECT situacion FROM animal WHERE id = :a"), {"a": animal_id}).scalar_one()

    # Igual que al destetar (HU-33, CA-08.4): si era una cría lactante y ya no queda ninguna
    # del parto sin destetar ni dar de baja, la madre pasa a Mantenimiento (estado 'vacia').
    madre_en_mantenimiento = False
    if (animal["categoria"] == "cria_lactante" and animal["madre_id"]
            and _hermanas_pendientes(conn, rancho_id, animal) == 0):
        madre_en_mantenimiento = conn.execute(
            text("""UPDATE animal SET estado_reproductivo = 'vacia'
                     WHERE id = :m AND rancho_id = :r AND estado_reproductivo = 'lactancia'
                       AND situacion = 'activo' AND eliminado_en IS NULL
                    RETURNING id"""),
            {"m": animal["madre_id"], "r": rancho_id},
        ).first() is not None

    return {**baja, "situacion": situacion, "madre_en_mantenimiento": madre_en_mantenimiento}
