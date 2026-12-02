"""HU-49 · "Generar Sábana" en el panel (CU-12): ruta real con sesión, CSRF y rancho activo de HU-16.

Las pruebas @bd necesitan la rama dev de Neon (.env): crean una asociación, un técnico y dos
ranchos con animales, y descargan la Sábana por el panel como lo haría el navegador.
"""
import re
from datetime import date
from io import BytesIO

import pytest
from fastapi.testclient import TestClient
from openpyxl import load_workbook
from sqlalchemy import text

from app.db import engine
from app.main import app
from app.routers import panel
from app.routers.panel_sabana import nombre_de
from tests.utilidades import (
    PASSWORD, bd, crear_animal, crear_asociacion_con_tecnico, crear_rancho_con_productor, sufijo,
)


def test_nombre_del_archivo_conserva_acentos():
    assert nombre_de("attachment; filename=\"Sabana_La_Pena.xlsx\"; "
                     "filename*=UTF-8''Sabana_La_Pe%C3%B1a_2026-12-03.xlsx", "x") == "Sabana_La_Peña_2026-12-03.xlsx"
    assert nombre_de('attachment; filename="Sabana_A.xlsx"', "x") == "Sabana_A.xlsx"
    assert nombre_de("", "Rancho") == "Sabana_Rancho.xlsx"


def test_sin_sesion_el_formulario_regresa_al_login_y_el_envio_da_401():
    c = TestClient(app)
    assert c.get("/panel/sabana", follow_redirects=False).headers["location"] == "/panel/login"
    r = c.post("/panel/sabana", data={})
    assert r.status_code == 401 and "sesión" in r.json()["message"]


# ---------- Contra la BD ----------

@pytest.fixture(scope="module")
def d():
    aso = crear_asociacion_con_tecnico("tecnico")
    r1 = crear_rancho_con_productor("Rancho Peña")
    r2 = crear_rancho_con_productor("Rancho Dos")
    with engine.begin() as conn:
        conn.execute(text("UPDATE rancho SET asociacion_id = :a WHERE id IN (:r1, :r2)"),
                     {"a": aso["asociacion_id"], "r1": r1["rancho_id"], "r2": r2["rancho_id"]})
    for r, n in ((r1, 2), (r2, 1)):
        for _ in range(n):
            crear_animal(r["productor_id"], r["rancho_id"], folio="PS-" + sufijo(), fecha_nacimiento=date(2026, 3, 1))
    return {"tecnico": aso["email"], "r1": r1, "r2": r2}


def entrar(d, rancho):
    c = TestClient(app)
    assert c.get("/panel/login").status_code == 200
    r = c.post("/panel/login", data={"csrf": c.cookies[panel.CSRF], "email": d["tecnico"],
                                    "password": PASSWORD}, follow_redirects=False)
    assert r.status_code == 303, r.text
    elegir(c, rancho)
    return c


def elegir(c, rancho):
    r = c.post("/panel/rancho-activo", data={"csrf": c.cookies[panel.CSRF], "rancho_id": rancho["rancho_id"]},
               follow_redirects=False)
    assert r.status_code == 303


def formulario(c):
    pagina = c.get("/panel/sabana")
    assert pagina.status_code == 200, pagina.text
    campos = {n: re.search(f'name="{n}" value="([^"]*)"', pagina.text).group(1) for n in ("csrf", "context_key")}
    return pagina, campos


@bd
def test_descarga_la_sabana_del_rancho_activo(d):
    c = entrar(d, d["r1"])
    pagina, campos = formulario(c)
    assert "Rancho Peña" in pagina.text and "Generar Sábana" in pagina.text
    r = c.post("/panel/sabana", data=campos)
    assert r.status_code == 200, r.text
    assert r.headers["content-type"].startswith("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    assert "filename*=UTF-8''Sabana_Rancho_Pe%C3%B1a" in r.headers["content-disposition"]
    hoja = load_workbook(BytesIO(r.content)).active
    assert hoja.max_row - 1 == 2                     # solo los animales de R1


@bd
def test_cambiar_de_rancho_en_otra_pestana_rechaza_el_formulario_viejo(d):
    c = entrar(d, d["r1"])
    _, viejo = formulario(c)
    elegir(c, d["r2"])                               # otra pestaña cambió el rancho activo
    r = c.post("/panel/sabana", data=viejo)
    assert r.status_code == 409 and "rancho" in r.json()["message"]
    _, nuevo = formulario(c)
    hoja = load_workbook(BytesIO(c.post("/panel/sabana", data=nuevo).content)).active
    assert hoja.max_row - 1 == 1                     # ahora sí, la de R2


@bd
def test_csrf_y_fechas_se_validan_en_el_servidor(d):
    c = entrar(d, d["r1"])
    _, campos = formulario(c)
    assert c.post("/panel/sabana", data={**campos, "csrf": "otro"}).status_code == 403
    r = c.post("/panel/sabana", data={**campos, "born_from": "2026-12-31", "born_to": "2026-01-01"})
    assert r.status_code == 400 and "fecha" in r.json()["message"]
    filtrada = c.post("/panel/sabana", data={**campos, "born_from": "2025-01-01", "born_to": "2025-12-31"})
    assert load_workbook(BytesIO(filtrada.content)).active.max_row == 1   # solo encabezados


@bd
def test_productor_no_entra_al_panel(d):
    c = TestClient(app)
    c.get("/panel/login")
    r = c.post("/panel/login", data={"csrf": c.cookies[panel.CSRF], "email": d["r1"]["email"],
                                    "password": PASSWORD}, follow_redirects=False)
    assert r.status_code != 303 or "/panel/login" in r.headers.get("location", "")
    assert c.post("/panel/sabana", data={}).status_code in (401, 403)
