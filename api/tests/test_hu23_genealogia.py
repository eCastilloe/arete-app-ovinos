"""HU-23 · Genealogía de un nivel contra la BD real (rama dev de Neon, .env con arete_api).

La app Android arma la familia con endpoints que ya existen (no hay endpoint de genealogía):
  GET /animales/{id} · GET /ranchos/{id}/animales?situacion=todas
  GET /ranchos/{id}/partos · GET /partos/{id}
`familia()` repite aquí las reglas de RemoteGenealogyRepository.kt para comprobar, con datos
reales del servidor, los dos pendientes del PR #38:
  1) una hembra con tres partos, crías vendidas/muertas y un nacido sin vida;
  2) aislamiento entre dos ranchos del mismo productor y para un encargado de uno solo.
"""
from datetime import timedelta

import pytest
from sqlalchemy import text

from app.db import engine
from app.schemas.animal import hoy_jalisco
from tests.test_hu29_alta_extemporanea import MOTIVO, foto
from tests.utilidades import (
    bd, client, crear_asociacion_con_tecnico, crear_encargado_directo, crear_rancho_con_productor,
    crear_usuario, encabezados, sufijo,
)

VIVA_H = {"sexo": "H", "nacio_vivo": True, "peso_nacimiento_kg": 3.4}
VIVO_M = {"sexo": "M", "nacio_vivo": True, "peso_nacimiento_kg": 3.8}
MUERTA = {"sexo": "H", "nacio_vivo": False, "peso_nacimiento_kg": 2.1}
AYER = hoy_jalisco() - timedelta(days=1)


class Acceso(Exception):
    """Equivale a GenealogyAccessException: el dato no es del rancho activo."""


# ---------- Misma composición que la app (RemoteGenealogyRepository) ----------

def _get(h, ruta, **params):
    r = client.get(ruta, headers=h, params=params)
    assert r.status_code == 200, (ruta, r.status_code, r.text)
    return r.json()


def familia(h, rancho_id, animal_id):
    fuente = _get(h, f"/animales/{animal_id}")
    if fuente["rancho_id"] != rancho_id or fuente["es_externo"]:
        raise Acceso
    registros, pagina = {}, 1
    while True:
        p = _get(h, f"/ranchos/{rancho_id}/animales", pagina=pagina, tamano=1000, situacion="todas")
        if p["rancho_id"] != rancho_id or any(a["rancho_id"] != rancho_id for a in p["items"]):
            raise Acceso
        registros |= {a["id"]: a for a in p["items"]}
        if len(registros) >= p["total"] or not p["items"]:
            break
        pagina += 1
    hembra = fuente["sexo"] == "H"
    clave = "madre_id" if hembra else "padre_id"
    crias = {i: a for i, a in registros.items() if a.get(clave) == animal_id and not a["es_externo"]}

    resumenes, pagina = [], 1
    while True:
        lote = _get(h, f"/ranchos/{rancho_id}/partos", pagina=pagina, tamano=50)
        resumenes += lote
        if len(lote) < 50:
            break
        pagina += 1
    if hembra:
        resumenes = [p for p in resumenes if p["madre_id"] == animal_id]
    elif not crias:
        resumenes = []

    partos, agrupadas = [], set()
    for resumen in resumenes:
        det = _get(h, f"/partos/{resumen['id']}")
        if det["rancho_id"] != rancho_id:
            raise Acceso
        assert len(det["crias"]) == det["crias_nacidas"]
        assert sum(c["nacio_vivo"] for c in det["crias"]) == det["crias_vivas"]
        grupo = []
        for c in sorted(det["crias"], key=lambda c: c["orden"]):
            ficha = registros.get(c["cria_id"]) if c["cria_id"] else None
            assert c["nacio_vivo"] == (ficha is not None), "una cría viva debe tener ficha"
            if not hembra and (ficha is None or ficha["id"] not in crias):
                continue
            if ficha:
                agrupadas.add(ficha["id"])
            grupo.append({"orden": c["orden"], "vivo": c["nacio_vivo"],
                          "id": ficha and ficha["id"], "situacion": ficha and ficha["situacion"]})
        if hembra or grupo:
            partos.append({"id": det["id"], "fecha": det["fecha_parto"], "crias": grupo})
    partos.sort(key=lambda p: p["fecha"], reverse=True)

    def progenitor(id_, externo):
        if externo:
            return "externo"
        if id_ is None:
            return None
        if id_ not in registros:
            raise Acceso
        return id_

    return {"madre": progenitor(fuente["madre_id"], fuente["madre_es_externa"]),
            "padre": progenitor(fuente["padre_id"], fuente["padre_es_externo"]),
            "partos": partos,
            "sin_parto": sorted(i for i in crias if i not in agrupadas)}


# ---------- Datos: rancho A con asociación, rancho B del mismo productor ----------

def _animal(h, rancho, **campos):
    datos = {"folio": "T-" + sufijo(), "sexo": "H", "categoria": "vientre",
             "motivo_ingreso": "compra", "raza_id": 1, "fecha_nacimiento": "2021-03-10"} | campos
    r = client.post(f"/ranchos/{rancho}/animales", headers=h, json=datos)
    assert r.status_code == 201, r.text
    return r.json()["id"]


def _parto(h, rancho, madre, crias, semental=None, fecha=None, ruta="partos", **extra):
    datos = {"madre_id": madre, "fecha_parto": str(fecha or hoy_jalisco()), "metodo_concepcion": "MN",
             "semental_id": semental, "crias": crias, "fotos": [foto()]} | extra
    r = client.post(f"/ranchos/{rancho}/{ruta}", headers=h, json=datos)
    assert r.status_code == 201, r.text
    return r.json()


def _baja(h, animal, **datos):
    r = client.post(f"/animales/{animal}/baja", headers=h, json={"fecha": str(AYER)} | datos)
    assert r.status_code in (200, 201), r.text


@pytest.fixture(scope="module")
def d():
    aso = crear_asociacion_con_tecnico("tecnico")
    a = crear_rancho_con_productor("Rancho A HU-23")
    with engine.begin() as conn:
        conn.execute(text("UPDATE rancho SET asociacion_id = :s WHERE id = :r"),
                     {"s": aso["asociacion_id"], "r": a["rancho_id"]})
        rancho_b = str(conn.execute(
            text("INSERT INTO rancho (propietario_id, nombre) VALUES (:p, :n) RETURNING id"),
            {"p": a["productor_id"], "n": f"Rancho B HU-23 {sufijo()}"}).scalar_one())
        conn.execute(text("""INSERT INTO membresia_rancho (usuario_id, rancho_id, rol, puede_capturar,
                                                            puede_editar, puede_exportar)
                             VALUES (:u, :r, 'productor', true, true, true)"""),
                     {"u": a["productor_id"], "r": rancho_b})
    _, email_enc = crear_encargado_directo(a["rancho_id"], puede_capturar=False, puede_editar=False)
    ra, h, h_tec = a["rancho_id"], encabezados(a["email"]), encabezados(aso["email"])

    madre = _animal(h, ra)
    semental = _animal(h, ra, sexo="M", categoria="semental", fecha_nacimiento="2020-01-15")
    # Tres partos separados por más de 120 días; los dos de meses cerrados los da de alta el técnico (HU-29).
    p1 = _parto(h_tec, ra, madre, [VIVA_H, MUERTA], semental, hoy_jalisco() - timedelta(days=600),
                ruta="altas-extemporaneas", motivo=MOTIVO)
    p2 = _parto(h_tec, ra, madre, [VIVO_M], semental, hoy_jalisco() - timedelta(days=400),
                ruta="altas-extemporaneas", motivo=MOTIVO)
    p3 = _parto(h, ra, madre, [VIVA_H, VIVO_M], semental)
    vendida, muerto = p1["crias"][0]["cria_id"], p2["crias"][0]["cria_id"]
    _baja(h, vendida, tipo="venta", comprador="Comprador de prueba", precio_total="1500")
    _baja(h, muerto, tipo="muerte", causa="Neumonía")
    # Parentesco registrado a mano, sin parto: va a «Crías sin parto vinculado».
    sin_parto = _animal(h, ra, categoria="cordera_recria", fecha_nacimiento="2025-02-01", madre_id=madre)

    madre_b = _animal(h, rancho_b)
    pb = _parto(h, rancho_b, madre_b, [VIVA_H])
    return {"a": ra, "b": rancho_b, "h": h, "h_enc": encabezados(email_enc), "madre": madre,
            "semental": semental, "p1": p1, "p2": p2, "p3": p3, "vendida": vendida, "muerto": muerto,
            "sin_parto": sin_parto, "madre_b": madre_b, "pb": pb, "cria_b": pb["crias"][0]["cria_id"]}


# ---------- Pendiente 2: hembra con tres partos y bajas ----------

@bd
def test_hembra_con_tres_partos_crias_vendida_muerta_y_nacida_sin_vida(d):
    f = familia(d["h"], d["a"], d["madre"])
    assert [p["id"] for p in f["partos"]] == [d["p3"]["id"], d["p2"]["id"], d["p1"]["id"]]
    p3, p2, p1 = (p["crias"] for p in f["partos"])
    assert [(c["vivo"], c["situacion"]) for c in p3] == [(True, "activo"), (True, "activo")]
    assert [(c["id"], c["situacion"]) for c in p2] == [(d["muerto"], "muerto")]
    assert [(c["id"], c["situacion"]) for c in p1] == [(d["vendida"], "vendido"), (None, None)]
    assert p1[1]["vivo"] is False                      # nacida sin vida: sin ficha ni enlace
    assert f["sin_parto"] == [d["sin_parto"]]
    assert f["madre"] is None and f["padre"] is None   # progenitores desconocidos


@bd
def test_cria_dada_de_baja_conserva_madre_y_semental(d):
    for cria in (d["vendida"], d["muerto"]):
        f = familia(d["h"], d["a"], cria)
        assert (f["madre"], f["padre"]) == (d["madre"], d["semental"])
        assert f["partos"] == [] and f["sin_parto"] == []


@bd
def test_semental_ve_sus_crias_por_parto_sin_nacidos_sin_vida(d):
    f = familia(d["h"], d["a"], d["semental"])
    assert [p["id"] for p in f["partos"]] == [d["p3"]["id"], d["p2"]["id"], d["p1"]["id"]]
    assert [len(p["crias"]) for p in f["partos"]] == [2, 1, 1]
    assert all(c["vivo"] for p in f["partos"] for c in p["crias"])


@bd
def test_encargado_sin_permiso_de_edicion_ve_la_misma_familia(d):
    assert familia(d["h_enc"], d["a"], d["madre"]) == familia(d["h"], d["a"], d["madre"])


# ---------- Pendiente 1: aislamiento entre dos ranchos ----------

@bd
def test_listados_del_rancho_a_no_traen_nada_del_rancho_b(d):
    animales = _get(d["h"], f"/ranchos/{d['a']}/animales", tamano=1000, situacion="todas")["items"]
    assert {d["madre_b"], d["cria_b"]}.isdisjoint(a["id"] for a in animales)
    partos = _get(d["h"], f"/ranchos/{d['a']}/partos", tamano=500)
    assert d["pb"]["id"] not in {p["id"] for p in partos}
    assert {p["id"] for p in _get(d["h"], f"/ranchos/{d['b']}/partos")} == {d["pb"]["id"]}


@bd
def test_con_rancho_a_activo_un_animal_del_rancho_b_se_rechaza(d):
    # El productor sí puede leer el animal de B, pero llega con rancho_id = B y la app lo descarta.
    assert _get(d["h"], f"/animales/{d['madre_b']}")["rancho_id"] == d["b"]
    assert _get(d["h"], f"/partos/{d['pb']['id']}")["rancho_id"] == d["b"]
    with pytest.raises(Acceso):
        familia(d["h"], d["a"], d["madre_b"])
    f = familia(d["h"], d["b"], d["madre_b"])          # con B activo, solo su parto
    assert [p["id"] for p in f["partos"]] == [d["pb"]["id"]]


@bd
def test_encargado_del_rancho_a_no_puede_leer_nada_del_rancho_b(d):
    for ruta in (f"/animales/{d['madre_b']}", f"/animales/{d['cria_b']}", f"/partos/{d['pb']['id']}",
                 f"/ranchos/{d['b']}/animales", f"/ranchos/{d['b']}/partos"):
        assert client.get(ruta, headers=d["h_enc"]).status_code in (403, 404), ruta


@bd
def test_usuario_sin_ranchos_no_lee_la_familia(d):
    with engine.begin() as conn:
        _, email = crear_usuario(conn, "hu23-ajeno")
    h = encabezados(email)
    for ruta in (f"/animales/{d['madre']}", f"/partos/{d['p1']['id']}", f"/ranchos/{d['a']}/partos"):
        assert client.get(ruta, headers=h).status_code in (403, 404), ruta


@bd
def test_un_parto_no_puede_usar_un_semental_de_otro_rancho(d):
    otra = _animal(d["h"], d["b"])
    r = client.post(f"/ranchos/{d['b']}/partos", headers=d["h"], json={
        "madre_id": otra, "fecha_parto": str(hoy_jalisco()), "metodo_concepcion": "MN",
        "semental_id": d["semental"], "crias": [VIVA_H], "fotos": [foto()]})
    assert r.status_code == 422, r.text
