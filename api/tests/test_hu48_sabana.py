"""HU-47/HU-48 · Generador y endpoint de la Sábana (RF-13, CA-13.1 a CA-13.5).

Las pruebas del generador y del nombre del archivo corren en CI sin BD. Las marcadas @bd
necesitan la rama dev de Neon (.env): crean ranchos y animales de prueba.
"""
from datetime import date, datetime, timedelta, timezone
from decimal import Decimal
from io import BytesIO

import pytest
from openpyxl import load_workbook
from sqlalchemy import text

from app.db import engine
from app.routers.sabana import nombre_archivo
from app.sabana import COLUMNAS, generar_xlsx
from app.schemas.animal import hoy_jalisco
from tests.utilidades import (
    bd, client, como, crear_animal, crear_asociacion_con_tecnico, crear_encargado_directo,
    crear_rancho_con_productor, encabezados, sufijo,
)

ENCABEZADOS = ["Folio", "ADN", "Chip SINIIGA", "Fecha nacimiento", "Fecha destete", "Edad meses",
               "Edad días", "Peso nacimiento", "Peso 120 días", "Peso 150 días", "Peso a la evaluación",
               "Circ. testicular", "Peso destete", "Tipo destete/parto", "Padre", "Folio padre", "Madre",
               "Folio madre", "Raza", "Tipo de parto", "Concepción", "Color", "Sexo", "Fecha de corte"]
CORTE = datetime(2026, 11, 13, 1, 0, tzinfo=timezone.utc)      # 12 nov 2026 19:00 en Jalisco


def fila(**campos):
    base = {columna: None for columna, _, _ in COLUMNAS}
    base.update({"A_folio": "H-1", "D_fecha_nacimiento": date(2026, 6, 1), "F_edad_meses": 5,
                 "G_edad_dias": 164, "S_raza": "Dorper", "W_sexo": "Hembra", "X_fecha_corte": CORTE})
    base.update(campos)
    return base


def libro(filas):
    archivo, total = generar_xlsx(filas)
    return load_workbook(BytesIO(archivo)).active, total


# ---------- Generador (sin BD) ----------

def test_ca_13_1_veinticuatro_columnas_a_x_y_una_fila_por_animal():
    hoja, total = libro([fila(A_folio=f"H-{i}") for i in range(30)])
    assert total == 30
    assert [c.value for c in hoja[1]] == ENCABEZADOS
    assert hoja.max_column == 24 and hoja.max_row == 31
    assert hoja.title == "Sábana"


def test_ca_13_2_circunferencia_solo_en_machos():
    hoja, _ = libro([fila(A_folio="M-1", W_sexo="Macho", L_circ_testicular=Decimal("32.0")), fila()])
    assert hoja["L2"].value == 32 and hoja["W2"].value == "M"
    assert hoja["L3"].value is None and hoja["W3"].value == "H"


def test_ca_13_3_sin_pesaje_de_150_dias_j_queda_vacia_no_cero():
    hoja, _ = libro([fila(H_peso_nacimiento=Decimal("3.24"), J_peso_150=None)])
    assert hoja["J2"].value is None
    assert hoja["H2"].value == 3.2 and hoja["H2"].number_format == "0.0"


def test_ca_13_4_fecha_de_corte_fija_en_hora_de_jalisco_y_fechas_dd_mm_aaaa():
    hoja, _ = libro([fila(E_fecha_destete=date(2026, 7, 31))])
    assert hoja["X2"].value == datetime(2026, 11, 12, 19, 0)
    assert hoja["X2"].number_format == "DD/MM/YYYY HH:MM"
    assert hoja["D2"].value == datetime(2026, 6, 1) and hoja["D2"].number_format == "DD/MM/YYYY"
    assert hoja["E2"].value == datetime(2026, 7, 31)
    assert (hoja["F2"].value, hoja["G2"].value) == (5, 164)


def test_textos_que_parecen_formula_se_guardan_como_texto():
    hoja, _ = libro([fila(A_folio="=HYPERLINK(\"http://x\")", V_color="+1", P_folio_padre="@SUM(1)")])
    for celda in ("A2", "V2", "P2"):
        assert hoja[celda].data_type == "s", celda
    assert hoja["A2"].value == "=HYPERLINK(\"http://x\")"


def test_tipo_de_parto_con_etiqueta_y_sin_animales_solo_encabezados():
    hoja, _ = libro([fila(T_tipo_parto="gemelar", U_concepcion="IA")])
    assert (hoja["T2"].value, hoja["U2"].value) == ("Gemelar", "IA")
    vacia, total = libro([])
    assert total == 0 and vacia.max_row == 1


def test_ca_13_5_nombre_con_rancho_y_fecha_aun_con_acentos():
    ascii_, utf8 = nombre_archivo("La Peña #2", date(2026, 12, 3))
    assert utf8 == "Sabana_La_Peña_2_2026-12-03.xlsx"
    assert ascii_ == "Sabana_La_Pena_2_2026-12-03.xlsx"


def test_ruta_en_openapi_y_sin_token_401():
    assert "/ranchos/{rancho_id}/sabana" in client.get("/openapi.json").json()["paths"]
    assert client.get("/ranchos/00000000-0000-4000-8000-000000000001/sabana").status_code == 401


# ---------- Contra la BD ----------

@pytest.fixture(scope="module")
def d():
    aso = crear_asociacion_con_tecnico("tecnico")
    r = crear_rancho_con_productor("Rancho Sábana")
    with engine.begin() as conn:
        conn.execute(text("UPDATE rancho SET asociacion_id = :a WHERE id = :r"),
                     {"a": aso["asociacion_id"], "r": r["rancho_id"]})
    r["h"] = encabezados(r["email"])
    r["h_tec"] = encabezados(aso["email"])
    r["url"] = f"/ranchos/{r['rancho_id']}"
    u = r["productor_id"]
    r["hembra"] = crear_animal(u, r["rancho_id"], folio="SH-" + sufijo(), fecha_nacimiento=date(2026, 1, 10))
    r["macho"] = crear_animal(u, r["rancho_id"], folio="SM-" + sufijo(), sexo="M", categoria="semental",
                              fecha_nacimiento=date(2025, 6, 1))
    r["vendida"] = crear_animal(u, r["rancho_id"], folio="SV-" + sufijo(), fecha_nacimiento=date(2024, 3, 1))
    pesaje = client.post(f"{r['url']}/pesajes", headers=r["h"], json={
        "animal_id": r["macho"], "tipo": "evaluacion", "peso_kg": 61.5,
        "circunferencia_testicular_cm": 32, "fecha": str(hoy_jalisco() - timedelta(days=3))})
    assert pesaje.status_code == 201, pesaje.text
    baja = client.post(f"/animales/{r['vendida']}/baja", headers=r["h"], json={
        "tipo": "venta", "fecha": str(hoy_jalisco())})
    assert baja.status_code == 201, baja.text
    return r


def descargar(d, headers=None, **params):
    return client.get(f"{d['url']}/sabana", headers=headers or d["h"], params=params)


def hoja_de(resp):
    assert resp.status_code == 200, resp.text
    return load_workbook(BytesIO(resp.content)).active


def folios(hoja):
    return {hoja.cell(row=i, column=1).value: i for i in range(2, hoja.max_row + 1)}


@bd
def test_productor_descarga_su_rancho_sin_bajas_por_omision(d):
    resp = descargar(d)
    assert resp.headers["content-type"].startswith(
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    hoja = hoja_de(resp)
    filas = folios(hoja)
    assert len(filas) == 2 and int(resp.headers["x-sabana-filas"]) == 2
    macho, hembra = filas[next(f for f in filas if f.startswith("SM-"))], filas[next(f for f in filas if f.startswith("SH-"))]
    assert hoja.cell(row=macho, column=12).value == 32          # CA-13.2
    assert hoja.cell(row=hembra, column=12).value is None
    assert hoja.cell(row=hembra, column=10).value is None      # CA-13.3
    assert hoja.cell(row=macho, column=23).value == "M"
    # CA-13.5: el nombre lleva el rancho y la fecha de corte.
    assert "Sabana_Rancho_S" in resp.headers["content-disposition"]
    assert hoy_jalisco().isoformat() in resp.headers["content-disposition"]


@bd
def test_incluir_bajas_y_rango_de_fechas_de_nacimiento(d):
    assert len(folios(hoja_de(descargar(d, incluir_bajas=True)))) == 3
    solo_2026 = folios(hoja_de(descargar(d, desde="2026-01-01", hasta="2026-12-31")))
    assert list(solo_2026) == [f for f in solo_2026 if f.startswith("SH-")] and len(solo_2026) == 1
    assert descargar(d, desde="2026-12-31", hasta="2026-01-01").status_code == 422


@bd
def test_cada_descarga_queda_registrada(d):
    resp = descargar(d, desde="2025-01-01", hasta="2026-12-31")
    assert resp.status_code == 200
    # exportacion_sabana tiene RLS: se lee como el productor del rancho.
    with como(d["productor_id"]) as conn:
        fila_bd = conn.execute(text("""
            SELECT periodo_desde, periodo_hasta, filas, sha256, generada_por FROM exportacion_sabana
             WHERE rancho_id = :r ORDER BY generada_en DESC LIMIT 1"""), {"r": d["rancho_id"]}).mappings().one()
    import hashlib
    assert (fila_bd["periodo_desde"], fila_bd["periodo_hasta"]) == (date(2025, 1, 1), date(2026, 12, 31))
    assert fila_bd["filas"] == 2
    assert fila_bd["sha256"] == hashlib.sha256(resp.content).hexdigest()
    assert str(fila_bd["generada_por"]) == d["productor_id"]


@bd
def test_permisos_de_exportacion(d):
    # Encargado sin permiso de exportar → 403; con permiso → 200.
    _, sin = crear_encargado_directo(d["rancho_id"], puede_exportar=False)
    assert descargar(d, headers=encabezados(sin)).status_code == 403
    _, con = crear_encargado_directo(d["rancho_id"], puede_exportar=True)
    assert descargar(d, headers=encabezados(con)).status_code == 200
    # La Asociación del rancho exporta (CA-13.5); otro productor no ve el rancho (RN-01).
    assert len(folios(hoja_de(descargar(d, headers=d["h_tec"])))) == 2
    otro = crear_rancho_con_productor("Otro rancho")
    assert descargar(d, headers=encabezados(otro["email"])).status_code == 404
