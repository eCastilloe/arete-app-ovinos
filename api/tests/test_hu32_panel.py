"""Integración del router y layout reales con transporte/BD sustituidos, sin RLS real."""
from datetime import date, datetime, timedelta, timezone
from urllib.parse import parse_qs, urlsplit
from uuid import UUID

import httpx
import pytest
from fastapi import HTTPException
from fastapi.testclient import TestClient

from app.main import app
from app.routers import panel, panel_hu32
from app.seguridad import crear_access_token
from tests.fixtures.hu32.data import RANCHES, audit_page, expected_births


UID = "11111111-1111-1111-1111-111111111111"
ASOC = [{"id": UUID(UID), "nombre": "Asociación de prueba", "rol": "tecnico"}]
RANCH_ROWS = [{"id": UUID(r["id"]), "nombre": r["name"], "municipio": None,
               "estado_mx": "Jalisco"} for r in RANCHES.values()]
AUDIT_URL = f"/panel/partos/{RANCHES['a']['birth_id']}/bitacora"
ORIGIN = "https://hu32-prueba.supabase.co"


@pytest.fixture
def client(monkeypatch):
    monkeypatch.setattr(panel, "contexto_asociacion", lambda uid: (ASOC, RANCH_ROWS))
    monkeypatch.setattr(panel_hu32.settings, "supabase_url", ORIGIN)
    calls = []

    async def fake_api(request, method, path, **kwargs):
        calls.append((method, path, kwargs))
        assert method == "GET"
        assert kwargs["headers"]["Authorization"].startswith("Bearer ")
        parsed = urlsplit(path)
        query = parse_qs(parsed.query)
        if parsed.path == "/auth/yo":
            return httpx.Response(200, json={"ranchos": [
                {"rancho_id": ranch["id"], "puede_corregir": True}
                for ranch in RANCHES.values()]})
        for key, ranch in RANCHES.items():
            if parsed.path == f"/partos/{ranch['birth_id']}/bitacora":
                return httpx.Response(200, json=audit_page(
                    key, offset=int(query["desplazamiento"][0]), limit=int(query["limite"][0])))
            if parsed.path == f"/ranchos/{ranch['id']}/partos-esperados":
                return httpx.Response(200, json=expected_births(key))
            if parsed.path == f"/ranchos/{ranch['id']}/partos":
                return httpx.Response(200, json=[{
                    "id": ranch["birth_id"], "madre_id": ranch["mother_id"],
                    "madre_folio": ranch["folio"], "fecha_parto": "2026-11-12",
                    "tipo_parto": "gemelar", "crias_nacidas": 2, "crias_vivas": 2,
                    "estado": "corregido", "alta_extemporanea": True,
                }])
        if parsed.path.startswith("/fotos/"):
            photo_id = parsed.path.split("/")[2]
            return httpx.Response(200, json={"foto_id": photo_id,
                "url": f"{ORIGIN}/storage/v1/object/sign/evidencias/foto.jpg?token=firma-de-prueba",
                "vence_en": (datetime.now(timezone.utc) + timedelta(minutes=5)).isoformat()})
        raise AssertionError(f"Ruta inesperada: {path}")

    monkeypatch.setattr(panel, "api", fake_api)
    with TestClient(app) as c:
        token = crear_access_token(UID)
        c.cookies.set(panel.TOKEN, token, domain="testserver.local", path="/panel")
        c.calls = calls
        c.token = token
        yield c


def test_birth_list_links_to_audit_in_active_ranch(client):
    response = client.get("/panel/partos?rancho_id=otro-rancho&tamano=1")
    assert response.status_code == 200
    assert f'href="{AUDIT_URL}"' in response.text
    assert "Alta extemporánea" in response.text and "Corregido" in response.text
    assert client.calls[0][1] == f"/ranchos/{RANCHES['a']['id']}/partos?pagina=1&tamano=1"
    assert "pagina=2&amp;tamano=1" in response.text
    assert client.token not in response.text


def test_real_layout_pagination_and_photo_policy(client):
    response = client.get(AUDIT_URL + "?limite=1")
    assert response.status_code == 200
    assert response.text.count("Viendo el rancho") == 1
    assert 'action="/panel/rancho-activo"' in response.text
    assert 'name="csrf"' in response.text
    assert 'desplazamiento=1&amp;limite=1' in response.text
    assert "Mostrando 1–1 de 2" in response.text
    assert "Retirada del registro; original conservado" in response.text
    assert 'src="https://hu32-prueba.supabase.co/' in response.text
    assert response.headers["cache-control"] == "no-store"
    assert response.headers["referrer-policy"] == "no-referrer"
    csp = response.headers["content-security-policy"]
    assert f"img-src 'self' {ORIGIN}" in csp and "*" not in csp
    assert client.token not in response.text
    cookies = response.headers.get_list("set-cookie")
    assert cookies and all("HttpOnly" in cookie and "SameSite=strict" in cookie for cookie in cookies)
    next_page = client.get(AUDIT_URL + "?limite=1&desplazamiento=1")
    assert "Mostrando 2–2 de 2" in next_page.text
    assert 'desplazamiento=0&amp;limite=1' in next_page.text


def test_ranch_switch_uses_existing_csrf_and_rejects_old_birth(client):
    client.get(AUDIT_URL)
    assert client.post("/panel/rancho-activo", data={"rancho_id": RANCHES["b"]["id"]}).status_code == 403
    response = client.post("/panel/rancho-activo", data={
        "csrf": client.cookies[panel.CSRF], "rancho_id": RANCHES["b"]["id"], "volver": AUDIT_URL,
    }, follow_redirects=False)
    assert response.status_code == 303 and response.headers["location"] == AUDIT_URL
    old_birth = client.get(AUDIT_URL)
    assert old_birth.status_code == 404
    assert 'class="hu32-entry"' not in old_birth.text
    assert "La Esperanza" in old_birth.text
    new_list = client.get("/panel/partos")
    assert any(f"/ranchos/{RANCHES['b']['id']}/partos?" in path for _, path, _ in client.calls)
    assert RANCHES["a"]["birth_id"] not in new_list.text


@pytest.mark.parametrize("status", [401, 403, 404, 500])
def test_api_error_hides_data_and_401_closes_session(client, monkeypatch, status):
    async def failure(*args, **kwargs):
        return httpx.Response(status, json={"detalle": "dato-interno-no-publicar"})
    monkeypatch.setattr(panel, "api", failure)
    response = client.get(AUDIT_URL, follow_redirects=False)
    assert "dato-interno-no-publicar" not in response.text
    assert 'class="hu32-entry"' not in response.text
    if status == 401:
        assert response.status_code == 303 and response.headers["location"] == "/panel/login"
        assert panel.TOKEN not in client.cookies
    else:
        assert response.status_code == (status if status != 500 else 503)


@pytest.mark.parametrize("path", ["/panel/partos", AUDIT_URL, "/panel/partos-esperados"])
def test_missing_or_revoked_session_cannot_query(client, monkeypatch, path):
    client.cookies.clear()
    assert client.get(path, follow_redirects=False).headers["location"] == "/panel/login"
    assert not client.calls
    client.cookies.set(panel.TOKEN, crear_access_token(UID), domain="testserver.local", path="/panel")
    def deny(uid):
        raise HTTPException(403, panel.SOLO_ASOCIACION)
    monkeypatch.setattr(panel, "contexto_asociacion", deny)
    assert client.get(path, follow_redirects=False).headers["location"] == "/panel/login"
    assert not client.calls


def test_expected_births_api_is_detected_in_the_real_app():
    # FastAPI 0.163 ya no lista en app.routes las rutas de los routers incluidos; con HU-37
    # en main, el panel debe detectar /ranchos/{rancho_id}/partos-esperados.
    class Request:
        pass
    request = Request()
    request.app = app
    assert panel_hu32.expected_available(request)


def test_missing_hu37_is_unavailable_not_an_empty_success(client, monkeypatch):
    monkeypatch.setattr(panel_hu32, "expected_available", lambda request: False)
    response = client.get("/panel/partos-esperados")
    assert response.status_code == 503
    assert "todavía no está disponible" in response.text
    assert "No hay partos esperados" not in response.text
    assert not client.calls


def test_expected_uses_mexico_server_date_ignoring_client_query(client, monkeypatch):
    class ServerClock:
        @staticmethod
        def now(zone):
            # UTC ya es 30 nov, pero en México aún es 29 nov.
            return datetime(2026, 11, 30, 1, 0, tzinfo=timezone.utc).astimezone(zone)
    monkeypatch.setattr(panel_hu32, "datetime", ServerClock)
    monkeypatch.setattr(panel_hu32, "expected_available", lambda request: True)
    response = client.get("/panel/partos-esperados?today=2099-01-01&rancho_id=ajeno")
    assert response.status_code == 200
    assert "Del 29 nov 2026 al 5 dic 2026" in response.text
    assert "4 partos esperados" in response.text
    assert client.calls[-1][1] == f"/ranchos/{RANCHES['a']['id']}/partos-esperados"


@pytest.mark.parametrize("url", ["https://*.supabase.co", "https://user:password@x.supabase.co", "https://x.supabase.co/path", "http://x.supabase.co"])
def test_invalid_storage_origin_does_not_allow_external_images(client, monkeypatch, url):
    monkeypatch.setattr(panel_hu32.settings, "supabase_url", url)
    response = client.get(AUDIT_URL)
    assert response.status_code == 200
    assert '<img src="https://' not in response.text
    assert "img-src 'self' ;" in response.headers["content-security-policy"]


def test_session_without_ranch_shows_no_data(client, monkeypatch):
    monkeypatch.setattr(panel, "contexto_asociacion", lambda uid: (ASOC, []))
    response = client.get(AUDIT_URL)
    assert response.status_code == 404 and "Sin rancho activo" in response.text
    assert not client.calls


def test_expected_overdue_follows_authorized_ranch_and_server_date(client, monkeypatch):
    monkeypatch.setattr(panel_hu32, "server_date", lambda: date(2026, 11, 29))
    response = client.get("/panel/partos-esperados?today=2099-01-01&rancho_id=ajeno")
    assert response.status_code == 200
    assert "Vencidos sin parto" in response.text and '>122</strong>' in response.text
    assert '4 partos esperados' in response.text
    assert '>120</strong>' not in response.text  # Empieza después de los siete días.
    assert response.headers["cache-control"] == "no-store"
    assert client.token not in response.text
    changed = client.post("/panel/rancho-activo", data={
        "csrf": client.cookies[panel.CSRF], "rancho_id": RANCHES["b"]["id"],
        "volver": "/panel/partos-esperados",
    })
    assert changed.status_code == 200
    assert '>E-222</strong>' in changed.text and '>122</strong>' not in changed.text
    assert '>E-179</strong>' in changed.text and '>79</strong>' not in changed.text
    assert client.calls[-1][1] == f"/ranchos/{RANCHES['b']['id']}/partos-esperados"


@pytest.mark.parametrize("status", [401, 403, 503])
def test_expected_failure_never_keeps_weekly_or_overdue_data(client, monkeypatch, status):
    monkeypatch.setattr(panel_hu32, "server_date", lambda: date(2026, 11, 29))
    assert '>122</strong>' in client.get("/panel/partos-esperados").text

    async def failure(*args, **kwargs):
        return httpx.Response(status, json={"detail": "interno-no-publicar"})

    monkeypatch.setattr(panel, "api", failure)
    response = client.get("/panel/partos-esperados", follow_redirects=False)
    assert 'class="hu32-animal-tag"' not in response.text
    assert "interno-no-publicar" not in response.text
    if status == 401:
        assert response.status_code == 303
        assert response.headers["location"] == "/panel/login"
        assert panel.TOKEN not in client.cookies
    else:
        assert response.status_code == status


def test_expected_only_overdue_remains_visible_when_week_is_empty(client, monkeypatch):
    monkeypatch.setattr(panel_hu32, "server_date", lambda: date(2026, 11, 29))

    async def only_overdue(*args, **kwargs):
        return httpx.Response(200, json=[row for row in expected_births("a")
                                       if row["alerta"] == "vencido_sin_parto"])

    monkeypatch.setattr(panel, "api", only_overdue)
    response = client.get("/panel/partos-esperados")
    assert response.status_code == 200
    assert "No hay partos esperados para estas fechas" in response.text
    assert "Vencidos sin parto" in response.text and '>122</strong>' in response.text


def _pending_photo(monkeypatch, **fields):
    original = panel.api

    async def with_pending_photo(request, method, path, **kwargs):
        response = await original(request, method, path, **kwargs)
        if urlsplit(path).path == f"/ranchos/{RANCHES['a']['id']}/partos":
            return httpx.Response(200, json=[row | {"foto_pendiente": True} | fields for row in response.json()])
        return response
    monkeypatch.setattr(panel, "api", with_pending_photo)


def test_birth_from_the_app_says_the_phone_uploads_the_photo(client, monkeypatch):
    """HU-44: el parto capturado en la app sube su foto solo cuando el celular tiene señal."""
    _pending_photo(monkeypatch, alta_extemporanea=False, estado="registrado")
    response = client.get("/panel/partos")
    assert response.status_code == 200
    assert response.text.count("⚠ Foto pendiente de subir</span>") == 1
    assert "1 parto capturado en la app tiene la foto pendiente de subir" in response.text
    assert "Se sube sola cuando el celular que lo capturó tenga señal" in response.text
    assert "desde el panel" not in response.text


def test_late_birth_photo_does_not_upload_by_itself(client, monkeypatch):
    """HU-44: la foto de un alta extemporánea la sube el navegador del panel, no un celular."""
    _pending_photo(monkeypatch, alta_extemporanea=True)
    response = client.get("/panel/partos")
    assert response.status_code == 200
    assert response.text.count("⚠ Foto pendiente de subir desde el panel") == 1
    assert "1 alta extemporánea de esta página tiene la foto pendiente de subir desde el panel" in response.text
    assert "No se sube sola" in response.text
    assert "celular" not in response.text


def test_annulled_birth_is_not_marked(client, monkeypatch):
    _pending_photo(monkeypatch, alta_extemporanea=False, estado="anulado")
    response = client.get("/panel/partos")
    assert response.status_code == 200
    assert "Foto pendiente de subir" not in response.text
    assert "hu32-photo-pending-summary" not in response.text


def test_birth_list_without_pending_photo_has_no_mark(client):
    # La API anterior a HU-44 no manda el campo: se lee como foto ya subida.
    response = client.get("/panel/partos")
    assert response.status_code == 200
    assert "Foto pendiente de subir" not in response.text
    assert "hu32-photo-pending-summary" not in response.text
