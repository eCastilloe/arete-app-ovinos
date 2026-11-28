"""HU-21 · Bajas lógicas (RF-17, RN-07).

  POST /animales/{animal_id}/baja   registra la muerte, venta o desecho de un animal

El animal nunca se borra: la BD ya tiene la tabla `baja` y sus triggers. Al insertar la
baja, `fn_aplicar_baja` pone la situación (muerto, vendido o desecho), lo saca del corral y
cierra su ubicación; `fn_validar_baja` rechaza con OV009 a un animal que ya no está activo.
Por eso no se revisa la situación aquí: el trigger responde con el código del contrato.
Requiere el permiso puede_editar (SRS §2.3, CU-09).
"""
from uuid import UUID

from fastapi import APIRouter, HTTPException, status
from sqlalchemy import text

from app.deps import DbUsuario, validar_rancho
from app.routers.pesajes import _hermanas_pendientes  # misma regla de "crías pendientes" que el destete
from app.schemas.baja import BajaCrear, BajaSalida

router = APIRouter(tags=["Bajas"])


@router.post("/animales/{animal_id}/baja", response_model=BajaSalida,
             status_code=status.HTTP_201_CREATED)
def registrar_baja(animal_id: UUID, datos: BajaCrear, conn: DbUsuario):
    # Con RLS, un animal de otro rancho no aparece → 404 (igual que la ficha).
    animal = conn.execute(
        text("""SELECT id, rancho_id, situacion, es_externo, categoria, fecha_nacimiento,
                       madre_id, parto_origen_id
                  FROM animal WHERE id = :id AND eliminado_en IS NULL"""),
        {"id": animal_id},
    ).mappings().first()
    if animal is None:
        raise HTTPException(404, "Animal no encontrado")
    rancho_id = animal["rancho_id"]
    validar_rancho(conn, rancho_id, "puede_editar")

    # Un animal que ya no está activo lo rechaza el trigger con OV009; no se adelanta la
    # validación de la fecha para que ese código sea el que llegue al cliente.
    disponible = animal["situacion"] == "activo" and not animal["es_externo"]
    if disponible and animal["fecha_nacimiento"] and datos.fecha < animal["fecha_nacimiento"]:
        raise HTTPException(422, "La fecha de la baja es anterior al nacimiento del animal")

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
