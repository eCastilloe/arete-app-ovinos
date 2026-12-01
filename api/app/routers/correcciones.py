"""Correcciones de partos por la Asociación (RF-07, RN-05, RN-06).

HU-29 · Alta extemporánea (CA-07.3):
  POST /ranchos/{rancho_id}/altas-extemporaneas   solo admin o técnico de la Asociación
HU-28 · Corrección auditada de un parto bloqueado (CA-07.1, CA-07.2, CA-07.4): ver la
sección HU-28 más abajo.

En el MVP el productor pide el alta por fuera del sistema (teléfono/WhatsApp, RF-07),
así que el técnico solicita, aprueba y aplica en UNA transacción, siguiendo el flujo
de la BD (docs/03 §6):
  1) correccion 'solicitada' (tipo alta_extemporanea, sin parto todavía)
  2) fotos de evidencia ligadas a la corrección
  3) 'aprobada' → el trigger exige autoridad (OV010) y foto (OV004)
  4) fn_iniciar_correccion → el trigger del parto no aplica la ventana del mes
  5) parto + crías con alta_extemporanea = true
  6) fn_finalizar_correccion → corrección 'aplicada' e inmutable (OV007)
La bitácora registra cada fila con el correccion_id (RF-19).

Foto de evidencia: nace en 'pendiente' y su SHA-256 queda comprometido desde esta
transacción. Quien solicita y aprueba es el mismo técnico, que ya tiene la foto; los
bytes se suben después con /fotos/firma (entidad = "correccion", HU-05), que sí permite
subir las fotos registradas junto con la corrección. El panel marca las altas cuya
foto siga pendiente (fotos[].estado_subida). En la corrección de partos guardados
(HU-28) se modifica un registro bloqueado, por eso ahí se exige la foto 'subida' antes de aplicar.
"""
import json
from uuid import UUID, uuid4

from fastapi import APIRouter, HTTPException, status
from fastapi.responses import JSONResponse
from sqlalchemy import text

from app.deps import DbUsuario, validar_autoridad
from app.routers.partos import (
    TIPOS_PARTO, detalle_parto, insertar_fotos, insertar_parto_y_crias, validar_madre_y_semental,
)
from app.schemas.correccion import (
    AplicarEntrada, CambiosParto, CorreccionCrear, CorreccionSalida, PartoCorregidoSalida,
    RechazarEntrada,
)
from app.schemas.parto import AltaExtemporaneaCrear, AltaExtemporaneaSalida

router = APIRouter(tags=["Correcciones"])

MES_ABIERTO = ("Este parto es del mes en curso: el productor lo puede registrar normalmente. "
               "El alta extemporánea es solo para meses ya cerrados.")


def _es_mes_en_curso(conn, rancho_id: UUID, fecha) -> bool:
    """Compara contra el mes actual en la zona del rancho (igual que el trigger, RN-03)."""
    return conn.execute(text("""
        SELECT date_trunc('month', CAST(:f AS date))
             = date_trunc('month', (now() AT TIME ZONE COALESCE(
                 (SELECT zona_horaria FROM parametros_rancho WHERE rancho_id = :r),
                 'America/Mexico_City'))::date)
    """), {"f": fecha, "r": rancho_id}).scalar()


@router.post("/ranchos/{rancho_id}/altas-extemporaneas", response_model=AltaExtemporaneaSalida,
             status_code=status.HTTP_201_CREATED,
             responses={409: {"description": "MES_EN_CURSO: el parto es del mes en curso; "
                                             "lo registra el productor"}},
             summary="Dar de alta un parto de un mes cerrado (solo Asociación/Técnico)")
def alta_extemporanea(rancho_id: UUID, datos: AltaExtemporaneaCrear, conn: DbUsuario):
    validar_autoridad(conn, rancho_id)               # 404 otro rancho · 403 productor (CA-07.4)
    if _es_mes_en_curso(conn, rancho_id, datos.fecha_parto):
        # Mismo formato que los OVxxx y DUPLICADO de app/main.py. Aún no se escribió nada.
        return JSONResponse(status_code=409,
                            content={"codigo": "MES_EN_CURSO", "detalle": MES_ABIERTO})
    madre = validar_madre_y_semental(conn, rancho_id, datos)

    # 1) Solicitud. datos_propuestos guarda lo que se pidió registrar (sin el motivo).
    correccion_id = uuid4()
    conn.execute(text("""
        INSERT INTO correccion (id, rancho_id, tipo, motivo, datos_propuestos, solicitada_por)
        VALUES (:id, :r, 'alta_extemporanea', :motivo, CAST(:propuestos AS jsonb),
                fn_usuario_actual())"""),
        {"id": correccion_id, "r": rancho_id, "motivo": datos.motivo,
         "propuestos": json.dumps(datos.model_dump(mode="json", exclude={"motivo"}))})

    # 2) Evidencia: cuelga de la corrección, no del parto (CHECK foto_un_solo_dueno).
    insertar_fotos(conn, rancho_id, datos.fotos, correccion_id=correccion_id)

    # 3) Aprobación. El trigger pone resuelta_por / resuelta_en y valida autoridad y foto.
    conn.execute(text("""
        UPDATE correccion SET estado = 'aprobada',
               comentario_resolucion = 'Alta extemporánea aprobada por la Asociación'
         WHERE id = :id"""), {"id": correccion_id})

    # 4–6) Aplicar: parto con la corrección activa y cierre de la corrección.
    conn.execute(text("SELECT fn_iniciar_correccion(:id)"), {"id": correccion_id})
    parto_id = insertar_parto_y_crias(conn, rancho_id, datos, madre)
    conn.execute(text("SELECT fn_finalizar_correccion(:c, :p)"),
                 {"c": correccion_id, "p": parto_id})

    # Revisa ahora (no en el COMMIT) que crías, foto y fichas cuadren: OV003, OV004, OV005.
    conn.execute(text("SET CONSTRAINTS ALL IMMEDIATE"))

    corr = conn.execute(text("""
        SELECT motivo, resuelta_por, aplicada_en FROM correccion WHERE id = :id"""),
        {"id": correccion_id}).mappings().one()
    return detalle_parto(conn, parto_id) | {
        "correccion_id": correccion_id,
        "motivo": corr["motivo"],
        "aprobada_por": corr["resuelta_por"],
        "aplicada_en": corr["aplicada_en"],
    }


# =====================================================================================
# HU-28 · Corrección auditada de partos bloqueados (RF-07, RN-05, RN-06, CA-07.1/2/4)
# =====================================================================================
#
#   POST /partos/{parto_id}/correcciones      solicita: motivo + cambios + metadatos de foto
#   GET  /correcciones/{correccion_id}        estado, antes/propuesto/después y fotos
#   POST /correcciones/{correccion_id}/aplicar   aprueba y aplica en UNA transacción
#   POST /correcciones/{correccion_id}/rechazar  la cierra sin tocar el parto
#   Todo solo para admin o técnico de la Asociación del rancho (CA-07.4).
#
# Son dos pasos porque, a diferencia del alta extemporánea, aquí se modifica un registro
# bloqueado: la foto debe estar realmente 'subida' (bytes verificados por SHA-256, HU-05)
# antes de tocar el parto. Entre ambos pasos el panel sube la foto con /fotos/firma
# (entidad = "correccion") y /fotos/{id}/confirmar.
#
# Al aplicar (docs/03 §6): 'aprobada' → fn_iniciar_correccion → UPDATE/INSERT de parto,
# parto_cria y animal → fn_finalizar_correccion (parto 'corregido', datos_despues,
# corrección 'aplicada' e inmutable). Las crías que salen del parto se anulan con
# eliminado_en (parto_cria y su ficha), nunca se borran (CA-07.1, RN-06). La bitácora
# guarda cada fila con el correccion_id (RF-19, HU-31).

# Misma instantánea que guardan fn_correccion_flujo (datos_antes) y fn_finalizar_correccion.
INSTANTANEA_SQL = """
SELECT jsonb_build_object(
         'parto', to_jsonb(p),
         'crias', COALESCE((SELECT jsonb_agg(to_jsonb(pc) ORDER BY pc.orden)
                              FROM parto_cria pc
                             WHERE pc.parto_id = p.id AND pc.eliminado_en IS NULL), '[]'))
  FROM parto p WHERE p.id = :p
"""

CORRECCION_SQL = """
SELECT id, rancho_id, parto_id, tipo, estado, motivo, datos_antes, datos_propuestos,
       datos_despues, solicitada_por, solicitada_en, resuelta_por, resuelta_en,
       comentario_resolucion, aplicada_en
  FROM correccion
 WHERE id = :id AND eliminado_en IS NULL
"""


def _conflicto(codigo: str, detalle: str, **extra) -> JSONResponse:
    """409 con el formato de los OVxxx. Se usa antes de escribir cualquier cosa."""
    return JSONResponse(status_code=409, content={"codigo": codigo, "detalle": detalle, **extra})


def _invalido(detalle: str) -> HTTPException:
    """422 con texto, igual que validar_madre_y_semental (HU-24)."""
    return HTTPException(422, detalle)


def _parto_bloqueado(conn, parto_id: UUID) -> dict:
    """Parto con candado de fila: serializa solicitudes y aplicaciones sobre el mismo parto.
    Con RLS, un parto de otro rancho no aparece → 404."""
    parto = conn.execute(text("""
        SELECT id, rancho_id, madre_id, fecha_parto, estado
          FROM parto WHERE id = :id AND eliminado_en IS NULL
           FOR UPDATE"""), {"id": parto_id}).mappings().first()
    if parto is None:
        raise HTTPException(404, "Parto no encontrado")
    return dict(parto)


def _crias_actuales(conn, parto_id: UUID) -> list[dict]:
    return [dict(c) for c in conn.execute(text("""
        SELECT id, orden, sexo, nacio_vivo, peso_nacimiento_kg, cria_id, observaciones
          FROM parto_cria
         WHERE parto_id = :p AND eliminado_en IS NULL
         ORDER BY orden"""), {"p": parto_id}).mappings()]


def _crias_finales(actuales: list[dict], cambios: CambiosParto) -> list[dict]:
    """Lista de crías como deben quedar. Sin 'crias' en la propuesta, quedan las actuales."""
    if cambios.crias is None:
        return [{"orden": a["orden"], "sexo": a["sexo"], "nacio_vivo": a["nacio_vivo"],
                 "peso_nacimiento_kg": a["peso_nacimiento_kg"], "observaciones": a["observaciones"],
                 "id": None, "folio": None, "color": None} for a in actuales]
    return [c.model_dump() for c in cambios.crias]


def _peso(v):
    return None if v is None else round(float(v), 2)


def _validar_cambios(conn, parto: dict, actuales: list[dict], cambios: CambiosParto) -> None:
    """Revisa la propuesta contra el parto actual. 422 con mensaje claro; no escribe nada."""
    por_orden = {a["orden"]: a for a in actuales}
    fecha = cambios.fecha_parto or parto["fecha_parto"]
    madre_id = cambios.madre_id or parto["madre_id"]
    cambia_fecha = fecha != parto["fecha_parto"]
    cambia_madre = madre_id != parto["madre_id"]

    cambian_crias = False
    if cambios.crias is not None:
        for c in cambios.crias:
            if c.orden is not None and c.orden not in por_orden:
                raise _invalido(f"La cría {c.orden} no está en este parto")
        mantenidas = {c.orden for c in cambios.crias if c.orden is not None}
        cambian_crias = (mantenidas != set(por_orden)
                         or any(c.orden is None for c in cambios.crias)
                         or any((c.sexo, c.nacio_vivo, _peso(c.peso_nacimiento_kg), c.observaciones)
                                != (por_orden[c.orden]["sexo"], por_orden[c.orden]["nacio_vivo"],
                                    _peso(por_orden[c.orden]["peso_nacimiento_kg"]),
                                    por_orden[c.orden]["observaciones"])
                                for c in cambios.crias if c.orden is not None))
    if not (cambia_fecha or cambia_madre or cambian_crias):
        raise _invalido("La corrección no cambia ningún dato del parto")

    if cambia_madre:
        madre = conn.execute(text("""
            SELECT sexo, es_externo, fecha_nacimiento FROM animal
             WHERE id = :id AND rancho_id = :r AND eliminado_en IS NULL"""),
            {"id": madre_id, "r": parto["rancho_id"]}).mappings().first()
        if madre is None or madre["es_externo"]:
            raise _invalido("La madre no existe en este rancho")
        if madre["sexo"] != "H":
            raise _invalido("La madre debe ser una hembra")
    if cambia_madre or cambia_fecha:
        nacida = conn.execute(text("SELECT fecha_nacimiento FROM animal WHERE id = :id"),
                              {"id": madre_id}).scalar()
        if nacida is not None and nacida >= fecha:
            raise _invalido("La madre debe haber nacido antes de la fecha del parto")
        # El trigger del intervalo solo corre al INSERTAR un parto; al corregir se revisa aquí.
        intervalo = conn.execute(text("""
            SELECT COALESCE((SELECT intervalo_min_partos FROM parametros_rancho
                              WHERE rancho_id = :r), 120)"""), {"r": parto["rancho_id"]}).scalar()
        choca = conn.execute(text("""
            SELECT EXISTS (SELECT 1 FROM parto
                            WHERE madre_id = :m AND id <> :p AND eliminado_en IS NULL
                              AND estado <> 'anulado' AND abs(fecha_parto - CAST(:f AS date)) < :i)"""),
            {"m": madre_id, "p": parto["id"], "f": fecha, "i": intervalo}).scalar()
        if choca:
            raise _invalido(f"La madre ya tiene otro parto a menos de {intervalo} días "
                                     "de esa fecha")


def _salida_correccion(conn, correccion: dict) -> dict:
    fotos = conn.execute(text("""
        SELECT id, mime, estado_subida FROM foto_evidencia
         WHERE correccion_id = :c AND eliminado_en IS NULL
         ORDER BY creado_en"""), {"c": correccion["id"]}).mappings().all()
    return dict(correccion) | {"fotos": [dict(f) for f in fotos]}


def _correccion(conn, correccion_id: UUID, *, bloquear: bool = False) -> dict:
    sql = CORRECCION_SQL + (" FOR UPDATE" if bloquear else "")
    fila = conn.execute(text(sql), {"id": correccion_id}).mappings().first()
    if fila is None or fila["tipo"] != "correccion_datos":
        # Las altas extemporáneas (HU-29) se aplican al crearse; aquí no existen.
        raise HTTPException(404, "Corrección no encontrada")
    validar_autoridad(conn, fila["rancho_id"])     # 404 otro rancho · 403 productor/encargado
    return dict(fila)


@router.post("/partos/{parto_id}/correcciones", response_model=CorreccionSalida,
             status_code=status.HTTP_201_CREATED,
             responses={409: {"description": "CORRECCION_EN_CURSO (trae correccion_id) o "
                                             "PARTO_ANULADO"}},
             summary="Solicitar la corrección de un parto bloqueado (solo Asociación/Técnico)")
def solicitar_correccion(parto_id: UUID, datos: CorreccionCrear, conn: DbUsuario):
    parto = _parto_bloqueado(conn, parto_id)
    validar_autoridad(conn, parto["rancho_id"])     # 404 otro rancho · 403 productor (CA-07.4)
    if parto["estado"] == "anulado":
        return _conflicto("PARTO_ANULADO", "El parto está anulado; no se puede corregir")
    abierta = conn.execute(text("""
        SELECT id FROM correccion
         WHERE parto_id = :p AND estado IN ('solicitada', 'aprobada') AND eliminado_en IS NULL
         LIMIT 1"""), {"p": parto_id}).scalar()
    if abierta is not None:
        return _conflicto("CORRECCION_EN_CURSO",
                          "Este parto ya tiene una corrección pendiente; aplícala o recházala primero",
                          correccion_id=str(abierta))
    _validar_cambios(conn, parto, _crias_actuales(conn, parto_id), datos)

    correccion_id = uuid4()
    # El trigger congela datos_antes (parto + crías) al insertar (RN-06).
    conn.execute(text("""
        INSERT INTO correccion (id, rancho_id, tipo, parto_id, motivo, datos_propuestos,
                                solicitada_por)
        VALUES (:id, :r, 'correccion_datos', :p, :motivo, CAST(:propuestos AS jsonb),
                fn_usuario_actual())"""),
        {"id": correccion_id, "r": parto["rancho_id"], "p": parto_id, "motivo": datos.motivo,
         "propuestos": json.dumps(datos.model_dump(mode="json", exclude={"motivo", "fotos"},
                                                   exclude_unset=True))})
    insertar_fotos(conn, parto["rancho_id"], datos.fotos, correccion_id=correccion_id)
    return _salida_correccion(conn, _correccion(conn, correccion_id))


@router.get("/correcciones/{correccion_id}", response_model=CorreccionSalida,
            summary="Consultar una corrección de parto (solo Asociación/Técnico)")
def obtener_correccion(correccion_id: UUID, conn: DbUsuario):
    return _salida_correccion(conn, _correccion(conn, correccion_id))


def _anular_ficha(conn, animal_id: UUID, nota: str) -> None:
    conn.execute(text("""
        UPDATE animal SET eliminado_en = now(), motivo_eliminacion = :nota
         WHERE id = :id AND eliminado_en IS NULL"""), {"id": animal_id, "nota": nota})


def _aplicar_cambios(conn, correccion_id: UUID, parto: dict, actuales: list[dict],
                     cambios: CambiosParto) -> list[int]:
    """UPDATE/INSERT del parto ya autorizados por fn_iniciar_correccion. Devuelve los órdenes anulados."""
    parto_id, rancho_id = parto["id"], parto["rancho_id"]
    fecha = cambios.fecha_parto or parto["fecha_parto"]
    madre_id = cambios.madre_id or parto["madre_id"]
    madre = conn.execute(text("SELECT folio, raza_id FROM animal WHERE id = :id"),
                         {"id": madre_id}).mappings().one()
    finales = _crias_finales(actuales, cambios)
    tipo = TIPOS_PARTO[len(finales)]
    por_orden = {a["orden"]: a for a in actuales}
    mantenidas = {c["orden"] for c in finales if c["orden"] is not None}
    nota = f"Anulada por la corrección {correccion_id}"

    # 1) Crías que salen del parto: renglón y ficha anulados, nunca borrados (CA-07.1).
    anuladas = [a for a in actuales if a["orden"] not in mantenidas]
    for a in anuladas:
        conn.execute(text("""
            UPDATE parto_cria SET eliminado_en = now(), motivo_eliminacion = :nota
             WHERE id = :id"""), {"id": a["id"], "nota": nota})
        if a["cria_id"]:
            _anular_ficha(conn, a["cria_id"], nota)

    # 2) Parto. Si cambia la madre, el empadre ligado era de la otra hembra: se desliga.
    conn.execute(text("""
        UPDATE parto SET madre_id = :madre, fecha_parto = :fecha,
               crias_nacidas = :nacidas, crias_vivas = :vivas,
               evento_reproductivo_id = CASE WHEN madre_id = :madre
                                             THEN evento_reproductivo_id END
         WHERE id = :id"""),
        {"id": parto_id, "madre": madre_id, "fecha": fecha, "nacidas": len(finales),
         "vivas": sum(1 for c in finales if c["nacio_vivo"])})

    # Semental y método de concepción de las fichas nuevas: los de las crías ya registradas.
    origen = conn.execute(text("""
        SELECT padre_id, metodo_concepcion FROM animal
         WHERE parto_origen_id = :p ORDER BY creado_en LIMIT 1"""),
        {"p": parto_id}).mappings().first() or {"padre_id": None, "metodo_concepcion": None}
    libres = [o for o in range(1, 6) if o not in mantenidas]

    # 3) Crías como deben quedar.
    for c in finales:
        actual = por_orden.get(c["orden"]) if c["orden"] is not None else None
        orden = c["orden"] if actual else libres.pop(0)
        cria_id = actual["cria_id"] if actual else None

        if c["nacio_vivo"] and cria_id is None:              # nueva, o registrada como muerta
            cria_id = c["id"] or uuid4()
            conn.execute(text("""
                INSERT INTO animal (id, rancho_id, folio, sexo, raza_id, color,
                                    fecha_nacimiento, motivo_ingreso, fecha_ingreso,
                                    madre_id, padre_id, parto_origen_id,
                                    tipo_parto_nacimiento, metodo_concepcion, categoria)
                VALUES (:id, :r, :folio, :sexo, :raza, :color, :fecha, 'nacimiento', :fecha,
                        :madre, :padre, :parto, :tipo, :metodo, 'cria_lactante')"""),
                {"id": cria_id, "r": rancho_id,
                 "folio": c["folio"] or f"{madre['folio']}-{fecha:%y%m%d}-{orden}",
                 "sexo": c["sexo"], "raza": madre["raza_id"], "color": c["color"], "fecha": fecha,
                 "madre": madre_id, "padre": origen["padre_id"], "parto": parto_id, "tipo": tipo,
                 "metodo": origen["metodo_concepcion"]})
        elif not c["nacio_vivo"] and cria_id is not None:    # se registró viva, nació muerta
            _anular_ficha(conn, cria_id, nota)
            cria_id = None
        elif cria_id is not None:                            # ficha existente: datos de nacimiento
            conn.execute(text("""
                UPDATE animal SET sexo = :sexo, fecha_nacimiento = :fecha, madre_id = :madre,
                                  tipo_parto_nacimiento = :tipo
                 WHERE id = :id"""),
                {"id": cria_id, "sexo": c["sexo"], "fecha": fecha, "madre": madre_id, "tipo": tipo})

        valores = {"sexo": c["sexo"], "vivo": c["nacio_vivo"], "peso": c["peso_nacimiento_kg"],
                   "obs": c["observaciones"], "cria": cria_id}
        if actual:
            conn.execute(text("""
                UPDATE parto_cria SET sexo = :sexo, nacio_vivo = :vivo, peso_nacimiento_kg = :peso,
                                      observaciones = :obs, cria_id = :cria
                 WHERE id = :id"""), valores | {"id": actual["id"]})
        else:
            conn.execute(text("""
                INSERT INTO parto_cria (rancho_id, parto_id, orden, sexo, peso_nacimiento_kg,
                                        nacio_vivo, cria_id, observaciones)
                VALUES (:r, :parto, :orden, :sexo, :peso, :vivo, :cria, :obs)"""),
                valores | {"r": rancho_id, "parto": parto_id, "orden": orden})
    return [a["orden"] for a in anuladas]


@router.post("/correcciones/{correccion_id}/aplicar", response_model=PartoCorregidoSalida,
             responses={409: {"description": "CORRECCION_CERRADA, FOTO_PENDIENTE o PARTO_CAMBIO"}},
             summary="Aprobar y aplicar una corrección de parto (solo Asociación/Técnico)")
def aplicar_correccion(correccion_id: UUID, conn: DbUsuario, datos: AplicarEntrada | None = None):
    corr = _correccion(conn, correccion_id, bloquear=True)
    if corr["estado"] != "solicitada":
        return _conflicto("CORRECCION_CERRADA", f"La corrección ya está {corr['estado']}")
    fotos = conn.execute(text("""
        SELECT estado_subida FROM foto_evidencia
         WHERE correccion_id = :c AND eliminado_en IS NULL"""), {"c": correccion_id}).scalars().all()
    if not fotos or any(f != "subida" for f in fotos):             # CA-07.2 / RN-05
        return _conflicto("FOTO_PENDIENTE",
                          "Sube y confirma todas las fotos de evidencia antes de aplicar la corrección")

    parto = _parto_bloqueado(conn, corr["parto_id"])
    igual = conn.execute(text(f"SELECT ({INSTANTANEA_SQL}) = datos_antes FROM correccion WHERE id = :c"),
                         {"p": parto["id"], "c": correccion_id}).scalar()
    if not igual:
        return _conflicto("PARTO_CAMBIO", "El parto cambió desde que se solicitó la corrección; "
                                          "recházala y solicita una nueva")
    actuales = _crias_actuales(conn, parto["id"])
    cambios = CambiosParto.model_validate(corr["datos_propuestos"])
    _validar_cambios(conn, parto, actuales, cambios)

    # Aprobación: el trigger pone resuelta_por / resuelta_en y valida autoridad (OV010) y foto (OV004).
    conn.execute(text("""
        UPDATE correccion SET estado = 'aprobada', comentario_resolucion = :com WHERE id = :id"""),
        {"id": correccion_id,
         "com": (datos.comentario if datos else None) or "Corrección aprobada por la Asociación"})
    conn.execute(text("SELECT fn_iniciar_correccion(:id)"), {"id": correccion_id})
    anuladas = _aplicar_cambios(conn, correccion_id, parto, actuales, cambios)
    conn.execute(text("SELECT fn_finalizar_correccion(:id)"), {"id": correccion_id})

    # Revisa ahora (no en el COMMIT) que crías, foto y fichas cuadren: OV003, OV004, OV005.
    conn.execute(text("SET CONSTRAINTS ALL IMMEDIATE"))

    final = conn.execute(text("SELECT motivo, resuelta_por, aplicada_en FROM correccion WHERE id = :id"),
                         {"id": correccion_id}).mappings().one()
    return detalle_parto(conn, parto["id"]) | {
        "correccion_id": correccion_id, "motivo": final["motivo"],
        "aprobada_por": final["resuelta_por"], "aplicada_en": final["aplicada_en"],
        "crias_anuladas": anuladas,
    }


@router.post("/correcciones/{correccion_id}/rechazar", response_model=CorreccionSalida,
             responses={409: {"description": "CORRECCION_CERRADA"}},
             summary="Rechazar una corrección de parto sin tocar el parto (solo Asociación/Técnico)")
def rechazar_correccion(correccion_id: UUID, datos: RechazarEntrada, conn: DbUsuario):
    corr = _correccion(conn, correccion_id, bloquear=True)
    if corr["estado"] != "solicitada":
        return _conflicto("CORRECCION_CERRADA", f"La corrección ya está {corr['estado']}")
    conn.execute(text("""
        UPDATE correccion SET estado = 'rechazada', comentario_resolucion = :com WHERE id = :id"""),
        {"id": correccion_id, "com": datos.comentario})
    return _salida_correccion(conn, _correccion(conn, correccion_id))
