"""HU-21 · Bajas lógicas. Las pruebas marcadas @bd necesitan la rama dev de Neon (.env)."""
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import timedelta

import pytest
from pydantic import ValidationError
from sqlalchemy import text

from app.db import engine
from app.main import app
from app.schemas.animal import hoy_jalisco
from app.schemas.baja import BajaCrear
from tests.utilidades import (
    bd, client, como, crear_animal, crear_asociacion_con_tecnico, crear_encargado_directo,
    crear_rancho_con_productor, encabezados,
)

AYER = hoy_jalisco() - timedelta(days=1)
ANIMAL = "00000000-0000-4000-8000-000000000001"


def baja(**c):
    return {"tipo": "muerte", "fecha": str(AYER), "causa": "Neumonía"} | c


# ---------- Validaciones del esquema (no usan BD; corren en CI) ----------

def test_muerte_con_fecha_y_causa_es_valida():  # CA-17.1
    b = BajaCrear(**baja())
    assert (b.tipo, b.causa, b.id) == ("muerte", "Neumonía", None)


def test_muerte_acepta_observaciones_en_lugar_de_causa():
    assert BajaCrear(**baja(causa=None, observaciones="Se encontró sin vida en el corral")).causa is None


@pytest.mark.parametrize("causa", [None, "", "   "])
def test_muerte_sin_causa_ni_observacion_se_rechaza(causa):
    with pytest.raises(ValidationError, match="causa de la muerte"):
        BajaCrear(**baja(causa=causa))


def test_venta_y_desecho_no_exigen_causa():
    assert BajaCrear(tipo="venta", fecha=str(AYER)).causa is None
    assert BajaCrear(tipo="desecho", fecha=str(AYER)).causa is None


def test_la_venta_guarda_comprador_precio_y_peso():
    b = BajaCrear(tipo="venta", fecha=str(AYER), comprador=" Don Pepe ", precio_total=2500.50, peso_kg=38.5)
    assert (b.comprador, float(b.precio_total), float(b.peso_kg)) == ("Don Pepe", 2500.5, 38.5)


@pytest.mark.parametrize("tipo", ["muerte", "desecho"])
def test_comprador_y_precio_solo_aplican_a_una_venta(tipo):
    with pytest.raises(ValidationError, match="solo aplican a una venta"):
        BajaCrear(**baja(tipo=tipo, comprador="Don Pepe"))
    with pytest.raises(ValidationError, match="solo aplican a una venta"):
        BajaCrear(**baja(tipo=tipo, precio_total=100))


@pytest.mark.parametrize("campos", [
    {"tipo": "transferencia"},                       # RF-17 no lo pide
    {"tipo": "robo"},
    {"fecha": "2999-01-01"},                         # futuro
    {"peso_kg": 0},
    {"peso_kg": 200.01},
    {"etapa": "viejita"},
    {"fecha": "ayer"},
])
def test_datos_invalidos_se_rechazan(campos):
    with pytest.raises(ValidationError):
        BajaCrear(**baja(**campos))


def test_precio_negativo_se_rechaza():
    with pytest.raises(ValidationError):
        BajaCrear(tipo="venta", fecha=str(AYER), precio_total=-1)


def test_el_id_lo_puede_mandar_la_app_para_trabajar_offline():
    nuevo = uuid.uuid4()
    assert BajaCrear(**baja(id=str(nuevo))).id == nuevo


def test_sin_token_da_401():
    assert client.post(f"/animales/{ANIMAL}/baja", json=baja()).status_code == 401


# ---------- Contra la BD ----------

@pytest.fixture()
def r():
    x = crear_rancho_con_productor()
    x["h"] = encabezados(x["email"])
    return x


def dar_baja(r, animal, headers=None, **c):
    return client.post(f"/animales/{animal}/baja", headers=headers or r["h"], json=baja(**c))


def estado(r, animal):
    with como(r["productor_id"]) as conn:
        return conn.execute(
            text("SELECT situacion, estado_reproductivo, eliminado_en FROM animal WHERE id = :a"),
            {"a": animal}).mappings().one()


def inventario(r, situacion):
    resp = client.get(f"/ranchos/{r['rancho_id']}/animales", headers=r["h"],
                      params={"situacion": situacion})
    assert resp.status_code == 200, resp.text
    return {a["id"] for a in resp.json()["items"]}


@bd
def test_baja_por_muerte_cambia_la_situacion_y_sale_del_inventario(r):  # CA-17.1
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    assert animal in inventario(r, "activo")

    resp = dar_baja(r, animal, etapa="adulto")
    assert resp.status_code == 201, resp.text
    cuerpo = resp.json()
    assert (cuerpo["tipo"], cuerpo["situacion"], cuerpo["causa"], cuerpo["fecha"]) == (
        "muerte", "muerto", "Neumonía", str(AYER))
    assert estado(r, animal)["situacion"] == "muerto"
    assert animal not in inventario(r, "activo")
    assert animal in inventario(r, "bajas")


@bd
@pytest.mark.parametrize("tipo,situacion", [("muerte", "muerto"), ("venta", "vendido"), ("desecho", "desecho")])
def test_cada_tipo_de_baja_deja_su_situacion(r, tipo, situacion):
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    resp = dar_baja(r, animal, tipo=tipo, causa="Motivo de prueba")
    assert resp.status_code == 201, resp.text
    assert resp.json()["situacion"] == situacion


@bd
def test_la_venta_guarda_comprador_y_precio(r):
    animal = crear_animal(r["productor_id"], r["rancho_id"], sexo="M", categoria="semental")
    resp = dar_baja(r, animal, tipo="venta", causa=None, comprador="Don Pepe", precio_total=4200, peso_kg=61.5)
    assert resp.status_code == 201, resp.text
    assert (resp.json()["comprador"], resp.json()["precio_total"], resp.json()["peso_kg"]) == (
        "Don Pepe", 4200.0, 61.5)


@bd
def test_el_animal_dado_de_baja_conserva_todo_su_historial(r):  # CA-17.2
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    pesaje = client.post(f"/ranchos/{r['rancho_id']}/pesajes", headers=r["h"], json={
        "animal_id": animal, "fecha": str(AYER), "tipo": "control", "peso_kg": 55.5})
    assert pesaje.status_code == 201, pesaje.text

    assert dar_baja(r, animal).status_code == 201

    assert estado(r, animal)["eliminado_en"] is None            # nunca se borra (RN-07)
    ficha = client.get(f"/animales/{animal}", headers=r["h"])
    assert ficha.status_code == 200
    assert ficha.json()["situacion"] == "muerto" and ficha.json()["ultimo_peso_kg"] == 55.5
    with como(r["productor_id"]) as conn:
        assert conn.execute(text("SELECT count(*) FROM pesaje WHERE animal_id = :a AND eliminado_en IS NULL"),
                            {"a": animal}).scalar_one() == 1
        assert conn.execute(text("SELECT count(*) FROM baja WHERE animal_id = :a AND eliminado_en IS NULL"),
                            {"a": animal}).scalar_one() == 1


@bd
def test_animal_no_activo_responde_ov009(r):
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    assert dar_baja(r, animal).status_code == 201
    segunda = dar_baja(r, animal, tipo="venta")
    assert segunda.status_code == 409
    assert segunda.json() == {"codigo": "OV009",
                              "detalle": "El animal ya fue dado de baja o no está activo"}
    assert estado(r, animal)["situacion"] == "muerto"     # la segunda no cambió nada

    vendido = crear_animal(r["productor_id"], r["rancho_id"], situacion="vendido")
    otra = dar_baja(r, vendido)
    assert otra.status_code == 409 and otra.json()["codigo"] == "OV009"


@bd
def test_la_fecha_anterior_al_nacimiento_se_rechaza(r):
    animal = crear_animal(r["productor_id"], r["rancho_id"], fecha_nacimiento=AYER - timedelta(days=10))
    resp = dar_baja(r, animal, fecha=str(AYER - timedelta(days=30)))
    assert resp.status_code == 422
    assert resp.json() == {"codigo": "OV006",
                           "detalle": "La fecha de baja no puede ser anterior al nacimiento"}
    assert estado(r, animal)["situacion"] == "activo"


@bd
def test_fecha_futura_se_rechaza_por_la_api(r):
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    resp = dar_baja(r, animal, fecha=str(hoy_jalisco() + timedelta(days=1)))
    assert resp.status_code == 422, resp.text
    assert estado(r, animal)["situacion"] == "activo"
    with como(r["productor_id"]) as conn:
        assert conn.execute(text("SELECT count(*) FROM baja WHERE animal_id = :a"),
                            {"a": animal}).scalar_one() == 0


@bd
def test_delete_del_animal_responde_405_y_no_lo_borra(r):  # CA-17.3, RN-07
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    resp = client.delete(f"/animales/{animal}", headers=r["h"])
    assert resp.status_code == 405
    assert client.delete(f"/animales/{animal}/baja", headers=r["h"]).status_code == 405
    fila = estado(r, animal)
    assert fila["situacion"] == "activo" and fila["eliminado_en"] is None


def test_ninguna_ruta_de_la_api_expone_delete_de_animales():  # CA-17.3
    # FastAPI 0.163 ya no lista en app.routes las rutas de los routers incluidos; OpenAPI sí.
    rutas = {ruta: metodos for ruta, metodos in app.openapi()["paths"].items() if "animal" in ruta}
    assert rutas, "No se encontró ninguna ruta de animales: la prueba no estaría revisando nada"
    for ruta, metodos in rutas.items():
        assert "delete" not in metodos, ruta


@bd
def test_asociacion_o_tecnico_puede_dar_de_baja(r):
    aso = crear_asociacion_con_tecnico("tecnico")
    with engine.begin() as conn:
        conn.execute(text("UPDATE rancho SET asociacion_id = :a WHERE id = :r"),
                     {"a": aso["asociacion_id"], "r": r["rancho_id"]})
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    resp = dar_baja(r, animal, headers=encabezados(aso["email"]), tipo="desecho")
    assert resp.status_code == 201, resp.text
    assert estado(r, animal)["situacion"] == "desecho"


@bd
def test_tecnico_de_otra_asociacion_no_ve_el_animal(r):
    ajena = crear_asociacion_con_tecnico("tecnico")
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    assert dar_baja(r, animal, headers=encabezados(ajena["email"])).status_code == 404
    assert estado(r, animal)["situacion"] == "activo"


@bd
def test_dos_bajas_simultaneas_una_gana_y_la_otra_da_ov009(r):
    """Determinista: una baja aún sin COMMIT (otra conexión) retiene al animal mientras la API
    recibe la segunda. Sin el FOR UPDATE la API chocaría con baja_animal_uq (DUPLICADO)."""
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    pool = ThreadPoolExecutor(max_workers=1)
    try:
        with como(r["productor_id"]) as conn:
            conn.execute(text("SELECT id FROM animal WHERE id = :a FOR UPDATE"), {"a": animal})
            conn.execute(text("""INSERT INTO baja (rancho_id, animal_id, tipo, fecha, causa)
                                 VALUES (:r, :a, 'muerte', :f, 'Primera')"""),
                         {"r": r["rancho_id"], "a": animal, "f": AYER})
            segunda = pool.submit(dar_baja, r, animal, tipo="venta", causa=None)
            time.sleep(2)
            assert not segunda.done(), segunda.result().text   # espera a la primera
        # Al salir del with, la primera hace COMMIT y la segunda continúa.
        resp = segunda.result(timeout=30)
    finally:
        pool.shutdown(wait=True)
    assert resp.status_code == 409, resp.text
    assert resp.json() == {"codigo": "OV009", "detalle": "El animal ya fue dado de baja o no está activo"}
    assert estado(r, animal)["situacion"] == "muerto"


@bd
def test_la_app_puede_mandar_el_id_de_la_baja(r):
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    nuevo = str(uuid.uuid4())
    resp = dar_baja(r, animal, id=nuevo)
    assert resp.status_code == 201 and resp.json()["id"] == nuevo


@bd
def test_dar_de_baja_exige_permiso_de_edicion(r):
    animal = crear_animal(r["productor_id"], r["rancho_id"])
    _, solo_captura = crear_encargado_directo(r["rancho_id"])
    resp = dar_baja(r, animal, headers=encabezados(solo_captura))
    assert resp.status_code == 403
    assert estado(r, animal)["situacion"] == "activo"

    _, con_edicion = crear_encargado_directo(r["rancho_id"], puede_editar=True)
    assert dar_baja(r, animal, headers=encabezados(con_edicion)).status_code == 201


@bd
def test_animal_de_otro_rancho_da_404(r):
    otro = crear_rancho_con_productor()
    ajeno = crear_animal(otro["productor_id"], otro["rancho_id"])
    assert dar_baja(r, ajeno).status_code == 404
    assert estado(otro, ajeno)["situacion"] == "activo"


def madre_con_crias(r, n=2):
    madre = crear_animal(r["productor_id"], r["rancho_id"], estado_reproductivo="lactancia",
                         fecha_nacimiento=AYER - timedelta(days=900))
    crias = [crear_animal(r["productor_id"], r["rancho_id"], categoria="cria_lactante",
                          sexo="H" if i % 2 == 0 else "M", madre_id=madre,
                          fecha_nacimiento=AYER - timedelta(days=20)) for i in range(n)]
    return madre, crias


@bd
def test_madre_pasa_a_mantenimiento_cuando_muere_su_ultima_cria(r):
    madre, (c1, c2) = madre_con_crias(r)

    primera = dar_baja(r, c1, etapa="predestete")
    assert primera.status_code == 201, primera.text
    assert primera.json()["madre_en_mantenimiento"] is False
    assert estado(r, madre)["estado_reproductivo"] == "lactancia"  # aún amamanta a la otra

    ultima = dar_baja(r, c2, tipo="venta", causa=None)
    assert ultima.json()["madre_en_mantenimiento"] is True
    assert estado(r, madre)["estado_reproductivo"] == "vacia"


@bd
def test_la_baja_de_un_adulto_no_toca_a_ninguna_madre(r):
    madre, _ = madre_con_crias(r, n=1)
    otra = crear_animal(r["productor_id"], r["rancho_id"])
    assert dar_baja(r, otra).json()["madre_en_mantenimiento"] is False
    assert estado(r, madre)["estado_reproductivo"] == "lactancia"
