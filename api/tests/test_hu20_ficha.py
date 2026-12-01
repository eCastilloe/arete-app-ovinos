"""HU-20 · Ficha del animal: último peso, peso al nacer y última circunferencia.

FICHA_SQL usa LEFT JOIN LATERAL, que SQLite no soporta, así que estas pruebas
corren contra PostgreSQL (rama dev de Neon, .env). Sin BD quedan skipped (CI).
"""
import hashlib
import os
from datetime import timedelta

import pytest
from sqlalchemy import text
from sqlalchemy.exc import DBAPIError

from app.schemas.animal import hoy_jalisco
from tests.utilidades import bd, client, como, crear_rancho_con_productor, encabezados, sufijo

pytestmark = bd

HOY = hoy_jalisco()
CAMPOS = ("ultimo_peso_kg", "peso_nacimiento_kg",
          "ultima_circunferencia_testicular_cm", "fecha_ultima_circunferencia")


@pytest.fixture(scope="module")
def d():
    r1 = crear_rancho_con_productor("R1 HU-20")
    r2 = crear_rancho_con_productor("R2 HU-20")
    for r in (r1, r2):
        r["h"] = encabezados(r["email"])
        r["url"] = f"/ranchos/{r['rancho_id']}"
    return {"r1": r1, "r2": r2}


def animal(r, **extra):
    cuerpo = {"folio": "T-" + sufijo(), "sexo": "H", "categoria": "vientre",
              "motivo_ingreso": "compra", "raza_id": 1, "fecha_nacimiento": "2022-03-10"} | extra
    resp = client.post(f"{r['url']}/animales", json=cuerpo, headers=r["h"])
    assert resp.status_code == 201, resp.text
    return resp.json()


def macho(r):
    return animal(r, sexo="M", categoria="semental")


def pesar(r, animal_id, dias_atras, peso, circ=None):
    cuerpo = {"animal_id": animal_id, "fecha": str(HOY - timedelta(days=dias_atras)),
              "tipo": "control", "peso_kg": peso}
    if circ is not None:
        cuerpo["circunferencia_testicular_cm"] = circ
    resp = client.post(f"{r['url']}/pesajes", json=cuerpo, headers=r["h"])
    assert resp.status_code == 201, resp.text
    return resp.json()


def ficha(r, animal_id):
    resp = client.get(f"/animales/{animal_id}", headers=r["h"])
    assert resp.status_code == 200, resp.text
    return resp.json()


def foto():
    return {"sha256": hashlib.sha256(os.urandom(32)).hexdigest(),
            "mime": "image/jpeg", "tamano_bytes": 245_000}


def test_cria_sin_pesajes_trae_su_peso_al_nacer(d):
    r = d["r1"]
    madre = animal(r)
    resp = client.post(f"{r['url']}/partos", headers=r["h"], json={
        "madre_id": madre["id"], "fecha_parto": str(HOY), "metodo_concepcion": "MN",
        "crias": [{"sexo": "M", "nacio_vivo": True, "peso_nacimiento_kg": 3.4}],
        "fotos": [foto()]})
    assert resp.status_code == 201, resp.text
    f = ficha(r, resp.json()["crias"][0]["cria_id"])
    assert f["ultimo_peso_kg"] is None
    assert f["peso_nacimiento_kg"] == 3.4
    assert f["ultima_circunferencia_testicular_cm"] is None
    assert f["fecha_ultima_circunferencia"] is None


def test_macho_trae_la_ultima_circunferencia_y_su_fecha(d):
    r = d["r1"]
    m = macho(r)
    pesar(r, m["id"], 10, 60, circ=30)
    pesar(r, m["id"], 5, 62, circ=32)
    f = ficha(r, m["id"])
    assert f["ultimo_peso_kg"] == 62
    assert f["ultima_circunferencia_testicular_cm"] == 32
    assert f["fecha_ultima_circunferencia"] == str(HOY - timedelta(days=5))

    # Un pesaje más nuevo sin medición cambia el peso, no la circunferencia.
    pesar(r, m["id"], 1, 64)
    f = ficha(r, m["id"])
    assert f["ultimo_peso_kg"] == 64
    assert f["ultima_circunferencia_testicular_cm"] == 32
    assert f["fecha_ultima_circunferencia"] == str(HOY - timedelta(days=5))


def test_hembra_no_trae_circunferencia(d):
    r = d["r1"]
    h = animal(r)
    pesar(r, h["id"], 3, 45)
    f = ficha(r, h["id"])
    assert f["ultimo_peso_kg"] == 45
    assert f["ultima_circunferencia_testicular_cm"] is None
    assert f["fecha_ultima_circunferencia"] is None


def test_pesaje_anulado_no_se_lee(d):
    r = d["r1"]
    m = macho(r)
    pesar(r, m["id"], 10, 60, circ=30)
    nuevo = pesar(r, m["id"], 2, 63, circ=33)
    with como(r["productor_id"]) as conn:
        conn.execute(text("""UPDATE pesaje SET eliminado_en = now(),
                                    motivo_eliminacion = 'Captura duplicada (prueba HU-20)'
                              WHERE id = :p"""), {"p": nuevo["id"]})
    f = ficha(r, m["id"])
    assert f["ultimo_peso_kg"] == 60
    assert f["ultima_circunferencia_testicular_cm"] == 30
    assert f["fecha_ultima_circunferencia"] == str(HOY - timedelta(days=10))


def test_pesaje_con_rancho_ajeno_lo_rechaza_la_bd(d):
    """RLS + trigger fn_pesaje (OV010) impiden guardarlo; la ficha no lo refleja."""
    r1, r2 = d["r1"], d["r2"]
    m = macho(r1)
    pesar(r1, m["id"], 10, 60, circ=30)
    with pytest.raises(DBAPIError, match="no pertenece a este rancho"):
        with como(r1["productor_id"]) as conn:
            conn.execute(text("""
                INSERT INTO pesaje (rancho_id, animal_id, fecha, tipo, peso_kg,
                                    circunferencia_testicular_cm)
                VALUES (:r, :a, :f, 'control', 70, 40)"""),
                {"r": r2["rancho_id"], "a": m["id"], "f": HOY - timedelta(days=1)})
    f = ficha(r1, m["id"])
    assert f["ultimo_peso_kg"] == 60
    assert f["ultima_circunferencia_testicular_cm"] == 30
    assert f["fecha_ultima_circunferencia"] == str(HOY - timedelta(days=10))


def test_inventario_trae_los_mismos_campos(d):
    r = d["r1"]
    m = macho(r)
    pesar(r, m["id"], 4, 61, circ=31)
    resp = client.get(f"{r['url']}/animales", headers=r["h"],
                      params={"buscar": m["folio"], "tamano": 1000})
    assert resp.status_code == 200, resp.text
    items = [a for a in resp.json()["items"] if a["id"] == m["id"]]
    assert len(items) == 1
    item = items[0]
    assert all(c in item for c in CAMPOS)
    assert item["ultimo_peso_kg"] == 61
    assert item["ultima_circunferencia_testicular_cm"] == 31
    assert item["fecha_ultima_circunferencia"] == str(HOY - timedelta(days=4))


def test_productor_de_otro_rancho_recibe_404(d):
    m = macho(d["r1"])
    assert client.get(f"/animales/{m['id']}", headers=d["r2"]["h"]).status_code == 404
