"""HU-41 · API de sincronización idempotente (RF-14, RN-11).

Rutas:
  POST /sync/push   lote de operaciones capturadas sin señal (máx. 100). Cada una se aplica
                    en su propio savepoint y se guarda en operacion_sync con su op_id: si el
                    celular reenvía un op_id ya procesado, se responde lo guardado sin volver a
                    aplicar nada (CA-14.3). Responde 200 aunque haya operaciones rechazadas.
  GET  /sync/pull   filas del rancho con seq_sync > desde (incluye eliminadas lógicas),
                    en páginas de 500.
Las operaciones reutilizan los handlers de animales.py, partos.py y pesajes.py: los permisos,
las reglas de negocio y los triggers (OVxxx) son los mismos que en línea. Un parto llega como
UNA operación agregada (parto + crías + fotos) y se aplica completo o nada.
Contrato para la app Android (HU-42): docs/hu41_sync_api.md.
"""
import json
from typing import get_args
from uuid import UUID

from fastapi import APIRouter, HTTPException, Query
from fastapi.encoders import jsonable_encoder
from pydantic import ValidationError
from pydantic_core.core_schema import ErrorType
from sqlalchemy import text
from sqlalchemy.exc import DBAPIError

from app.deps import DbUsuario, validar_rancho
from app.errores import traducir_bd
from app.routers.animales import crear_animal, editar_animal
from app.routers.partos import BLOQUEADO, registrar_parto
from app.routers.pesajes import confirmar_destete, registrar_pesaje
from app.schemas.animal import AnimalActualizar, AnimalCrear
from app.schemas.parto import PartoCrear
from app.schemas.pesaje import DesteteCrear, PesajeCrear
from app.schemas.sync import Operacion, PullSalida, PushEntrada, PushSalida, ResultadoOperacion

router = APIRouter(prefix="/sync", tags=["Sincronización"])

TABLA = {"animal": "animal", "parto": "parto", "pesaje": "pesaje", "destete": "destete"}
# Sus APIs (HU-21 bajas, HU-37 eventos reproductivos) aún no están en main.
NO_SOPORTADAS = {"baja", "evento_reproductivo"}

TABLAS_PULL = ("parametros_rancho", "corral", "animal", "evento_reproductivo", "parto",
               "parto_cria", "foto_evidencia", "pesaje", "destete", "baja")
TAMANO_PAGINA = 500

CODIGO_HTTP = {403: "SIN_PERMISO", 404: "NO_ENCONTRADO", 409: "REGLA_NEGOCIO", 422: "DATOS_INVALIDOS"}

# Errores estándar de Pydantic → español. Los PydanticCustomError de los esquemas ya vienen en español.
_TIPOS_PYDANTIC = set(get_args(ErrorType))
_MENSAJES = {
    "missing": "Falta el campo {campo}",
    "greater_than": "El campo {campo} debe ser mayor a {gt}",
    "greater_than_equal": "El campo {campo} debe ser mayor o igual a {ge}",
    "less_than": "El campo {campo} debe ser menor a {lt}",
    "less_than_equal": "El campo {campo} debe ser menor o igual a {le}",
    "string_too_long": "El campo {campo} es demasiado largo (máximo {max_length} caracteres)",
    "string_too_short": "El campo {campo} no puede quedar vacío",
    "literal_error": "El valor de {campo} no es válido; usa: {expected}",
    "uuid_parsing": "El campo {campo} debe ser un identificador (UUID) válido",
    "date_from_datetime_parsing": "El campo {campo} debe ser una fecha (AAAA-MM-DD)",
    "date_parsing": "El campo {campo} debe ser una fecha (AAAA-MM-DD)",
    "datetime_parsing": "El campo {campo} debe ser una fecha y hora ISO 8601",
    "decimal_max_digits": "El campo {campo} tiene demasiados dígitos",
    "decimal_max_places": "El campo {campo} tiene demasiados decimales",
    "string_pattern_mismatch": "El campo {campo} no tiene el formato esperado",
}


class _Rechazo(Exception):
    """Operación que no se aplica por regla de la sincronización (no viene de un handler)."""

    def __init__(self, codigo: str, detalle: str):
        super().__init__(detalle)
        self.codigo, self.detalle = codigo, detalle


def _mensaje_validacion(exc: ValidationError) -> str:
    error = exc.errors(include_url=False)[0]
    if error["type"] not in _TIPOS_PYDANTIC:            # PydanticCustomError: ya está en español
        return error["msg"]
    campo = ".".join(str(p) for p in error["loc"]) or "enviado"
    plantilla = _MENSAJES.get(error["type"], "El campo {campo} no es válido")
    try:
        return plantilla.format(campo=campo, **(error.get("ctx") or {}))
    except (KeyError, IndexError):
        return f"El campo {campo} no es válido"


def _version(conn, entidad: str, entidad_id: UUID, rancho_id: UUID) -> int | None:
    return conn.execute(
        text(f"SELECT version FROM {TABLA[entidad]} WHERE id = :id AND rancho_id = :r"),
        {"id": entidad_id, "r": rancho_id}).scalar()


def _aplicar(conn, op: Operacion) -> int | None:
    """Aplica una operación con los mismos handlers que la API en línea. Devuelve la versión final."""
    if op.tipo == "eliminar":
        if op.entidad == "parto":
            raise _Rechazo("OV001", BLOQUEADO)
        raise _Rechazo("OPERACION_NO_PERMITIDA", "No se borran registros; usa Dar de baja")

    payload = dict(op.payload)
    if op.tipo == "crear":
        ya = _version(conn, op.entidad, op.entidad_id, op.rancho_id)
        if ya is not None:      # ya existía (p. ej. se subió en línea): idempotente
            return ya
        payload["id"] = str(op.entidad_id)

        if op.entidad == "animal":
            crear_animal(op.rancho_id, AnimalCrear(**payload), conn)
        elif op.entidad == "parto":
            # capturado_en de la operación (hora del celular): con él el trigger decide OV002.
            registrar_parto(op.rancho_id, PartoCrear(**payload | {"capturado_en": op.capturado_en}), conn)
        elif op.entidad == "pesaje":
            registrar_pesaje(op.rancho_id, PesajeCrear(**payload), conn)
        elif op.entidad == "destete":
            confirmar_destete(op.rancho_id, DesteteCrear(**payload), conn)

    else:  # actualizar
        if op.entidad == "parto":
            raise _Rechazo("OV001", BLOQUEADO)
        if op.entidad != "animal":
            raise _Rechazo("OPERACION_NO_PERMITIDA",
                           "Un pesaje o destete guardado no se edita; registra uno nuevo")
        if _version(conn, "animal", op.entidad_id, op.rancho_id) is None:
            raise HTTPException(404, "Animal no encontrado")
        editar_animal(op.entidad_id, AnimalActualizar(**payload | {"version": op.version_base}), conn)

    return _version(conn, op.entidad, op.entidad_id, op.rancho_id)


def _desde_http(conn, op: Operacion, e: HTTPException):
    """(estado, codigo, detalle, version) para un HTTPException de un handler."""
    if op.entidad == "animal" and op.tipo == "actualizar" and e.status_code == 409:
        return ("conflicto", "CONFLICTO_VERSION", e.detail,
                _version(conn, "animal", op.entidad_id, op.rancho_id))
    return "rechazada", CODIGO_HTTP.get(e.status_code, "REGLA_NEGOCIO"), e.detail, None


def _guardada(conn, op_id: UUID) -> ResultadoOperacion | None:
    """Resultado ya guardado en operacion_sync para ese op_id (repetida=True), o None."""
    previa = conn.execute(text("""
        SELECT entidad, entidad_id, estado, resultado FROM operacion_sync WHERE id = :id"""),
        {"id": op_id}).mappings().first()
    if previa is None:
        return None
    resultado = previa["resultado"] or {}
    return ResultadoOperacion(
        op_id=op_id, entidad=previa["entidad"], entidad_id=previa["entidad_id"],
        estado=previa["estado"], codigo=resultado.get("codigo"),
        detalle=resultado.get("detalle"), version=resultado.get("version"), repetida=True)


def _procesar(conn, op: Operacion, dispositivo_id: UUID) -> ResultadoOperacion:
    base = {"op_id": op.op_id, "entidad": op.entidad, "entidad_id": op.entidad_id}

    # 1. Acceso. Sin acceso no se guarda nada (RLS lo impediría) ni se revela el rancho.
    acceso = conn.execute(text("SELECT fn_tiene_acceso(fn_usuario_actual(), :r)"),
                          {"r": op.rancho_id}).scalar()
    if not acceso:
        return ResultadoOperacion(**base, estado="rechazada", codigo="SIN_ACCESO", detalle="No encontrado")

    # 2. Idempotencia (CA-14.3). Se consulta antes de insertar: un choque de PK abortaría
    #    la transacción completa del lote.
    previa = _guardada(conn, op.op_id)
    if previa:
        return previa

    # 3. Sin guardar en operacion_sync: el celular reintenta con el mismo op_id cuando exista la API.
    if op.entidad in NO_SOPORTADAS:
        return ResultadoOperacion(**base, estado="rechazada", codigo="ENTIDAD_NO_SOPORTADA",
                                  detalle="Este tipo de registro aún no se puede sincronizar; "
                                          "se enviará más tarde")

    # 4. Aplicar en un savepoint: si falla, solo se deshace esta operación.
    version = None
    try:
        with conn.begin_nested():
            # registrar_parto deja las restricciones en IMMEDIATE para el resto de la transacción;
            # sin esto, un segundo parto del lote fallaría (OV003) antes de insertar sus crías.
            conn.execute(text("SET CONSTRAINTS ALL DEFERRED"))
            version = _aplicar(conn, op)
            # Las verificaciones diferidas (OV003/4/5) se revisan aquí, dentro del savepoint.
            conn.execute(text("SET CONSTRAINTS ALL IMMEDIATE"))
        estado, codigo, detalle = "aplicada", None, None
    except _Rechazo as e:
        estado, codigo, detalle = "rechazada", e.codigo, e.detalle
    except HTTPException as e:
        estado, codigo, detalle, version = _desde_http(conn, op, e)
    except ValidationError as e:
        estado, codigo, detalle = "rechazada", "DATOS_INVALIDOS", _mensaje_validacion(e)
    except DBAPIError as e:
        estado, (codigo, detalle) = "rechazada", traducir_bd(e)

    # Falla pasajera (deadlock, lock timeout…): no es definitiva, así que no se guarda y el
    # celular puede reintentar con el mismo op_id.
    if codigo == "ERROR_BD":
        return ResultadoOperacion(**base, estado=estado, codigo=codigo, detalle=detalle)

    # 5. Bitácora de la operación: un reintento futuro responde esto mismo.
    resultado = {"codigo": codigo, "detalle": detalle, "version": version}
    guardo = conn.execute(text("""
        INSERT INTO operacion_sync (id, dispositivo_id, usuario_id, rancho_id, entidad, entidad_id,
                                    tipo, version_base, payload, capturado_en, estado, resultado,
                                    aplicada_en)
        VALUES (:id, :disp, fn_usuario_actual(), :r, :entidad, :entidad_id,
                :tipo, :version_base, CAST(:payload AS jsonb), :capturado_en, :estado,
                CAST(:resultado AS jsonb), CASE WHEN :estado = 'aplicada' THEN now() END)
        ON CONFLICT (id) DO NOTHING
        RETURNING id"""),
        {"id": op.op_id, "disp": dispositivo_id, "r": op.rancho_id, "entidad": op.entidad,
         "entidad_id": op.entidad_id, "tipo": op.tipo, "version_base": op.version_base,
         "payload": json.dumps(jsonable_encoder(op.payload)), "capturado_en": op.capturado_en,
         "estado": estado, "resultado": json.dumps(jsonable_encoder(resultado))}).scalar()
    if guardo is None:
        # Otra petición con el mismo op_id (reintento que llegó mientras la primera seguía
        # corriendo) guardó su resultado antes. Este intento seguramente chocó con su registro
        # (DUPLICADO): lo que vale es lo que ella guardó.
        return _guardada(conn, op.op_id)
    return ResultadoOperacion(**base, estado=estado, codigo=codigo, detalle=detalle, version=version)


def _registrar_dispositivo(conn, datos: PushEntrada) -> None:
    disp = conn.execute(text("SELECT usuario_id, revocado FROM dispositivo WHERE id = :id"),
                        {"id": datos.dispositivo_id}).mappings().first()
    if disp is None:
        # ON CONFLICT: dos primeros push simultáneos del mismo celular no chocan con la PK.
        nuevo = conn.execute(text("""
            INSERT INTO dispositivo (id, usuario_id, modelo, version_app)
            VALUES (:id, fn_usuario_actual(), :modelo, :version_app)
            ON CONFLICT (id) DO NOTHING
            RETURNING id"""),
            {"id": datos.dispositivo_id, "modelo": datos.modelo,
             "version_app": datos.version_app}).scalar()
        if nuevo is not None:
            return
        disp = conn.execute(text("SELECT usuario_id, revocado FROM dispositivo WHERE id = :id"),
                            {"id": datos.dispositivo_id}).mappings().first()
    usuario = conn.execute(text("SELECT fn_usuario_actual()")).scalar()
    if disp is None or disp["usuario_id"] != usuario or disp["revocado"]:
        raise HTTPException(403, "Este dispositivo no está autorizado para sincronizar")


@router.post("/push", response_model=PushSalida,
             summary="Subir operaciones capturadas sin señal (idempotente por op_id)")
def push(datos: PushEntrada, conn: DbUsuario):
    """Aplica las operaciones EN ORDEN. Responde 200 con el estado de cada una
    (aplicada, rechazada o conflicto) aunque haya rechazos."""
    _registrar_dispositivo(conn, datos)
    resultados = [_procesar(conn, op, datos.dispositivo_id) for op in datos.operaciones]
    conn.execute(text("""
        UPDATE dispositivo SET ultimo_sync_en = now(), version_app = COALESCE(:v, version_app)
         WHERE id = :id"""),
        {"v": datos.version_app, "id": datos.dispositivo_id})
    return {"resultados": resultados}


@router.get("/pull", response_model=PullSalida,
            summary="Bajar cambios del rancho desde un seq_sync (páginas de 500)")
def pull(conn: DbUsuario, rancho_id: UUID, desde: int = Query(0, ge=0),
         dispositivo_id: UUID | None = None):
    """Filas con seq_sync > desde de las tablas del rancho, incluidas las eliminadas lógicas
    (eliminado_en no nulo) para que el celular también las quite.

    El cliente pide con traslape (desde = último_seq − 200) para no perder filas cuyo seq_sync
    se asignó antes pero se confirmó después, y hace upsert por id aceptando solo versiones
    mayores a la que ya tiene. Si hay_mas es true, vuelve a pedir con desde = hasta.
    """
    validar_rancho(conn, rancho_id)   # lectura: cualquier miembro; 404 si es de otro rancho

    union = " UNION ALL ".join(
        f"SELECT '{t}' AS tabla, t.seq_sync, to_jsonb(t) AS fila FROM {t} t "
        f"WHERE t.rancho_id = :r AND t.seq_sync > :desde" for t in TABLAS_PULL)
    filas = conn.execute(
        text(f"SELECT tabla, seq_sync, fila FROM ({union}) x ORDER BY seq_sync LIMIT :lim"),
        {"r": rancho_id, "desde": desde, "lim": TAMANO_PAGINA + 1}).mappings().all()

    hay_mas = len(filas) > TAMANO_PAGINA
    filas = filas[:TAMANO_PAGINA]
    hasta = filas[-1]["seq_sync"] if filas else desde
    tablas: dict[str, list] = {t: [] for t in TABLAS_PULL}
    for f in filas:
        tablas[f["tabla"]].append(f["fila"])

    if dispositivo_id is not None:
        conn.execute(text("""
            UPDATE dispositivo
               SET ultimo_sync_en = now(),
                   ultimo_seq_recibido = GREATEST(ultimo_seq_recibido, :hasta)
             WHERE id = :id AND usuario_id = fn_usuario_actual()"""),
            {"hasta": hasta, "id": dispositivo_id})

    return {"rancho_id": rancho_id, "desde": desde, "hasta": hasta, "hay_mas": hay_mas,
            "tablas": tablas}
