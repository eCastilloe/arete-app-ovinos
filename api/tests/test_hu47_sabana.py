"""HU-47 · Generador de la Sábana .xlsx. Las pruebas marcadas @bd necesitan la rama dev de Neon (.env)."""
import tempfile
from datetime import date, datetime, timedelta, timezone
from io import BytesIO

import pytest
from openpyxl import load_workbook

from app.sabana import COLUMNAS, ENCABEZADOS, HOJA, consultar_filas, edad_a_fecha, generar_sabana
from app.schemas.animal import hoy_jalisco
from tests.utilidades import (
    bd, client, como, crear_animal, crear_rancho_con_productor, encabezados,
)

CORTE = datetime(2026, 11, 12, 19, 0)   # CA-13.4: generada el 12 nov 2026 a las 19:00


def animal(i=1, **c):
    """Una fila con las claves de v_sabana (A–X)."""
    base = {"A_folio": f"OV-{i:03d}", "D_fecha_nacimiento": date(2026, 8, 1), "W_sexo": "Hembra"}
    return base | c


def abrir(filas, corte=CORTE):
    return load_workbook(BytesIO(generar_sabana(filas, corte))).active


def celda(ws, columna, fila=2):
    return ws[f"{columna}{fila}"]


# ---------- Generador (sin BD; corre en CI) ----------

def test_tiene_24_columnas_a_x_con_los_encabezados_de_la_sabana():
    ws = abrir([])
    assert len(COLUMNAS) == 24 and ws.title == HOJA
    assert [c.value for c in ws[1]] == ENCABEZADOS
    assert (ws["A1"].value, ws["L1"].value, ws["X1"].value) == ("Folio", "Circ. testicular", "Fecha de corte")
    assert ws.max_column == 24 and ws.max_row == 1            # sin animales: solo el encabezado


def test_30_animales_dan_30_filas_de_datos():  # CA-13.1
    ws = abrir([animal(i) for i in range(1, 31)])
    assert (ws.max_row, ws.max_column) == (31, 24)
    assert [ws.cell(row=r, column=1).value for r in (2, 16, 31)] == ["OV-001", "OV-015", "OV-030"]


def test_el_macho_trae_su_circunferencia_y_la_hembra_la_deja_vacia():  # CA-13.2
    ws = abrir([animal(1, W_sexo="Macho", L_circ_testicular=32),
                animal(2, W_sexo="Hembra", L_circ_testicular=32)])  # aunque la fila la trajera
    assert celda(ws, "L", 2).value == 32
    assert celda(ws, "L", 3).value is None


def test_sin_pesaje_de_150_dias_la_celda_queda_vacia_no_en_cero():  # CA-13.3
    ws = abrir([animal(1, I_peso_120=28.5, J_peso_150=None)])
    assert celda(ws, "I").value == 28.5
    assert celda(ws, "J").value is None and celda(ws, "J").value != 0
    for letra in "HKM":
        assert celda(ws, letra).value is None


def test_x_es_la_fecha_y_hora_de_corte_como_valor_fijo():  # CA-13.4
    ws = abrir([animal()])
    x = celda(ws, "X")
    assert x.value == datetime(2026, 11, 12, 19, 0)
    assert x.data_type == "d" and x.number_format == "dd/mm/yyyy hh:mm"   # un valor, no una fórmula


def test_el_corte_con_zona_se_pasa_a_hora_de_jalisco():
    utc = datetime(2026, 11, 13, 1, 0, tzinfo=timezone.utc)   # 19:00 del 12 nov en Jalisco
    assert celda(abrir([animal()], utc), "X").value == datetime(2026, 11, 12, 19, 0)


def test_edad_en_meses_y_dias_se_calcula_a_la_fecha_de_corte():  # CA-13.4 / CA-15.1
    ws = abrir([animal(F_edad_meses=99, G_edad_dias=999)])    # lo que traiga la vista se ignora
    assert (celda(ws, "F").value, celda(ws, "G").value) == (3, 103)
    otro = abrir([animal()], datetime(2027, 1, 12, 8, 0))     # mismo animal, otro corte
    assert (celda(otro, "F").value, celda(otro, "G").value) == (5, 164)


@pytest.mark.parametrize("nacimiento", [None, date(2026, 12, 1)])
def test_sin_fecha_de_nacimiento_o_posterior_al_corte_no_hay_edad(nacimiento):
    ws = abrir([animal(D_fecha_nacimiento=nacimiento)])
    assert celda(ws, "F").value is None and celda(ws, "G").value is None


def test_edad_a_fecha_casos_borde():
    assert edad_a_fecha(date(2026, 8, 1), date(2026, 11, 12)) == (3, 103)
    assert edad_a_fecha(date(2026, 8, 1), date(2026, 8, 1)) == (0, 0)
    assert edad_a_fecha(date(2026, 1, 31), date(2026, 2, 28)) == (0, 28)    # febrero no completa el mes
    assert edad_a_fecha(date(2026, 1, 31), date(2026, 3, 1)) == (1, 29)
    assert edad_a_fecha(date(2025, 11, 12), date(2026, 11, 12)) == (12, 365)
    assert edad_a_fecha(date(2026, 9, 1), date(2026, 8, 1)) is None


def test_fechas_dd_mm_aaaa_y_pesos_con_1_decimal():
    ws = abrir([animal(E_fecha_destete=date(2026, 9, 30), H_peso_nacimiento=3.25, I_peso_120=28.55,
                       K_peso_evaluacion=40, M_peso_destete="17.04")])
    for letra in "DE":
        assert celda(ws, letra).number_format == "dd/mm/yyyy"
    assert celda(ws, "D").value == datetime(2026, 8, 1) and celda(ws, "E").value == datetime(2026, 9, 30)
    assert [celda(ws, c).value for c in "HIKM"] == [3.3, 28.6, 40.0, 17.0]   # redondeo hacia arriba
    for letra in "HIKM":
        assert celda(ws, letra).number_format == "0.0"


def test_el_sexo_sale_como_h_o_m():
    ws = abrir([animal(1, W_sexo="Hembra"), animal(2, W_sexo="Macho")])
    assert [celda(ws, "W", 2).value, celda(ws, "W", 3).value] == ["H", "M"]


def test_los_textos_no_se_interpretan_como_formulas_ni_rompen_el_archivo():
    ws = abrir([animal(A_folio="=1+1", B_adn="@SUMA(1)", C_chip_siniiga="484000123456789",
                       V_color="Negro\x00con\x07manchas", O_padre=None, S_raza="  ")])
    assert celda(ws, "A").value == "=1+1" and celda(ws, "A").data_type == "s"
    assert celda(ws, "C").value == "484000123456789" and celda(ws, "C").data_type == "s"   # no 4.84E+14
    assert celda(ws, "V").value == "Negroconmanchas"
    assert celda(ws, "O").value is None


def test_se_genera_en_memoria_sin_tocar_el_disco(tmp_path, monkeypatch):
    def prohibido(*a, **k):
        raise AssertionError("la Sábana no debe usar archivos temporales")

    for nombre in ("NamedTemporaryFile", "TemporaryFile", "SpooledTemporaryFile", "mkstemp", "mkdtemp"):
        monkeypatch.setattr(tempfile, nombre, prohibido)
    monkeypatch.chdir(tmp_path)
    contenido = generar_sabana([animal(i) for i in range(1, 6)], CORTE)
    assert contenido[:2] == b"PK"                                  # un .xlsx es un zip
    assert list(tmp_path.iterdir()) == []


# ---------- Contra la BD ----------

@pytest.fixture(scope="module")
def r():
    x = crear_rancho_con_productor("Rancho HU-47")
    x["h"] = encabezados(x["email"])
    x["url"] = f"/ranchos/{x['rancho_id']}"
    return x


def filas(r, **filtros):
    with como(r["productor_id"]) as conn:
        return consultar_filas(conn, r["rancho_id"], **filtros)


@bd
def test_rancho_con_30_animales_exporta_30_filas(r):  # CA-13.1
    hoy = hoy_jalisco()
    animales = [crear_animal(r["productor_id"], r["rancho_id"], folio=f"S-{i:03d}",
                             sexo="M" if i == 1 else "H", categoria="semental" if i == 1 else "vientre",
                             fecha_nacimiento=hoy - timedelta(days=400 + i)) for i in range(1, 31)]
    pesaje = client.post(f"{r['url']}/pesajes", headers=r["h"], json={
        "animal_id": animales[0], "tipo": "evaluacion", "peso_kg": 71.25,
        "fecha": str(hoy - timedelta(days=2)), "circunferencia_testicular_cm": 32})
    assert pesaje.status_code == 201, pesaje.text

    datos = filas(r)
    assert len(datos) == 30 and datos[0]["A_folio"] == "S-001"
    ws = load_workbook(BytesIO(generar_sabana(datos, datetime.now(timezone.utc)))).active
    assert (ws.max_row, ws.max_column) == (31, 24)
    assert celda(ws, "L", 2).value == 32 and celda(ws, "W", 2).value == "M"       # CA-13.2: el macho
    assert celda(ws, "K", 2).value == 71.3 and celda(ws, "J", 2).value is None     # CA-13.3
    assert all(celda(ws, "L", n).value is None for n in range(3, 32))              # hembras vacías
    assert all(celda(ws, "X", n).value == celda(ws, "X", 2).value for n in range(3, 32))


@bd
def test_las_bajas_solo_salen_si_se_piden(r):
    animal = crear_animal(r["productor_id"], r["rancho_id"], folio="BAJA-1")
    baja = client.post(f"/animales/{animal}/baja", headers=r["h"], json={
        "tipo": "venta", "fecha": str(hoy_jalisco() - timedelta(days=1))})
    assert baja.status_code == 201, baja.text
    assert "BAJA-1" not in [f["A_folio"] for f in filas(r)]
    assert "BAJA-1" in [f["A_folio"] for f in filas(r, incluir_bajas=True)]


@bd
def test_filtra_por_rango_de_fecha_de_nacimiento(r):
    hoy = hoy_jalisco()
    crear_animal(r["productor_id"], r["rancho_id"], folio="F-VIEJO", fecha_nacimiento=hoy - timedelta(days=900))
    crear_animal(r["productor_id"], r["rancho_id"], folio="F-NUEVO", fecha_nacimiento=hoy - timedelta(days=100))
    folios = [f["A_folio"] for f in filas(r, desde=hoy - timedelta(days=200))]
    assert "F-NUEVO" in folios and "F-VIEJO" not in folios
    folios = [f["A_folio"] for f in filas(r, hasta=hoy - timedelta(days=500))]
    assert "F-VIEJO" in folios and "F-NUEVO" not in folios


@bd
def test_solo_trae_animales_del_rancho_pedido(r):
    otro = crear_rancho_con_productor("Otro rancho HU-47")
    crear_animal(otro["productor_id"], otro["rancho_id"], folio="AJENO-1")
    assert "AJENO-1" not in [f["A_folio"] for f in filas(r, incluir_bajas=True)]
