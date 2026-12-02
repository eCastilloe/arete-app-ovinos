"""HU-48 · Endpoint de exportación de la Sábana (RF-13, RF-04).

  GET /ranchos/{rancho_id}/sabana?desde=&hasta=&incluir_bajas=

Las pruebas marcadas @bd necesitan la rama dev de Neon (.env).
"""
import hashlib
from datetime import date
from io import BytesIO
from urllib.parse import unquote

from openpyxl import load_workbook
from sqlalchemy import text

from app.db import engine
from app.main import app
from app.routers.sabana import nombre_archivo
from tests.utilidades import (
    bd, client, como, crear_animal, crear_asociacion_con_tecnico, crear_encargado_directo,
    crear_rancho_con_productor, encabezados,
)

RUTA = "/ranchos/{rancho_id}/sabana"
XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"


# ---------- Sin BD (corren en CI) ----------

def test_la_ruta_esta_documentada_en_openapi():
    assert "get" in app.openapi()["paths"][RUTA]


def test_nombre_del_archivo_lleva_rancho_y_fecha():  # CA-13.5
    assert nombre_archivo("Rancho San José", date(2026, 11, 12)) == "Sabana_Rancho_San_Jose_2026-11-12.xlsx"
    # Sin caracteres que rompan el nombre al guardarlo o mandarlo por WhatsApp.
    assert nombre_archivo('El "Ñandú" / Lote 3', date(2026, 1, 5)) == "Sabana_El_Nandu_Lote_3_2026-01-05.xlsx"
    assert nombre_archivo("???", date(2026, 1, 5)) == "Sabana_rancho_2026-01-05.xlsx"


def test_sin_token_da_401():
    assert client.get("/ranchos/00000000-0000-0000-0000-000000000000/sabana").status_code == 401


# ---------- Con BD ----------

def _filas(resp):
    ws = load_workbook(BytesIO(resp.content)).active
    return [ws.cell(row=r, column=1).value for r in range(2, ws.max_row + 1)]


def _nombre(resp):
    disposicion = resp.headers["content-disposition"]
    return unquote(disposicion.split("filename*=UTF-8''")[1])


def _bitacora(r):
    with como(r["productor_id"]) as conn:
        return conn.execute(text("""SELECT periodo_desde, periodo_hasta, filas, sha256, generada_por
                                      FROM exportacion_sabana WHERE rancho_id = :r
                                     ORDER BY generada_en DESC"""), {"r": r["rancho_id"]}).mappings().all()


@bd
def test_el_productor_exporta_su_rancho_y_queda_en_la_bitacora():
    r = crear_rancho_con_productor()
    for folio in ("OV-1", "OV-2", "OV-3"):
        crear_animal(r["productor_id"], r["rancho_id"], folio=folio, fecha_nacimiento=date(2026, 6, 1))
    resp = client.get(f"/ranchos/{r['rancho_id']}/sabana", headers=encabezados(r["email"]))
    assert resp.status_code == 200, resp.text
    assert resp.headers["content-type"].startswith(XLSX)
    assert resp.content.startswith(b"PK")
    assert sorted(_filas(resp)) == ["OV-1", "OV-2", "OV-3"]
    assert _nombre(resp).startswith("Sabana_Rancho_de_prueba_") and _nombre(resp).endswith(".xlsx")

    (fila,) = _bitacora(r)  # cada exportación se registra
    assert fila["filas"] == 3
    assert fila["sha256"] == hashlib.sha256(resp.content).hexdigest()
    assert str(fila["generada_por"]) == r["productor_id"]


@bd
def test_la_asociacion_con_r2_activo_solo_recibe_animales_de_r2():  # CA-13.5
    aso = crear_asociacion_con_tecnico("tecnico")
    r1, r2 = crear_rancho_con_productor("R1"), crear_rancho_con_productor("R2")
    with engine.begin() as conn:
        conn.execute(text("UPDATE rancho SET asociacion_id = :a WHERE id IN (:r1, :r2)"),
                     {"a": aso["asociacion_id"], "r1": r1["rancho_id"], "r2": r2["rancho_id"]})
    crear_animal(r1["productor_id"], r1["rancho_id"], folio="DE-R1")
    crear_animal(r2["productor_id"], r2["rancho_id"], folio="DE-R2")
    resp = client.get(f"/ranchos/{r2['rancho_id']}/sabana", headers=encabezados(aso["email"]))
    assert resp.status_code == 200, resp.text
    assert _filas(resp) == ["DE-R2"]
    assert _nombre(resp).startswith("Sabana_R2_")


@bd
def test_encargado_sin_permiso_de_exportacion_recibe_403():  # CA-04.2
    r = crear_rancho_con_productor()
    _, sin_permiso = crear_encargado_directo(r["rancho_id"], puede_exportar=False)
    _, con_permiso = crear_encargado_directo(r["rancho_id"], puede_exportar=True)
    assert client.get(f"/ranchos/{r['rancho_id']}/sabana", headers=encabezados(sin_permiso)).status_code == 403
    assert client.get(f"/ranchos/{r['rancho_id']}/sabana", headers=encabezados(con_permiso)).status_code == 200
    assert len(_bitacora(r)) == 1  # el intento rechazado no se registra


@bd
def test_rancho_ajeno_da_404():
    propio, ajeno = crear_rancho_con_productor(), crear_rancho_con_productor()
    resp = client.get(f"/ranchos/{ajeno['rancho_id']}/sabana", headers=encabezados(propio["email"]))
    assert resp.status_code == 404


@bd
def test_filtro_por_fecha_de_nacimiento_y_periodo_en_la_bitacora():
    r = crear_rancho_con_productor()
    crear_animal(r["productor_id"], r["rancho_id"], folio="MAYO", fecha_nacimiento=date(2026, 5, 10))
    crear_animal(r["productor_id"], r["rancho_id"], folio="JUNIO", fecha_nacimiento=date(2026, 6, 10))
    crear_animal(r["productor_id"], r["rancho_id"], folio="JULIO", fecha_nacimiento=date(2026, 7, 10))
    resp = client.get(f"/ranchos/{r['rancho_id']}/sabana?desde=2026-06-01&hasta=2026-06-30",
                      headers=encabezados(r["email"]))
    assert resp.status_code == 200, resp.text
    assert _filas(resp) == ["JUNIO"]
    (fila,) = _bitacora(r)
    assert (fila["periodo_desde"], fila["periodo_hasta"], fila["filas"]) == (date(2026, 6, 1), date(2026, 6, 30), 1)


@bd
def test_fechas_invertidas_dan_422_y_no_se_registran():
    r = crear_rancho_con_productor()
    resp = client.get(f"/ranchos/{r['rancho_id']}/sabana?desde=2026-07-01&hasta=2026-06-01",
                      headers=encabezados(r["email"]))
    assert resp.status_code == 422
    assert _bitacora(r) == []


@bd
def test_las_bajas_solo_salen_si_se_piden():
    r = crear_rancho_con_productor()
    crear_animal(r["productor_id"], r["rancho_id"], folio="VIVA")
    crear_animal(r["productor_id"], r["rancho_id"], folio="VENDIDA", situacion="vendido")
    h = encabezados(r["email"])
    assert _filas(client.get(f"/ranchos/{r['rancho_id']}/sabana", headers=h)) == ["VIVA"]
    con_bajas = client.get(f"/ranchos/{r['rancho_id']}/sabana?incluir_bajas=true", headers=h)
    assert sorted(_filas(con_bajas)) == ["VENDIDA", "VIVA"]


@bd
def test_rancho_sin_animales_da_archivo_vacio_y_periodo_valido():
    r = crear_rancho_con_productor()
    resp = client.get(f"/ranchos/{r['rancho_id']}/sabana", headers=encabezados(r["email"]))
    assert resp.status_code == 200, resp.text
    assert _filas(resp) == []
    (fila,) = _bitacora(r)
    assert fila["filas"] == 0 and fila["periodo_desde"] <= fila["periodo_hasta"]
