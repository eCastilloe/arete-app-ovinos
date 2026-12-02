"""HU-50 · API de indicadores productivos. Las pruebas marcadas @bd necesitan la rama dev de Neon (.env)."""
import uuid
from datetime import timedelta

import pytest
from sqlalchemy import text

from app.db import engine
from app.indicadores import SIN_DATOS, calcular_indicadores
from app.schemas.animal import hoy_jalisco
from tests.utilidades import (
    bd, client, como, crear_animal, crear_asociacion_con_tecnico, crear_encargado_directo,
    crear_rancho_con_productor, encabezados,
)

ZERO = "00000000-0000-4000-8000-000000000001"


def conteos(**c):
    base = dict(expuestas=0, prenadas=0, paridas=0, madres_paridas=0, crias_nacidas=0,
                nacidas_muertas=0, muertas_predestete=0, destetadas=0, suma_peso_destete=0)
    return base | c


# ---------- Cálculo (puro, sin BD; corre en CI) ----------

def test_ca_10_1_diez_expuestas_nueve_prenadas_ocho_paridas_y_doce_crias():  # CA-10.1
    r = calcular_indicadores(conteos(expuestas=10, prenadas=9, paridas=8, madres_paridas=8, crias_nacidas=12))
    assert r["pct_prenez"]["valor"] == 90.0 and r["pct_prenez"]["texto"] == "90.0 %"
    assert r["pct_partos"]["valor"] == 88.9 and r["pct_partos"]["texto"] == "88.9 %"
    assert r["prolificidad"]["valor"] == 1.5 and r["prolificidad"]["texto"] == "1.50"


def test_cada_indicador_trae_su_numerador_y_denominador():
    r = calcular_indicadores(conteos(expuestas=10, prenadas=9, paridas=8))
    assert (r["pct_prenez"]["numerador"], r["pct_prenez"]["denominador"]) == (9, 10)
    assert (r["pct_partos"]["numerador"], r["pct_partos"]["denominador"]) == (8, 9)


def test_ca_10_3_periodo_sin_expuestas_es_sin_datos_y_no_divide_entre_cero():  # CA-10.3
    r = calcular_indicadores(conteos())
    for indicador in r.values():
        assert indicador["valor"] is None and indicador["texto"] == SIN_DATOS == "Sin datos"
        assert indicador["denominador"] == 0


def test_sin_expuestas_el_resto_de_los_indicadores_sigue_calculandose():
    r = calcular_indicadores(conteos(madres_paridas=4, crias_nacidas=6))
    assert r["pct_prenez"]["valor"] is None and r["pct_partos"]["valor"] is None
    assert r["prolificidad"]["valor"] == 1.5


def test_ca_17_4_una_cria_muerta_antes_del_destete_cuenta_en_la_mortalidad():  # CA-17.4
    r = calcular_indicadores(conteos(crias_nacidas=12, muertas_predestete=1))
    assert r["pct_mortalidad_nac_destete"]["valor"] == 8.3
    assert (r["pct_mortalidad_nac_destete"]["numerador"], r["pct_mortalidad_nac_destete"]["denominador"]) == (1, 12)


def test_la_mortalidad_suma_las_nacidas_muertas_y_las_que_murieron_antes_del_destete():
    r = calcular_indicadores(conteos(crias_nacidas=20, nacidas_muertas=1, muertas_predestete=1))
    assert r["pct_mortalidad_nac_destete"]["valor"] == 10.0
    assert r["pct_mortalidad_nac_destete"]["texto"] == "10.0 %"


def test_sin_muertes_la_mortalidad_es_cero_y_no_sin_datos():
    r = calcular_indicadores(conteos(crias_nacidas=12))
    assert r["pct_mortalidad_nac_destete"]["valor"] == 0.0 and r["pct_mortalidad_nac_destete"]["texto"] == "0.0 %"


def test_peso_promedio_al_destete():
    r = calcular_indicadores(conteos(destetadas=2, suma_peso_destete="35.00"))
    assert r["peso_promedio_destete_kg"] == {"valor": 17.5, "texto": "17.5 kg", "numerador": 35, "denominador": 2}


def test_sin_destetes_el_peso_es_sin_datos():
    assert calcular_indicadores(conteos(crias_nacidas=5))["peso_promedio_destete_kg"]["texto"] == "Sin datos"


@pytest.mark.parametrize("prenadas,expuestas,esperado", [
    (1, 3, 33.3), (2, 3, 66.7),       # redondea a 1 decimal
    (1, 16, 6.3),                      # 6.25 → 6.3: empate hacia arriba, como round() de PostgreSQL
    (0, 5, 0.0), (5, 5, 100.0),
])
def test_porcentajes_con_un_decimal(prenadas, expuestas, esperado):
    assert calcular_indicadores(conteos(prenadas=prenadas, expuestas=expuestas))["pct_prenez"]["valor"] == esperado


def test_prolificidad_con_dos_decimales():
    assert calcular_indicadores(conteos(crias_nacidas=7, madres_paridas=3))["prolificidad"]["texto"] == "2.33"


def test_sin_token_da_401():
    assert client.get(f"/ranchos/{ZERO}/indicadores").status_code == 401


# ---------- Contra la BD ----------

@pytest.fixture(scope="module")
def d():
    aso = crear_asociacion_con_tecnico("tecnico")
    r = crear_rancho_con_productor("Rancho HU-50")
    with engine.begin() as conn:                      # rancho no tiene RLS
        conn.execute(text("UPDATE rancho SET asociacion_id = :a WHERE id = :r"),
                     {"a": aso["asociacion_id"], "r": r["rancho_id"]})
    r["h"] = encabezados(r["email"])
    r["h_tec"] = encabezados(aso["email"])
    r["url"] = f"/ranchos/{r['rancho_id']}"
    return r


def indicadores(d, headers=None, **params):
    resp = client.get(f"{d['url']}/indicadores", headers=headers or d["h"], params=params)
    assert resp.status_code == 200, resp.text
    return resp.json()


@bd
def test_caso_ca_10_1_de_punta_a_punta_y_cria_muerta_antes_del_destete(d):  # CA-10.1 y CA-17.4
    hoy = hoy_jalisco()
    nace = hoy - timedelta(days=70)                    # mes cerrado: los da de alta el técnico (HU-29)
    empadre = nace - timedelta(days=150)
    madres = [crear_animal(d["productor_id"], d["rancho_id"], folio=f"M50-{i:02d}",
                           fecha_nacimiento=hoy - timedelta(days=1000)) for i in range(10)]
    with como(d["productor_id"]) as conn:              # 10 expuestas: 9 gestantes y 1 vacía
        for i, madre in enumerate(madres):
            conn.execute(text("""INSERT INTO evento_reproductivo (rancho_id, hembra_id, metodo, fecha_inicio, prenez_estado)
                                 VALUES (:r, :h, 'MN', :f, :e)"""),
                         {"r": d["rancho_id"], "h": madre, "f": empadre,
                          "e": "vacia" if i == 9 else "gestante"})

    crias = []
    for i, madre in enumerate(madres[:8]):             # 8 paridas: 4 gemelares y 4 simples = 12 crías
        nacidas = [{"sexo": "H", "nacio_vivo": True, "peso_nacimiento_kg": 3.2}]
        if i < 4:
            nacidas.append({"sexo": "M", "nacio_vivo": True, "peso_nacimiento_kg": 3.4})
        parto = client.post(f"{d['url']}/altas-extemporaneas", headers=d["h_tec"], json={
            "madre_id": madre, "fecha_parto": str(nace), "metodo_concepcion": "MN", "crias": nacidas,
            "fotos": [{"sha256": uuid.uuid4().hex * 2, "mime": "image/jpeg", "tamano_bytes": 245_000}],
            "motivo": "El productor reportó el parto tarde por falta de señal en el rancho"})
        assert parto.status_code == 201, parto.text
        crias += [c["cria_id"] for c in parto.json()["crias"]]
    assert len(crias) == 12

    r = indicadores(d, desde=str(empadre - timedelta(days=5)), hasta=str(hoy))
    assert (r["pct_prenez"]["valor"], r["pct_partos"]["valor"], r["prolificidad"]["valor"]) == (90.0, 88.9, 1.5)
    assert r["conteos"]["expuestas"] == 10 and r["conteos"]["crias_nacidas"] == 12
    assert r["pct_mortalidad_nac_destete"]["valor"] == 0.0
    assert r["peso_promedio_destete_kg"]["texto"] == "Sin datos"

    # CA-17.4: una cría muerta antes del destete cuenta en la mortalidad (1 de 12 = 8.3 %).
    baja = client.post(f"/animales/{crias[0]}/baja", headers=d["h"], json={
        "tipo": "muerte", "fecha": str(hoy - timedelta(days=30)), "causa": "Neumonía"})
    assert baja.status_code == 201, baja.text
    r = indicadores(d, desde=str(empadre - timedelta(days=5)), hasta=str(hoy))
    assert r["pct_mortalidad_nac_destete"]["valor"] == 8.3
    assert r["conteos"]["muertas_antes_destete"] == 1

    # Dos destetes de 17 y 18 kg: promedio 17.5. Una cría destetada que muere después no cuenta como mortalidad.
    for cria, peso in ((crias[1], 17.0), (crias[2], 18.0)):
        destete = client.post(f"{d['url']}/destetes", headers=d["h"], json={
            "cria_id": cria, "fecha": str(nace + timedelta(days=60)), "peso_kg": peso, "destino": "engorda"})
        assert destete.status_code == 201, destete.text
    client.post(f"/animales/{crias[1]}/baja", headers=d["h"], json={
        "tipo": "muerte", "fecha": str(hoy - timedelta(days=2)), "causa": "Accidente"})
    r = indicadores(d, desde=str(empadre - timedelta(days=5)), hasta=str(hoy))
    assert r["peso_promedio_destete_kg"]["valor"] == 17.5
    assert r["pct_mortalidad_nac_destete"]["valor"] == 8.3


@bd
def test_un_periodo_sin_hembras_expuestas_da_sin_datos(d):  # CA-10.3
    hoy = hoy_jalisco()
    r = indicadores(d, desde=str(hoy - timedelta(days=5)), hasta=str(hoy))
    assert r["pct_prenez"]["texto"] == "Sin datos" and r["pct_prenez"]["valor"] is None
    assert r["pct_partos"]["texto"] == "Sin datos"
    assert r["conteos"]["expuestas"] == 0


@bd
def test_sin_fechas_usa_el_año_en_curso(d):
    hoy = hoy_jalisco()
    r = indicadores(d)
    assert (r["desde"], r["hasta"]) == (f"{hoy.year}-01-01", str(hoy))


@bd
def test_un_rancho_sin_datos_responde_sin_datos_en_todo():
    vacio = crear_rancho_con_productor("Vacío HU-50")
    resp = client.get(f"/ranchos/{vacio['rancho_id']}/indicadores", headers=encabezados(vacio["email"]))
    assert resp.status_code == 200
    j = resp.json()
    assert all(j[k]["texto"] == "Sin datos" for k in (
        "pct_prenez", "pct_partos", "prolificidad", "pct_mortalidad_nac_destete", "peso_promedio_destete_kg"))


@bd
def test_el_encargado_con_solo_lectura_consulta_los_indicadores(d):
    _, email = crear_encargado_directo(d["rancho_id"], puede_capturar=False)
    assert indicadores(d, headers=encabezados(email))["rancho_id"] == d["rancho_id"]


@bd
def test_el_tecnico_de_la_asociacion_tambien_los_consulta(d):
    assert indicadores(d, headers=d["h_tec"])["rancho_id"] == d["rancho_id"]


@bd
def test_rancho_ajeno_da_404_y_fechas_invertidas_dan_422(d):
    otro = crear_rancho_con_productor()
    assert client.get(f"{d['url']}/indicadores", headers=encabezados(otro["email"])).status_code == 404
    resp = client.get(f"{d['url']}/indicadores", headers=d["h"], params={"desde": "2026-12-01", "hasta": "2026-01-01"})
    assert resp.status_code == 422
    assert client.get(f"{d['url']}/indicadores", headers=d["h"], params={"desde": "ayer"}).status_code == 422
