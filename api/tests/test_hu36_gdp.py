"""HU-36 · Historial de pesos y GDP. Las pruebas marcadas @bd necesitan la rama dev de Neon (.env)."""
from datetime import date, timedelta
from decimal import Decimal

import pytest
from sqlalchemy import text

from app.db import engine
from app.gdp import armar_tramos, calcular_gdp
from app.schemas.animal import hoy_jalisco
from tests.utilidades import (
    bd, client, crear_animal, crear_asociacion_con_tecnico, crear_rancho_con_productor,
    encabezados, sufijo,
)

D0 = date(2026, 6, 1)


# ---------- Cálculo de la GDP (puro, sin BD; corre en CI) ----------

def test_ca_15_2_cria_de_3_2_kg_que_pesa_17_a_los_60_dias_gana_0_230():  # CA-15.2
    assert calcular_gdp(3.2, D0, 17.0, D0 + timedelta(days=60)) == Decimal("0.230")


def test_acepta_decimal_y_float_sin_errores_de_punto_flotante():
    assert calcular_gdp(Decimal("3.20"), D0, Decimal("17.00"), D0 + timedelta(days=60)) == Decimal("0.230")
    assert calcular_gdp(28.5, D0, 31.5, D0 + timedelta(days=10)) == Decimal("0.300")


@pytest.mark.parametrize("ini,fin", [(None, 17.0), (3.2, None), (None, None)])
def test_sin_peso_al_nacer_o_sin_peso_final_no_hay_gdp(ini, fin):
    assert calcular_gdp(ini, D0, fin, D0 + timedelta(days=60)) is None


def test_sin_fechas_no_hay_gdp():
    assert calcular_gdp(3.2, None, 17.0, D0 + timedelta(days=60)) is None
    assert calcular_gdp(3.2, D0, 17.0, None) is None


def test_mismo_dia_no_divide_entre_cero():
    assert calcular_gdp(3.2, D0, 4.0, D0) is None


def test_fecha_final_anterior_no_da_gdp():
    assert calcular_gdp(3.2, D0, 4.0, D0 - timedelta(days=1)) is None


def test_perdida_de_peso_da_gdp_negativa():
    assert calcular_gdp(10.0, D0, 9.0, D0 + timedelta(days=10)) == Decimal("-0.100")


def test_sin_cambio_de_peso_da_cero():
    assert calcular_gdp(10.0, D0, 10.0, D0 + timedelta(days=5)) == Decimal("0.000")


def test_redondea_a_3_decimales_con_empate_lejos_del_cero():  # igual que round() de PostgreSQL
    assert calcular_gdp(10, D0, 10.0025, D0 + timedelta(days=1)) == Decimal("0.003")
    assert calcular_gdp(10, D0, 9.9975, D0 + timedelta(days=1)) == Decimal("-0.003")


def punto(tipo, dias, peso):
    return {"tipo": tipo, "fecha": D0 + timedelta(days=dias), "peso_kg": peso}


def test_sin_pesos_o_con_uno_solo_no_hay_tramos():
    assert armar_tramos([]) == []
    assert armar_tramos([punto("nacimiento", 0, 3.2)]) == []


def test_tramos_entre_pesos_consecutivos():
    tramos = armar_tramos([punto("nacimiento", 0, 3.2), punto("destete", 60, 17.0), punto("d120", 120, 29.0)])
    assert [(t["desde_tipo"], t["hasta_tipo"], t["dias"]) for t in tramos] == [
        ("nacimiento", "destete", 60), ("destete", "d120", 60)]
    assert [t["gdp_kg_dia"] for t in tramos] == [Decimal("0.230"), Decimal("0.200")]
    assert tramos[0]["ganancia_kg"] == Decimal("13.8")


def test_sin_peso_al_nacer_el_primer_tramo_parte_del_primer_pesaje():
    tramos = armar_tramos([punto("destete", 60, 17.0), punto("d120", 120, 29.0)])
    assert len(tramos) == 1 and tramos[0]["desde_tipo"] == "destete"


def test_dos_pesos_del_mismo_dia_dan_un_tramo_sin_gdp():
    tramos = armar_tramos([punto("nacimiento", 0, 3.2), punto("control", 0, 3.5)])
    assert tramos[0]["dias"] == 0 and tramos[0]["gdp_kg_dia"] is None
    assert tramos[0]["ganancia_kg"] == Decimal("0.3")


def test_sin_token_da_401():
    assert client.get("/animales/00000000-0000-4000-8000-000000000001/pesos").status_code == 401


# ---------- Contra la BD ----------

@pytest.fixture(scope="module")
def d():
    aso = crear_asociacion_con_tecnico("tecnico")
    r = crear_rancho_con_productor("Rancho HU-36")
    with engine.begin() as conn:                       # rancho no tiene RLS
        conn.execute(text("UPDATE rancho SET asociacion_id = :a WHERE id = :r"),
                     {"a": aso["asociacion_id"], "r": r["rancho_id"]})
    r["h"] = encabezados(r["email"])
    r["h_tec"] = encabezados(aso["email"])
    r["url"] = f"/ranchos/{r['rancho_id']}"
    return r


def pesos(d, animal_id, headers=None):
    resp = client.get(f"/animales/{animal_id}/pesos", headers=headers or d["h"])
    assert resp.status_code == 200, resp.text
    return resp.json()


def pesar(d, animal_id, dias_atras, peso, tipo="control"):
    resp = client.post(f"{d['url']}/pesajes", headers=d["h"], json={
        "animal_id": animal_id, "tipo": tipo, "peso_kg": peso,
        "fecha": str(hoy_jalisco() - timedelta(days=dias_atras))})
    assert resp.status_code == 201, resp.text


@bd
def test_cria_de_3_2_kg_y_17_kg_al_destete_a_los_60_dias_gana_0_230(d):  # CA-15.2
    madre = client.post(f"{d['url']}/animales", headers=d["h"], json={
        "folio": "T-" + sufijo(), "sexo": "H", "categoria": "vientre", "motivo_ingreso": "compra",
        "raza_id": 1, "fecha_nacimiento": "2022-03-10"}).json()["id"]
    nace = hoy_jalisco() - timedelta(days=70)          # mes cerrado: lo da de alta el técnico (HU-29)
    parto = client.post(f"{d['url']}/altas-extemporaneas", headers=d["h_tec"], json={
        "madre_id": madre, "fecha_parto": str(nace), "metodo_concepcion": "MN",
        "crias": [{"sexo": "H", "nacio_vivo": True, "peso_nacimiento_kg": 3.2}],
        "fotos": [{"sha256": "a" * 64, "mime": "image/jpeg", "tamano_bytes": 245_000}],
        "motivo": "El productor reportó el parto tarde por falta de señal en el rancho"})
    assert parto.status_code == 201, parto.text
    cria = parto.json()["crias"][0]["cria_id"]

    destete = client.post(f"{d['url']}/destetes", headers=d["h"], json={
        "cria_id": cria, "fecha": str(nace + timedelta(days=60)), "peso_kg": 17.0, "destino": "engorda"})
    assert destete.status_code == 201, destete.text

    h = pesos(d, cria)
    assert [(p["tipo"], p["peso_kg"], p["edad_dias"]) for p in h["pesos"]] == [
        ("nacimiento", 3.2, 0), ("destete", 17.0, 60)]
    assert [(t["dias"], t["ganancia_kg"], t["gdp_kg_dia"]) for t in h["tramos"]] == [(60, 13.8, 0.23)]
    assert h["resumen"]["gdp_nac_destete"] == 0.23     # la misma GDP que usa la Sábana
    assert h["resumen"]["gdp_destete_150"] is None


@bd
def test_pesos_sueltos_dan_gdp_por_tramo_sin_peso_al_nacer(d):
    animal = crear_animal(d["productor_id"], d["rancho_id"], fecha_nacimiento=hoy_jalisco() - timedelta(days=100))
    pesar(d, animal, 30, 20.0)
    pesar(d, animal, 20, 24.0)
    pesar(d, animal, 10, 26.5)
    h = pesos(d, animal)
    assert [p["tipo"] for p in h["pesos"]] == ["control"] * 3        # sin peso al nacer: no hay punto de nacimiento
    assert [t["gdp_kg_dia"] for t in h["tramos"]] == [0.4, 0.25]
    assert h["resumen"] == {"gdp_nac_destete": None, "gdp_destete_150": None}


@bd
def test_animal_sin_pesos_devuelve_listas_vacias(d):
    animal = crear_animal(d["productor_id"], d["rancho_id"])
    h = pesos(d, animal)
    assert h["pesos"] == [] and h["tramos"] == [] and h["folio"].startswith("T-")


@bd
def test_dos_pesajes_el_mismo_dia_dan_tramo_sin_gdp(d):
    animal = crear_animal(d["productor_id"], d["rancho_id"])
    pesar(d, animal, 5, 40.0)
    pesar(d, animal, 5, 41.0)
    t = pesos(d, animal)["tramos"]
    assert len(t) == 1 and t[0]["dias"] == 0 and t[0]["gdp_kg_dia"] is None


@bd
def test_el_animal_dado_de_baja_conserva_su_historial(d):  # RN-07
    animal = crear_animal(d["productor_id"], d["rancho_id"])
    pesar(d, animal, 20, 30.0)
    pesar(d, animal, 10, 33.0)
    baja = client.post(f"/animales/{animal}/baja", headers=d["h"], json={
        "tipo": "muerte", "fecha": str(hoy_jalisco() - timedelta(days=1)), "causa": "Neumonía"})
    assert baja.status_code == 201, baja.text
    assert [t["gdp_kg_dia"] for t in pesos(d, animal)["tramos"]] == [0.3]


@bd
def test_el_asociacion_tambien_consulta_el_historial(d):
    animal = crear_animal(d["productor_id"], d["rancho_id"])
    pesar(d, animal, 2, 30.0)
    assert len(pesos(d, animal, headers=d["h_tec"])["pesos"]) == 1


@bd
def test_productor_de_otro_rancho_recibe_404(d):
    animal = crear_animal(d["productor_id"], d["rancho_id"])
    otro = crear_rancho_con_productor()
    assert client.get(f"/animales/{animal}/pesos", headers=encabezados(otro["email"])).status_code == 404
