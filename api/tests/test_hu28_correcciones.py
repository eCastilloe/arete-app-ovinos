"""HU-28 · Corrección auditada de partos (RF-07, RN-05, RN-06).

Las pruebas de esquema y de reglas corren en CI sin BD. Las marcadas @bd necesitan la
rama dev de Neon (.env con arete_api) y crean registros de prueba: nunca contra producción.
En ellas la foto se marca 'subida' directo en la BD (solo metadatos; la subida real y su
SHA-256 los prueba HU-05).
"""
import hashlib
import os
from datetime import timedelta
from uuid import uuid4

import pytest
from fastapi import HTTPException
from pydantic import ValidationError
from sqlalchemy import text

from app.db import engine
from app.main import app
from app.routers.correcciones import _crias_finales, _validar_cambios
from app.schemas.animal import hoy_jalisco
from app.schemas.correccion import CambiosParto, CorreccionCrear, RechazarEntrada
from tests.utilidades import (
    bd, client, como, crear_asociacion_con_tecnico, crear_encargado_directo,
    crear_rancho_con_productor, encabezados, sufijo,
)

MOTIVO = "Error de dedo: el productor capturó tres crías y fueron dos"
VIVA_H = {"sexo": "H", "nacio_vivo": True, "peso_nacimiento_kg": 3.4}
VIVA_M = {"sexo": "M", "nacio_vivo": True, "peso_nacimiento_kg": 3.8}
MUERTA = {"sexo": "H", "nacio_vivo": False, "peso_nacimiento_kg": 2.1}


def foto():
    return {"id": str(uuid4()), "sha256": hashlib.sha256(os.urandom(32)).hexdigest(),
            "mime": "image/jpeg", "tamano_bytes": 245_000}


def solicitud(motivo=MOTIVO, fotos=None, **cambios):
    return {"motivo": motivo, "fotos": [foto()] if fotos is None else fotos, **cambios}


# ---------- Esquema (sin BD; corren en CI) ----------

def test_sin_motivo_o_motivo_corto_se_rechaza():  # CA-07.2
    with pytest.raises(ValidationError, match="motivo"):
        CorreccionCrear(**solicitud(motivo="error", crias=[VIVA_H]))
    with pytest.raises(ValidationError):
        CorreccionCrear(fotos=[foto()], crias=[VIVA_H])


def test_sin_foto_se_rechaza():  # CA-07.2
    with pytest.raises(ValidationError, match="foto"):
        CorreccionCrear(**solicitud(fotos=[], crias=[VIVA_H]))


def test_hay_que_indicar_que_se_corrige():
    with pytest.raises(ValidationError, match="Indica qué se corrige"):
        CorreccionCrear(**solicitud())


def test_crias_repetidas_o_fuera_de_rango_se_rechazan():
    with pytest.raises(ValidationError, match="dos veces"):
        CambiosParto(crias=[VIVA_H | {"orden": 1}, VIVA_M | {"orden": 1}])
    with pytest.raises(ValidationError, match="entre 1 y 5"):
        CambiosParto(crias=[])
    with pytest.raises(ValidationError, match="entre 1 y 5"):
        CambiosParto(crias=[VIVA_H] * 6)


def test_fecha_futura_se_rechaza():
    with pytest.raises(ValidationError, match="futura"):
        CambiosParto(fecha_parto=hoy_jalisco() + timedelta(days=1))


def test_rechazo_exige_comentario():
    with pytest.raises(ValidationError):
        RechazarEntrada(comentario="no")


# ---------- Reglas sobre las crías (sin BD: solo cambian crías, no se consulta la madre) ----------

PARTO = {"id": uuid4(), "rancho_id": uuid4(), "madre_id": uuid4(),
         "fecha_parto": hoy_jalisco(), "estado": "registrado"}
ACTUALES = [{"id": uuid4(), "orden": o, "sexo": "H", "nacio_vivo": True,
             "peso_nacimiento_kg": 3.4, "cria_id": uuid4(), "observaciones": None}
            for o in (1, 2, 3)]


def test_quitar_una_cria_es_un_cambio_valido():  # CA-07.1
    _validar_cambios(None, PARTO, ACTUALES,
                     CambiosParto(crias=[VIVA_H | {"orden": 1}, VIVA_H | {"orden": 2}]))


def test_proponer_lo_mismo_da_422():
    with pytest.raises(HTTPException) as e:
        _validar_cambios(None, PARTO, ACTUALES,
                         CambiosParto(crias=[VIVA_H | {"orden": o} for o in (1, 2, 3)]))
    assert e.value.status_code == 422 and "no cambia" in e.value.detail


def test_orden_que_no_existe_da_422():
    with pytest.raises(HTTPException) as e:
        _validar_cambios(None, PARTO, ACTUALES, CambiosParto(crias=[VIVA_H | {"orden": 5}]))
    assert e.value.status_code == 422 and "no está en este parto" in e.value.detail


def test_sin_crias_en_la_propuesta_se_conservan_las_actuales():
    finales = _crias_finales(ACTUALES, CambiosParto(fecha_parto=hoy_jalisco()))
    assert [c["orden"] for c in finales] == [1, 2, 3]


def test_rutas_en_openapi_y_sin_put_ni_delete():  # DoD: /docs
    rutas = app.openapi()["paths"]
    assert "post" in rutas["/partos/{parto_id}/correcciones"]
    assert set(rutas["/correcciones/{correccion_id}"]) == {"get"}
    assert set(rutas["/correcciones/{correccion_id}/aplicar"]) == {"post"}
    assert set(rutas["/correcciones/{correccion_id}/rechazar"]) == {"post"}


# ---------- Contra la BD ----------

@pytest.fixture(scope="module")
def d():
    aso = crear_asociacion_con_tecnico("tecnico")
    otra = crear_asociacion_con_tecnico("tecnico")
    r = crear_rancho_con_productor("Rancho HU-28")
    with engine.begin() as conn:
        conn.execute(text("UPDATE rancho SET asociacion_id = :a WHERE id = :r"),
                     {"a": aso["asociacion_id"], "r": r["rancho_id"]})
    _, email_enc = crear_encargado_directo(r["rancho_id"], puede_capturar=True, puede_editar=True)
    return {"rancho": r["rancho_id"], "tecnico_id": aso["tecnico_id"],
            "h_tec": encabezados(aso["email"]), "h_prod": encabezados(r["email"]),
            "h_enc": encabezados(email_enc), "h_otro": encabezados(otra["email"])}


def madre(d):
    r = client.post(f"/ranchos/{d['rancho']}/animales", headers=d["h_prod"], json={
        "folio": "T-" + sufijo(), "sexo": "H", "categoria": "vientre", "motivo_ingreso": "compra",
        "raza_id": 1, "fecha_nacimiento": "2022-03-10"})
    assert r.status_code == 201, r.text
    return r.json()["id"]


def parto(d, crias):
    r = client.post(f"/ranchos/{d['rancho']}/partos", headers=d["h_prod"], json={
        "madre_id": madre(d), "fecha_parto": str(hoy_jalisco()), "metodo_concepcion": "MN",
        "crias": crias, "fotos": [foto()]})
    assert r.status_code == 201, r.text
    return r.json()


def solicitar(d, parto_id, cuerpo, headers="h_tec"):
    return client.post(f"/partos/{parto_id}/correcciones", json=cuerpo, headers=d[headers])


def marcar_subidas(d, correccion):
    """Simula que el panel ya subió y confirmó la evidencia (HU-05)."""
    with como(d["tecnico_id"]) as conn:
        conn.execute(text("""UPDATE foto_evidencia SET estado_subida = 'subida', subida_en = now()
                              WHERE correccion_id = :c"""), {"c": correccion["id"]})


def aplicar(d, correccion_id, headers="h_tec"):
    return client.post(f"/correcciones/{correccion_id}/aplicar", json={}, headers=d[headers])


@bd
def test_parto_de_3_crias_se_corrige_a_2_y_la_tercera_queda_anulada(d):  # CA-07.1
    p = parto(d, [VIVA_H, VIVA_M, VIVA_H])
    tercera = p["crias"][2]["cria_id"]
    s = solicitar(d, p["id"], solicitud(crias=[VIVA_H | {"orden": 1}, VIVA_M | {"orden": 2}]))
    assert s.status_code == 201, s.text
    c = s.json()
    assert c["estado"] == "solicitada" and len(c["datos_antes"]["crias"]) == 3

    # Sin la foto subida no se aplica (CA-07.2 / RN-05).
    r = aplicar(d, c["id"])
    assert r.status_code == 409 and r.json()["codigo"] == "FOTO_PENDIENTE"

    marcar_subidas(d, c)
    r = aplicar(d, c["id"])
    assert r.status_code == 200, r.text
    corregido = r.json()
    assert corregido["estado"] == "corregido" and corregido["tipo_parto"] == "gemelar"
    assert corregido["crias_nacidas"] == 2 and len(corregido["crias"]) == 2
    assert corregido["crias_anuladas"] == [3] and corregido["aprobada_por"] == d["tecnico_id"]

    # La cría anulada sigue en la BD (no se borró) y salió del inventario (RN-06).
    with como(d["tecnico_id"]) as conn:
        fila = conn.execute(text("""SELECT pc.eliminado_en IS NOT NULL AS anulada,
                                           a.eliminado_en IS NOT NULL AS ficha_anulada
                                      FROM parto_cria pc JOIN animal a ON a.id = pc.cria_id
                                     WHERE pc.parto_id = :p AND pc.orden = 3"""),
                            {"p": p["id"]}).mappings().one()
        corr = conn.execute(text("SELECT estado, datos_despues FROM correccion WHERE id = :c"),
                            {"c": c["id"]}).mappings().one()
        bitacora = conn.execute(text("SELECT count(*) FROM bitacora_auditoria WHERE correccion_id = :c"),
                                {"c": c["id"]}).scalar()
    assert fila["anulada"] and fila["ficha_anulada"]
    assert corr["estado"] == "aplicada" and len(corr["datos_despues"]["crias"]) == 2
    assert bitacora > 0
    assert client.get(f"/animales/{tercera}", headers=d["h_prod"]).status_code == 404

    # La bitácora de HU-31 muestra el antes y el después.
    b = client.get(f"/partos/{p['id']}/bitacora", headers=d["h_prod"])
    assert b.status_code == 200 and b.json()["total"] == 1


@bd
def test_corregir_fecha_y_agregar_cria_muerta(d):
    p = parto(d, [VIVA_H])
    ayer = hoy_jalisco() - timedelta(days=1)
    c = solicitar(d, p["id"], solicitud(fecha_parto=str(ayer),
                                        crias=[VIVA_H | {"orden": 1}, MUERTA])).json()
    marcar_subidas(d, c)
    r = aplicar(d, c["id"])
    assert r.status_code == 200, r.text
    assert r.json()["fecha_parto"] == str(ayer) and r.json()["crias_vivas"] == 1
    ficha = client.get(f"/animales/{p['crias'][0]['cria_id']}", headers=d["h_prod"]).json()
    assert ficha["fecha_nacimiento"] == str(ayer)


@bd
@pytest.mark.parametrize("rol", ["h_prod", "h_enc"])
def test_productor_y_encargado_reciben_403(d, rol):  # CA-07.4
    p = parto(d, [VIVA_H, VIVA_M])
    assert solicitar(d, p["id"], solicitud(crias=[VIVA_H | {"orden": 1}]), rol).status_code == 403
    c = solicitar(d, p["id"], solicitud(crias=[VIVA_H | {"orden": 1}])).json()
    assert aplicar(d, c["id"], rol).status_code == 403
    assert client.get(f"/correcciones/{c['id']}", headers=d[rol]).status_code == 403


@bd
def test_tecnico_de_otra_asociacion_recibe_404(d):  # RN-01
    p = parto(d, [VIVA_H])
    assert solicitar(d, p["id"], solicitud(crias=[VIVA_M | {"orden": 1}]), "h_otro").status_code == 404


@bd
def test_una_sola_correccion_abierta_por_parto_y_rechazo(d):
    p = parto(d, [VIVA_H, VIVA_M])
    c = solicitar(d, p["id"], solicitud(crias=[VIVA_H | {"orden": 1}])).json()
    r = solicitar(d, p["id"], solicitud(crias=[VIVA_M | {"orden": 2}]))
    assert r.status_code == 409 and r.json()["correccion_id"] == c["id"]

    r = client.post(f"/correcciones/{c['id']}/rechazar", headers=d["h_tec"],
                    json={"comentario": "La foto no corresponde a este parto"})
    assert r.status_code == 200 and r.json()["estado"] == "rechazada"
    assert aplicar(d, c["id"]).json()["codigo"] == "CORRECCION_CERRADA"
    # El parto no cambió y ya se puede pedir otra corrección.
    assert client.get(f"/partos/{p['id']}", headers=d["h_prod"]).json()["crias_nacidas"] == 2
    assert solicitar(d, p["id"], solicitud(crias=[VIVA_M | {"orden": 2}])).status_code == 201


@bd
def test_el_productor_sigue_sin_poder_editar_el_parto(d):  # CA-06.4 no se debilita
    p = parto(d, [VIVA_H])
    assert client.put(f"/partos/{p['id']}", json={}, headers=d["h_prod"]).status_code == 403
