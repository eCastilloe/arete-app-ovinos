"""HU-49 · "Generar Sábana" en el panel de la Asociación, sobre GET /ranchos/{id}/sabana (HU-48).

Router y plantillas reales; la API se sustituye para no depender de la BD.
"""
import re
from datetime import timedelta
from uuid import UUID

import httpx
import pytest
from fastapi import HTTPException
from fastapi.testclient import TestClient

from app.main import app
from app.routers import panel
from app.seguridad import _crear_token, crear_access_token

UID = "11111111-1111-1111-1111-111111111111"
R1 = "aaaaaaaa-0000-0000-0000-000000000001"
R2 = "aaaaaaaa-0000-0000-0000-000000000002"
ASOC = [{"id": UUID(UID), "nombre": "Asociación de prueba", "rol": "tecnico"}]
RANCHOS = [{"id": UUID(R1), "nombre": "Rancho Uno", "municipio": None, "estado_mx": "Jalisco", "asociacion_id": UUID(UID)},
           {"id": UUID(R2), "nombre": "Rancho Dos", "municipio": None, "estado_mx": "Jalisco", "asociacion_id": UUID(UID)}]
XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"


@pytest.fixture
def client(monkeypatch):
    monkeypatch.setattr(panel, "contexto_asociacion", lambda uid: (ASOC, RANCHOS))
    calls = []
    respuesta = {"status": 200, "body": b"PK\x03\x04xlsx", "nombre": "Sabana_Rancho_Dos_2026-12-01.xlsx"}

    async def fake_api(request, method, path, **kwargs):
        calls.append((method, path, kwargs))
        if respuesta["status"] != 200:
            return httpx.Response(respuesta["status"], json={"detail": "Sin permiso"})
        return httpx.Response(200, content=respuesta["body"], headers={
            "content-type": XLSX,
            "content-disposition": f"attachment; filename*=UTF-8''{respuesta['nombre']}"})

    monkeypatch.setattr(panel, "api", fake_api)
    with TestClient(app) as c:
        c.cookies.set(panel.TOKEN, crear_access_token(UID), domain="testserver.local", path="/panel")
        c.cookies.set(panel.ACTIVO, R2, domain="testserver.local", path="/panel")
        c.calls, c.respuesta = calls, respuesta
        yield c


def campos(html):
    return {n: re.search(f'name="{n}" value="([^"]*)"', html).group(1) for n in ("csrf", "context_key")}


def test_sin_sesion_va_al_login():
    with TestClient(app) as c:
        r = c.get("/panel/sabana", follow_redirects=False)
    assert r.status_code == 303 and r.headers["location"] == "/panel/login"


def test_formulario_muestra_el_rancho_activo(client):
    r = client.get("/panel/sabana")
    assert r.status_code == 200
    assert "Viendo el rancho <strong>Rancho Dos</strong>" in r.text
    assert 'type="date" name="born_from"' in r.text and 'name="include_inactive"' in r.text
    assert campos(r.text)["csrf"]
    assert not client.calls  # abrir el formulario no exporta nada


def test_descarga_la_sabana_del_rancho_activo_con_filtros(client):  # CA: respeta el rancho activo
    form = campos(client.get("/panel/sabana").text)
    r = client.post("/panel/sabana", data={**form, "born_from": "2026-06-01", "born_to": "2026-06-30",
                                           "include_inactive": "on"})
    assert r.status_code == 200, r.text
    assert r.headers["content-type"].startswith(XLSX)
    assert r.content.startswith(b"PK")
    assert "Sabana_Rancho_Dos_2026-12-01.xlsx" in r.headers["content-disposition"]
    method, path, kwargs = client.calls[-1]
    assert (method, path) == ("GET", f"/ranchos/{R2}/sabana")
    assert kwargs["params"] == {"desde": "2026-06-01", "hasta": "2026-06-30", "incluir_bajas": "true"}
    assert kwargs["headers"]["Authorization"].startswith("Bearer ")


def test_sin_fechas_no_manda_filtros(client):
    form = campos(client.get("/panel/sabana").text)
    client.post("/panel/sabana", data=form)
    assert client.calls[-1][2]["params"] == {"incluir_bajas": "false"}


def test_csrf_invalido_no_exporta(client):
    form = campos(client.get("/panel/sabana").text)
    r = client.post("/panel/sabana", data={**form, "csrf": "otro"})
    assert r.status_code == 403
    assert not client.calls


def test_formulario_viejo_no_exporta_otro_rancho(client):
    form = campos(client.get("/panel/sabana").text)  # abierto con Rancho Dos
    client.cookies.set(panel.ACTIVO, R1, domain="testserver.local", path="/panel")
    r = client.post("/panel/sabana", data=form)
    assert r.status_code == 409
    assert "Cambió la sesión o el rancho" in r.text
    assert not client.calls


def test_fechas_invertidas_se_explican_sin_llamar_a_la_api(client):
    form = campos(client.get("/panel/sabana").text)
    r = client.post("/panel/sabana", data={**form, "born_from": "2026-07-01", "born_to": "2026-06-01"})
    assert r.status_code == 400
    assert "La fecha final debe ser igual o posterior a la inicial." in r.text
    assert 'value="2026-07-01"' in r.text  # conserva lo que escribió
    assert not client.calls


@pytest.mark.parametrize("status, texto", [
    (403, "No tienes permiso para exportar la Sábana de este rancho."),
    (404, "No se encontró el rancho o ya no tienes acceso."),
    (500, "No se pudo generar la Sábana. Inténtalo de nuevo."),
])
def test_errores_de_la_api_se_explican_y_no_descargan(client, status, texto):
    client.respuesta["status"] = status
    form = campos(client.get("/panel/sabana").text)
    r = client.post("/panel/sabana", data=form)
    assert r.status_code == (status if status in (403, 404) else 503)
    assert texto in r.text
    assert not r.headers["content-type"].startswith(XLSX)


def test_errores_en_json_para_el_script_del_formulario(client):
    client.respuesta["status"] = 403
    form = campos(client.get("/panel/sabana").text)
    r = client.post("/panel/sabana", data=form, headers={"Accept": "application/json"})
    assert r.status_code == 403
    assert r.json() == {"message": "No tienes permiso para exportar la Sábana de este rancho."}
    assert r.headers["cache-control"] == "no-store"


def assert_cookies_eliminadas(response):
    cookies = response.headers.get_list("set-cookie")
    for name in (panel.TOKEN, panel.ACTIVO, panel.CSRF):
        assert any(value.startswith(f'{name}="";') and "Max-Age=0" in value and "Path=/panel" in value
                   for value in cookies)


@pytest.mark.parametrize("accept", ["text/html", "application/json"])
@pytest.mark.parametrize("token", [None, "token-invalido", "vencido"])
def test_post_sin_sesion_limpia_cookies_y_no_devuelve_excel(client, accept, token):
    form = campos(client.get("/panel/sabana").text)
    if token is None:
        client.cookies.delete(panel.TOKEN, domain="testserver.local", path="/panel")
    else:
        if token == "vencido":
            token = _crear_token(UID, "access", timedelta(seconds=-1))
        client.cookies.set(panel.TOKEN, token, domain="testserver.local", path="/panel")
    r = client.post("/panel/sabana", data=form, headers={"Accept": accept}, follow_redirects=False)
    if accept == "application/json":
        assert r.status_code == 401
        assert r.json() == {"message": "Tu sesión venció. Vuelve a iniciar sesión."}
        assert "location" not in r.headers
    else:
        assert r.status_code == 303 and r.headers["location"] == "/panel/login"
    assert r.headers["cache-control"] == "no-store"
    assert_cookies_eliminadas(r)
    assert not client.calls


@pytest.mark.parametrize("accept", ["text/html", "application/json"])
def test_401_api_limpia_la_sesion_y_dirige_a_login(client, accept):
    form = campos(client.get("/panel/sabana").text)
    client.respuesta["status"] = 401
    r = client.post("/panel/sabana", data=form, headers={"Accept": accept}, follow_redirects=False)
    assert r.status_code == (401 if accept == "application/json" else 303)
    if accept == "application/json":
        assert r.json() == {"message": "Tu sesión venció. Vuelve a iniciar sesión."}
    else:
        assert r.headers["location"] == "/panel/login"
    assert r.headers["cache-control"] == "no-store"
    assert_cookies_eliminadas(r)


@pytest.mark.parametrize("accept", ["text/html", "application/json"])
def test_csrf_invalido_conserva_valores_y_muestra_error_util(client, accept):
    form = campos(client.get("/panel/sabana").text)
    r = client.post("/panel/sabana", data={**form, "csrf": "anterior", "born_from": "2026-06-01",
                                           "born_to": "2026-06-30", "include_inactive": "on"},
                    headers={"Accept": accept})
    assert r.status_code == 403
    if accept == "application/json":
        assert r.json() == {"message": "Solicitud inválida. Recarga la página."}
    else:
        assert "Solicitud inválida. Recarga la página." in r.text
        assert 'value="2026-06-01"' in r.text and 'value="2026-06-30"' in r.text
        assert 'name="include_inactive" checked' in r.text
    assert r.headers["cache-control"] == "no-store"
    assert not client.calls
    assert client.cookies.get(panel.TOKEN)


def test_contexto_descarga_devuelve_solo_hash_sin_token_y_no_exporta(client):
    form = campos(client.get("/panel/sabana").text)
    r = client.get("/panel/sabana/contexto", headers={"Accept": "application/json"})
    assert r.status_code == 200
    assert r.json() == {"context_key": form["context_key"]}
    assert re.fullmatch("[a-f0-9]{64}", r.json()["context_key"])
    assert client.cookies.get(panel.TOKEN) not in r.text
    assert r.headers["cache-control"] == "no-store"
    assert not client.calls


def test_contexto_descarga_detecta_cookie_nueva_de_otro_rancho(client):
    original = campos(client.get("/panel/sabana").text)["context_key"]
    client.cookies.set(panel.ACTIVO, R1, domain="testserver.local", path="/panel")
    r = client.get("/panel/sabana/contexto", headers={"Accept": "application/json"})
    assert r.status_code == 200 and r.json()["context_key"] != original
    assert not client.calls


def test_contexto_descarga_sin_sesion_devuelve_401_y_limpia_cookies():
    with TestClient(app) as c:
        r = c.get("/panel/sabana/contexto", headers={"Accept": "application/json"}, follow_redirects=False)
    assert r.status_code == 401
    assert r.json() == {"message": "Tu sesión venció. Vuelve a iniciar sesión."}
    assert_cookies_eliminadas(r)


def test_sesion_revocada_durante_generacion_no_entrega_archivo(client, monkeypatch):
    form = campos(client.get("/panel/sabana").text)

    async def api_revoca(*args, **kwargs):
        def sin_sesion(uid):
            raise HTTPException(401, "Sesión revocada")
        monkeypatch.setattr(panel, "contexto_asociacion", sin_sesion)
        return httpx.Response(200, content=client.respuesta["body"], headers={
            "content-type": XLSX, "content-disposition": "attachment; filename*=UTF-8''Sabana.xlsx"})

    monkeypatch.setattr(panel, "api", api_revoca)
    r = client.post("/panel/sabana", data=form, headers={"Accept": "application/json"})
    assert r.status_code == 401 and "content-disposition" not in r.headers
    assert_cookies_eliminadas(r)
