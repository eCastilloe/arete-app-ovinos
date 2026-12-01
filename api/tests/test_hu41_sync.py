"""HU-41 · Sincronización idempotente (push/pull). Las pruebas @bd necesitan la rama dev de Neon (.env)."""
import hashlib
import os
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from types import SimpleNamespace

import pytest
from pydantic import ValidationError
from sqlalchemy import text
from sqlalchemy.exc import DBAPIError

from app.db import engine
from app.main import app
from app.routers import sync as sync_router
from app.schemas.animal import hoy_jalisco
from app.schemas.sync import Operacion, PushEntrada
from tests.utilidades import (
    bd, client, como, crear_animal, crear_encargado_directo, crear_rancho_con_productor,
    encabezados, sufijo,
)

AYER = hoy_jalisco() - timedelta(days=1)
RANCHO = "00000000-0000-4000-8000-000000000001"
VIVA_H = {"sexo": "H", "nacio_vivo": True, "peso_nacimiento_kg": 3.4}
MUERTA = {"sexo": "H", "nacio_vivo": False, "peso_nacimiento_kg": 2.1}


def ahora() -> str:
    return datetime.now(timezone.utc).isoformat()


def op(rancho_id, entidad, payload=None, tipo="crear", **extra):
    return {"op_id": str(uuid.uuid4()), "rancho_id": str(rancho_id), "entidad": entidad,
            "entidad_id": str(uuid.uuid4()), "tipo": tipo, "capturado_en": ahora(),
            "payload": payload or {}} | extra


def foto():
    return {"sha256": hashlib.sha256(os.urandom(32)).hexdigest(),
            "mime": "image/jpeg", "tamano_bytes": 245_000}


def parto(madre_id, fecha=None, crias=None):
    return {"madre_id": str(madre_id), "fecha_parto": str(fecha or hoy_jalisco()),
            "metodo_concepcion": "MN", "crias": crias or [VIVA_H], "fotos": [foto()]}


def pesaje(animal_id, **c):
    return {"animal_id": str(animal_id), "fecha": str(AYER), "tipo": "control", "peso_kg": 31.5} | c


# ---------- Validaciones del esquema (no usan BD; corren en CI) ----------

def test_actualizar_sin_version_base_se_rechaza():
    with pytest.raises(ValidationError, match="version_base"):
        Operacion(**op(RANCHO, "animal", {"nombre": "Lucera"}, tipo="actualizar"))
    assert Operacion(**op(RANCHO, "animal", {"nombre": "Lucera"}, tipo="actualizar",
                          version_base=3)).version_base == 3


def test_capturado_en_sin_zona_horaria_se_rechaza():
    with pytest.raises(ValidationError):
        Operacion(**op(RANCHO, "pesaje", capturado_en="2026-11-20T10:30:00"))


@pytest.mark.parametrize("n", [0, 101])
def test_lote_vacio_o_de_mas_de_100_se_rechaza(n):
    with pytest.raises(ValidationError):
        PushEntrada(dispositivo_id=uuid.uuid4(), operaciones=[op(RANCHO, "pesaje") for _ in range(n)])


def test_lote_de_100_se_acepta():
    assert len(PushEntrada(dispositivo_id=uuid.uuid4(),
                           operaciones=[op(RANCHO, "pesaje") for _ in range(100)]).operaciones) == 100


def test_entidad_desconocida_se_rechaza():
    with pytest.raises(ValidationError):
        Operacion(**op(RANCHO, "corral"))


def test_rutas_registradas():
    # Con FastAPI ≥ 0.16x, app.routes envuelve cada router incluido y ruta_existe no ve sus
    # rutas; el esquema OpenAPI sí las lista (y de paso confirma que salen en /docs).
    rutas = app.openapi()["paths"]
    assert "post" in rutas["/sync/push"] and "get" in rutas["/sync/pull"]


def test_sin_token_da_401():
    cuerpo = {"dispositivo_id": str(uuid.uuid4()), "operaciones": [op(RANCHO, "pesaje")]}
    assert client.post("/sync/push", json=cuerpo).status_code == 401
    assert client.get("/sync/pull", params={"rancho_id": RANCHO}).status_code == 401


# ---------- Contra la BD ----------

@pytest.fixture()
def r():
    x = crear_rancho_con_productor()
    x["h"] = encabezados(x["email"])
    x["disp"] = str(uuid.uuid4())
    return x


def push(r, *ops, headers=None, dispositivo=None):
    return client.post("/sync/push", headers=headers or r["h"],
                       json={"dispositivo_id": dispositivo or r["disp"], "modelo": "Moto G",
                             "version_app": "0.1.0", "operaciones": list(ops)})


def resultados(resp):
    assert resp.status_code == 200, resp.text
    return resp.json()["resultados"]


def pull(r, desde=0, rancho=None, headers=None):
    return client.get("/sync/pull", headers=headers or r["h"],
                      params={"rancho_id": rancho or r["rancho_id"], "desde": desde,
                              "dispositivo_id": r["disp"]})


def contar(r, sql, **params):
    with como(r["productor_id"]) as conn:
        return conn.execute(text(sql), params).scalar_one()


def operacion_guardada(r, op_id):
    with como(r["productor_id"]) as conn:
        return conn.execute(text("SELECT estado, resultado FROM operacion_sync WHERE id = :id"),
                            {"id": op_id}).mappings().first()


def madre(r):
    return crear_animal(r["productor_id"], r["rancho_id"], fecha_nacimiento="2022-03-10")


@bd
def test_reenviar_el_mismo_lote_no_duplica(r):  # CA-14.3
    o = op(r["rancho_id"], "pesaje", pesaje(crear_animal(r["productor_id"], r["rancho_id"])))
    [primero] = resultados(push(r, o))
    assert primero["estado"] == "aplicada" and primero["repetida"] is False
    assert primero["version"] == 1

    [segundo] = resultados(push(r, o))
    assert segundo["estado"] == "aplicada" and segundo["repetida"] is True
    assert segundo["version"] == 1

    assert contar(r, "SELECT count(*) FROM pesaje WHERE id = :id", id=o["entidad_id"]) == 1
    assert contar(r, "SELECT count(*) FROM operacion_sync WHERE id = :id", id=o["op_id"]) == 1


def push_directo(r, datos):
    """Push con su propia conexión, como una petición aparte (COMMIT al terminar)."""
    with como(r["productor_id"]) as conn:
        return sync_router.push(datos, conn)["resultados"][0]


def esperar_bloqueo(segunda, segundos=30):
    """Espera a que otra sesión quede esperando un candado (la segunda petición ya leyó
    operacion_sync y choca con el registro sin COMMIT de la primera)."""
    limite = time.monotonic() + segundos
    with engine.connect() as conn:
        while time.monotonic() < limite:
            assert not segunda.done(), segunda.result()
            consulta = conn.execute(text("""
                SELECT query FROM pg_stat_activity
                 WHERE wait_event_type = 'Lock' AND usename = current_user
                   AND pid <> pg_backend_pid()""")).scalar()
            if consulta:
                return consulta
            time.sleep(0.2)
    pytest.fail("La segunda petición nunca quedó esperando el candado")


@bd
def test_reintento_simultaneo_responde_lo_que_guardo_la_primera(r):
    # Render tarda en despertar, la app corta a los 60 s y reenvía el lote mientras la
    # primera petición sigue corriendo: la segunda no debe responder DUPLICADO.
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    assert push(r, op(r["rancho_id"], "pesaje", pesaje(animal))).status_code == 200  # registra el celular
    o = op(r["rancho_id"], "pesaje", pesaje(animal, peso_kg=33.0))
    datos = PushEntrada(dispositivo_id=r["disp"], operaciones=[o])

    with ThreadPoolExecutor(1) as hilo:
        with como(r["productor_id"]) as primera:         # COMMIT al salir del with
            res1 = sync_router._procesar(primera, datos.operaciones[0], datos.dispositivo_id)
            segunda = hilo.submit(push_directo, r, datos)
            esperar_bloqueo(segunda)
        res2 = segunda.result(timeout=30)

    assert (res1.estado, res1.repetida) == ("aplicada", False)
    assert (res2.estado, res2.codigo, res2.repetida) == ("aplicada", None, True)
    assert res2.version == res1.version
    assert contar(r, "SELECT count(*) FROM pesaje WHERE id = :id", id=o["entidad_id"]) == 1
    assert operacion_guardada(r, o["op_id"])["estado"] == "aplicada"


@bd
def test_error_bd_no_se_guarda_y_se_puede_reintentar(r, monkeypatch):
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    o = op(r["rancho_id"], "pesaje", pesaje(animal))

    def deadlock(conn, op):
        raise DBAPIError("INSERT …", {}, SimpleNamespace(sqlstate="40P01", pgcode="40P01"))

    with monkeypatch.context() as m:
        m.setattr(sync_router, "_aplicar", deadlock)
        [res] = resultados(push(r, o))
    assert (res["estado"], res["codigo"]) == ("rechazada", "ERROR_BD")
    assert operacion_guardada(r, o["op_id"]) is None

    [reintento] = resultados(push(r, o))                 # mismo op_id
    assert (reintento["estado"], reintento["repetida"]) == ("aplicada", False)


@bd
def test_parto_agregado_en_una_sola_operacion(r):
    o = op(r["rancho_id"], "parto", parto(madre(r), crias=[VIVA_H, MUERTA]))
    [res] = resultados(push(r, o))
    assert res["estado"] == "aplicada", res
    p = o["entidad_id"]
    assert contar(r, "SELECT count(*) FROM parto WHERE id = :p", p=p) == 1
    assert contar(r, "SELECT count(*) FROM parto_cria WHERE parto_id = :p", p=p) == 2
    assert contar(r, "SELECT count(*) FROM animal WHERE parto_origen_id = :p", p=p) == 1
    assert contar(r, "SELECT count(*) FROM foto_evidencia WHERE parto_id = :p", p=p) == 1


@bd
def test_dos_partos_en_el_mismo_lote(r):  # regresión: SET CONSTRAINTS ALL DEFERRED por operación
    res = resultados(push(r, op(r["rancho_id"], "parto", parto(madre(r))),
                          op(r["rancho_id"], "parto", parto(madre(r)))))
    assert [x["estado"] for x in res] == ["aplicada", "aplicada"], res


@bd
def test_parto_de_mes_cerrado_fuera_de_gracia_se_rechaza_con_ov002(r):  # CA-14.4
    mes_cerrado = hoy_jalisco().replace(day=1) - timedelta(days=40)
    o = op(r["rancho_id"], "parto", parto(madre(r), fecha=mes_cerrado))
    [res] = resultados(push(r, o))
    assert (res["estado"], res["codigo"]) == ("rechazada", "OV002"), res
    assert contar(r, "SELECT count(*) FROM parto WHERE id = :p", p=o["entidad_id"]) == 0
    assert operacion_guardada(r, o["op_id"])["estado"] == "rechazada"


@bd
def test_lote_mixto_se_aplica_operacion_por_operacion(r):
    a1 = crear_animal(r["productor_id"], r["rancho_id"])
    a2 = crear_animal(r["productor_id"], r["rancho_id"])
    res = resultados(push(r, op(r["rancho_id"], "pesaje", pesaje(a1)),
                          op(r["rancho_id"], "pesaje", pesaje(a1, peso_kg=0)),
                          op(r["rancho_id"], "pesaje", pesaje(a2))))
    assert [x["estado"] for x in res] == ["aplicada", "rechazada", "aplicada"]
    assert res[1]["codigo"] == "DATOS_INVALIDOS" and "peso_kg" in res[1]["detalle"]


@bd
def test_edicion_con_version_vieja_es_conflicto(r):  # D-05: control optimista
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    with como(r["productor_id"]) as conn:  # otra persona la editó en línea: versión 2
        conn.execute(text("UPDATE animal SET nombre = 'Servidor' WHERE id = :a"), {"a": animal})
    o = op(r["rancho_id"], "animal", {"nombre": "Celular"}, tipo="actualizar", version_base=1)
    o["entidad_id"] = animal
    [res] = resultados(push(r, o))
    assert (res["estado"], res["codigo"], res["version"]) == ("conflicto", "CONFLICTO_VERSION", 2)
    with como(r["productor_id"]) as conn:
        assert conn.execute(text("SELECT nombre FROM animal WHERE id = :a"),
                            {"a": animal}).scalar_one() == "Servidor"


@bd
def test_edicion_con_version_vigente_se_aplica(r):
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    o = op(r["rancho_id"], "animal", {"nombre": "Celular"}, tipo="actualizar", version_base=1)
    o["entidad_id"] = animal
    [res] = resultados(push(r, o))
    assert (res["estado"], res["version"]) == ("aplicada", 2), res


@bd
def test_parto_no_se_actualiza_por_sync(r):
    [res] = resultados(push(r, op(r["rancho_id"], "parto", {"observaciones": "x"},
                                  tipo="actualizar", version_base=1)))
    assert (res["estado"], res["codigo"]) == ("rechazada", "OV001")


@bd
def test_eliminar_no_esta_permitido(r):
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    o = op(r["rancho_id"], "animal", tipo="eliminar")
    o["entidad_id"] = animal
    [res] = resultados(push(r, o))
    assert (res["estado"], res["codigo"]) == ("rechazada", "OPERACION_NO_PERMITIDA")


@bd
def test_entidad_no_soportada_no_se_guarda(r):
    o = op(r["rancho_id"], "baja", {"motivo": "muerte"})
    [res] = resultados(push(r, o))
    assert (res["estado"], res["codigo"]) == ("rechazada", "ENTIDAD_NO_SOPORTADA")
    assert operacion_guardada(r, o["op_id"]) is None    # se puede reintentar con el mismo op_id


@bd
def test_otro_rancho_no_recibe_operaciones_ni_pull(r):  # RN-01
    otro = crear_rancho_con_productor()
    ajeno = crear_animal(otro["productor_id"], otro["rancho_id"])
    o = op(otro["rancho_id"], "pesaje", pesaje(ajeno))
    [res] = resultados(push(r, o))
    assert (res["estado"], res["codigo"], res["detalle"]) == ("rechazada", "SIN_ACCESO", "No encontrado")
    otro["disp"] = r["disp"]
    assert contar(otro, "SELECT count(*) FROM pesaje WHERE id = :id", id=o["entidad_id"]) == 0
    assert operacion_guardada(otro, o["op_id"]) is None
    assert pull(r, rancho=otro["rancho_id"]).status_code == 404


@bd
def test_encargado_sin_captura_no_sincroniza_pesajes(r):
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    _, email = crear_encargado_directo(r["rancho_id"], puede_capturar=False)
    [res] = resultados(push(r, op(r["rancho_id"], "pesaje", pesaje(animal)),
                            headers=encabezados(email), dispositivo=str(uuid.uuid4())))
    assert (res["estado"], res["codigo"]) == ("rechazada", "SIN_PERMISO")


@bd
def test_dispositivo_de_otro_usuario_da_403(r):
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    assert push(r, op(r["rancho_id"], "pesaje", pesaje(animal))).status_code == 200
    _, email = crear_encargado_directo(r["rancho_id"], puede_capturar=True)
    resp = push(r, op(r["rancho_id"], "pesaje", pesaje(animal)), headers=encabezados(email))
    assert resp.status_code == 403
    assert resp.json()["detail"] == "Este dispositivo no está autorizado para sincronizar"


@bd
def test_pull_desde_cero_incluye_eliminadas_logicas(r):
    viva = crear_animal(r["productor_id"], r["rancho_id"])
    borrada = crear_animal(r["productor_id"], r["rancho_id"])
    with como(r["productor_id"]) as conn:
        conn.execute(text("UPDATE animal SET eliminado_en = now() WHERE id = :a"), {"a": borrada})
    resp = pull(r)
    assert resp.status_code == 200, resp.text
    datos = resp.json()
    assert set(datos["tablas"]) == {"parametros_rancho", "corral", "animal", "evento_reproductivo",
                                    "parto", "parto_cria", "foto_evidencia", "pesaje", "destete", "baja"}
    animales = {a["id"]: a for a in datos["tablas"]["animal"]}
    assert {viva, borrada} <= set(animales)
    assert animales[borrada]["eliminado_en"] is not None
    assert datos["hay_mas"] is False and datos["hasta"] > 0


@bd
def test_pull_paginado_de_500(r):
    with como(r["productor_id"]) as conn:
        conn.execute(text("""
            INSERT INTO animal (rancho_id, folio, sexo, categoria, motivo_ingreso)
            SELECT :r, :pref || g, 'H', 'vientre', 'registro_inicial'
              FROM generate_series(1, 505) g"""),
            {"r": r["rancho_id"], "pref": f"P{sufijo()}-"})

    primera = pull(r).json()
    filas1 = [f for filas in primera["tablas"].values() for f in filas]
    assert len(filas1) == 500 and primera["hay_mas"] is True

    segunda = pull(r, desde=primera["hasta"]).json()
    assert segunda["hay_mas"] is False
    ids1 = {a["id"] for a in primera["tablas"]["animal"]}
    ids2 = {a["id"] for a in segunda["tablas"]["animal"]}
    assert not ids1 & ids2 and len(ids1 | ids2) == 505


@bd
def test_pull_incremental_solo_trae_lo_nuevo(r):
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    antes = pull(r).json()["hasta"]
    o = op(r["rancho_id"], "pesaje", pesaje(animal))
    assert resultados(push(r, o))[0]["estado"] == "aplicada"

    nuevo = pull(r, desde=antes).json()
    assert [p["id"] for p in nuevo["tablas"]["pesaje"]] == [o["entidad_id"]]
    assert all(f["seq_sync"] > antes for filas in nuevo["tablas"].values() for f in filas)
    assert animal not in {a["id"] for a in nuevo["tablas"]["animal"]}
