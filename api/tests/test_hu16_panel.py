"""HU-16 · Panel web base de la Asociación.

Las primeras pruebas reemplazan la BD (corren en CI). Las marcadas @bd usan la rama dev
de Neon (.env) y comprueban el aislamiento real en el servidor, sin dobles de prueba.
"""
from uuid import UUID

import pytest
from fastapi import HTTPException
from fastapi.testclient import TestClient

from app.deps import get_db_usuario
from app.main import app
from app.routers import auth, panel, ranchos
from app.seguridad import hashear_password
from tests.utilidades import (
    PASSWORD, bd, client, crear_asociacion_con_tecnico, crear_encargado_directo,
    crear_rancho_con_productor, encabezados, sufijo,
)

UID = "11111111-1111-1111-1111-111111111111"
A = UUID("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
R1 = UUID("11111111-1111-1111-1111-111111111112")
R2 = UUID("22222222-2222-2222-2222-222222222222")
R3 = UUID("33333333-3333-3333-3333-333333333333")
ASOC = [{"id": A, "nombre": "Asociación de prueba", "rol": "tecnico"}]
RANCHOS = [
    {"id": r, "nombre": n, "municipio": "Zapopan", "estado_mx": "Jalisco"}
    for r, n in [(R1, "Rancho Uno"), (R2, "Rancho Dos"), (R3, "Rancho Tres")]
]


def entrar(c, email="prueba@arete.mx", password="Borrego2026!"):
    assert c.get("/panel/login").status_code == 200
    datos = {"csrf": c.cookies[panel.CSRF], "email": email, "password": password}
    return c.post("/panel/login", data=datos, follow_redirects=False)


# ---------- Sin BD (corren en CI) ----------

@pytest.fixture
def cliente(monkeypatch):
    usuario = {"id": UID, "password_hash": hashear_password("Borrego2026!"), "activo": True}
    monkeypatch.setattr(auth, "buscar_usuario_por_email",
                        lambda email: usuario if email == "prueba@arete.mx" else None)
    monkeypatch.setattr(auth, "registrar_acceso", lambda uid: None)
    monkeypatch.setattr(panel, "contexto_asociacion", lambda uid: (ASOC, RANCHOS))
    with TestClient(app) as c:
        yield c


def test_login_listado_selector_y_persistencia(cliente):
    r = entrar(cliente)
    assert r.status_code == 303 and r.headers["location"] == "/panel/ranchos"
    assert "HttpOnly" in r.headers.get_list("set-cookie")[0]
    r = cliente.get("/panel/ranchos")
    assert r.status_code == 200 and all(x["nombre"] in r.text for x in RANCHOS)
    assert "buscar-rancho" in r.text
    csrf = cliente.cookies[panel.CSRF]
    r = cliente.post("/panel/rancho-activo", data={"csrf": csrf, "rancho_id": str(R2)})
    assert "<strong>Rancho Dos</strong>" in r.text
    assert "<strong>Rancho Dos</strong>" in cliente.get("/panel/ranchos").text


def test_cabecera_vive_en_base_y_no_en_login(cliente):
    # CA-03.2: la cabecera es del layout común; el login no la muestra.
    assert "Viendo el rancho" not in cliente.get("/panel/login").text
    entrar(cliente)
    assert "Viendo el rancho" in cliente.get("/panel/ranchos").text
    plantilla = panel.templates.env.loader.get_source(panel.templates.env, "ranchos.html")[0]
    assert "<header" not in plantilla


def test_cambiar_rancho_regresa_a_la_pantalla_de_origen(cliente):
    entrar(cliente)
    csrf = cliente.cookies[panel.CSRF]
    datos = {"csrf": csrf, "rancho_id": str(R3), "volver": "/panel/bitacora"}
    r = cliente.post("/panel/rancho-activo", data=datos, follow_redirects=False)
    assert r.status_code == 303 and r.headers["location"] == "/panel/bitacora"
    # Una URL externa nunca se usa como destino.
    datos["volver"] = "https://malicioso.example/panel/"
    r = cliente.post("/panel/rancho-activo", data=datos, follow_redirects=False)
    assert r.headers["location"] == "/panel/ranchos"


@pytest.mark.parametrize("rol, visible", [("tecnico", True), ("admin", True), ("veterinario", False)])
def test_enlace_alta_atrasada_solo_para_autoridad_del_rancho(cliente, monkeypatch, rol, visible):
    # HU-30: misma regla que puede_corregir (fn_es_autoridad): admin o técnico de esa asociación.
    otra = UUID("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
    ranchos = [{**RANCHOS[0], "asociacion_id": A}, {**RANCHOS[1], "asociacion_id": otra}]
    monkeypatch.setattr(panel, "contexto_asociacion",
                        lambda uid: ([{**ASOC[0], "rol": rol}], ranchos))
    entrar(cliente)
    assert ("Registrar un parto atrasado" in cliente.get("/panel/ranchos").text) is visible
    # Con un rancho de otra asociación activo, el enlace no aparece aunque sea técnico.
    csrf = cliente.cookies[panel.CSRF]
    r = cliente.post("/panel/rancho-activo", data={"csrf": csrf, "rancho_id": str(R2)})
    assert "Registrar un parto atrasado" not in r.text


def test_no_autenticado_y_csrf(cliente):
    assert cliente.get("/panel/ranchos", follow_redirects=False).status_code == 303
    assert cliente.post("/panel/login", data={}).status_code == 403
    entrar(cliente)
    assert cliente.post("/panel/rancho-activo", data={"rancho_id": str(R2)}).status_code == 403


def test_rancho_ajeno(cliente):
    entrar(cliente)
    csrf = cliente.cookies[panel.CSRF]
    r = cliente.post("/panel/rancho-activo", data={"csrf": csrf, "rancho_id": str(A)})
    assert r.status_code == 404
    assert "<strong>Rancho Uno</strong>" in cliente.get("/panel/ranchos").text


def test_no_asociacion(cliente, monkeypatch):
    def denegar(uid):
        raise HTTPException(403, panel.SOLO_ASOCIACION)
    monkeypatch.setattr(panel, "contexto_asociacion", denegar)
    assert entrar(cliente).status_code == 403
    assert panel.TOKEN not in cliente.cookies


def test_asociacion_sin_ranchos(cliente, monkeypatch):
    monkeypatch.setattr(panel, "contexto_asociacion", lambda uid: (ASOC, []))
    entrar(cliente)
    r = cliente.get("/panel/ranchos")
    assert "Sin rancho activo" in r.text and "Dar de alta un rancho" in r.text


def test_alta_envia_contrato_api_y_no_expone_password(cliente, monkeypatch):
    entrar(cliente)
    recibido = {}

    # Sustituimos solo el acceso a BD y el servicio de transacción existente.
    # La petición ASGI atraviesa el router real y valida RanchoCrear y JWT.
    class Result:
        def __init__(self, params):
            self.params = params

        def scalars(self):
            return self

        def all(self):
            return [A]

        def first(self):
            return None

        def scalar_one(self):
            return R3

        def mappings(self):
            return self

        def one(self):
            p = self.params
            return {"id": R3, "asociacion_id": A, "nombre": p["n"], "domicilio": p["d"],
                    "municipio": p["m"], "estado_mx": p["e"], "clave_upp": p["u"]}

    class Conn:
        def execute(self, stmt, params=None):
            if "INSERT INTO usuario" in str(stmt):
                recibido.update(params)
            return Result(params)

    app.dependency_overrides[get_db_usuario] = lambda: Conn()
    monkeypatch.setattr(ranchos, "hashear_password", lambda p: "hash-prueba")
    try:
        datos = {"csrf": cliente.cookies[panel.CSRF], "asociacion_id": str(A),
                 "nombre": "Rancho Nuevo", "domicilio": "Camino 123", "estado_mx": "Jalisco",
                 "productor_nombre": "Productor Prueba", "email": "nuevo@prueba.mx",
                 "password": "Clave1234"}
        r = cliente.post("/panel/ranchos", data=datos, follow_redirects=False)
        assert r.status_code == 303 and r.headers["location"].endswith("alta=ok")
        assert recibido["e"] == "nuevo@prueba.mx" and recibido["h"] == "hash-prueba"
        assert "Clave1234" not in r.text
    finally:
        app.dependency_overrides.pop(get_db_usuario, None)


def test_logout(cliente):
    entrar(cliente)
    csrf = cliente.cookies[panel.CSRF]
    r = cliente.post("/panel/logout", data={"csrf": csrf}, follow_redirects=False)
    assert r.status_code == 303 and panel.TOKEN not in cliente.cookies


# ---------- Contra la BD (aislamiento real en el servidor) ----------

def rancho_de(aso, nombre):
    """Rancho creado por la API de HU-09, ligado a la asociación del técnico."""
    cuerpo = {
        "nombre": nombre,
        "domicilio": "Camino a la presa s/n",
        "propietario": {"nombre": "Productor", "email": f"prod-{sufijo()}@prueba.mx",
                        "password": PASSWORD},
    }
    r = client.post("/ranchos", json=cuerpo, headers=encabezados(aso["email"]))
    assert r.status_code == 201, r.text
    return r.json()["id"]


@bd
def test_tecnico_solo_ve_los_ranchos_de_su_asociacion():
    aso_a, aso_b = crear_asociacion_con_tecnico(), crear_asociacion_con_tecnico()
    propio = f"Rancho Propio {sufijo()}"
    ajeno = f"Rancho Ajeno {sufijo()}"
    rancho_de(aso_a, propio)
    id_ajeno = rancho_de(aso_b, ajeno)

    with TestClient(app) as c:
        assert entrar(c, aso_a["email"], PASSWORD).status_code == 303
        r = c.get("/panel/ranchos")
        assert r.status_code == 200
        assert propio in r.text and ajeno not in r.text
        # Tampoco puede elegirlo a mano como rancho activo.
        datos = {"csrf": c.cookies[panel.CSRF], "rancho_id": id_ajeno}
        assert c.post("/panel/rancho-activo", data=datos).status_code == 404


@bd
def test_productor_y_encargado_no_pueden_entrar_al_panel():
    prod = crear_rancho_con_productor()
    _, email_encargado = crear_encargado_directo(prod["rancho_id"])

    for email in (prod["email"], email_encargado):
        with TestClient(app) as c:
            r = entrar(c, email, PASSWORD)
            assert r.status_code == 403 and panel.SOLO_ASOCIACION in r.text
            assert panel.TOKEN not in c.cookies
            assert c.get("/panel/ranchos", follow_redirects=False).status_code == 303


@bd
def test_alta_desde_el_panel_crea_rancho_y_el_productor_puede_entrar():
    aso = crear_asociacion_con_tecnico()
    nombre = f"Rancho Panel {sufijo()}"
    email = f"nuevo-{sufijo()}@prueba.mx"

    with TestClient(app) as c:
        assert entrar(c, aso["email"], PASSWORD).status_code == 303
        datos = {"csrf": c.cookies[panel.CSRF], "asociacion_id": aso["asociacion_id"],
                 "nombre": nombre, "domicilio": "Camino 123", "estado_mx": "Jalisco",
                 "productor_nombre": "Productor Nuevo", "email": email, "password": PASSWORD}
        r = c.post("/panel/ranchos", data=datos, follow_redirects=False)
        assert r.status_code == 303 and r.headers["location"].endswith("alta=ok")
        assert nombre in c.get("/panel/ranchos").text

    r = client.post("/auth/login", json={"email": email, "password": PASSWORD})
    assert r.status_code == 200, r.text
