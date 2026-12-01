"""Rutas reales del panel HU30 con API sustituida; no certifican RLS/Neon."""
from datetime import date, datetime, timedelta, timezone
from uuid import UUID

import httpx
import pytest
from fastapi import HTTPException
from fastapi.testclient import TestClient

from app.config import settings
from app.main import app
from app.routers import panel, panel_hu30
from app.seguridad import crear_access_token

RANCH = "00000000-0000-4000-8000-000000000030"
OTHER = "00000000-0000-4000-8000-000000000040"
MOTHER = "00000000-0000-4000-8000-000000000079"
BIRTH = "00000000-0000-4000-8000-000000000031"
CORRECTION = "00000000-0000-4000-8000-000000000032"
PHOTO = "00000000-0000-4000-8000-000000000033"
ORIGIN = "https://prueba.supabase.co"
PREFIX = "/panel/altas-extemporaneas"


def birth_payload():
    return {"id": BIRTH, "madre_id": MOTHER, "fecha_parto": "2026-10-10",
            "motivo": "Registro atrasado de prueba", "crias": [{"sexo": "H", "nacio_vivo": True}],
            "fotos": [{"id": PHOTO, "sha256": "a" * 64, "mime": "image/jpeg", "tamano_bytes": 123}]}


def photo_payload():
    return {"foto_id": PHOTO, "entidad": "correccion", "entidad_id": CORRECTION,
            "sha256": "a" * 64, "mime": "image/jpeg", "tamano_bytes": 123}


@pytest.fixture
def setup(monkeypatch):
    state = {"calls": [], "capability": True, "status": 200, "birth_ranch": RANCH,
             "url": ORIGIN + "/storage/v1/object/upload/sign/evidencias/foto?token=firma-prueba"}
    ranches = [{"id": UUID(r), "nombre": name} for r, name in [(RANCH, "Rancho Uno"), (OTHER, "Rancho Dos")]]
    monkeypatch.setattr(panel, "contexto_asociacion", lambda uid: ([{"rol": "tecnico"}], ranches))
    monkeypatch.setattr(settings, "supabase_url", ORIGIN)

    async def api(request, method, path, **kwargs):
        state["calls"].append((method, path, kwargs))
        assert kwargs["headers"]["Authorization"].startswith("Bearer ")
        if state["status"] != 200:
            return httpx.Response(state["status"], json={"detail": "error"})
        if path == "/auth/yo":
            return httpx.Response(200, json={"ranchos": [{"rancho_id": r, "puede_corregir": state["capability"]}
                                                      for r in [RANCH, OTHER]]})
        if path.endswith("/animales"):
            ranch = path.split("/")[2]
            return httpx.Response(200, json={"rancho_id": ranch, "total": 2, "items": [
                {"id": MOTHER, "rancho_id": ranch, "folio": "79", "nombre": "Lucera",
                 "sexo": "H", "situacion": "activo", "es_externo": False},
                {"id": OTHER, "rancho_id": ranch, "folio": "312", "sexo": "M", "situacion": "activo"}]})
        if path.endswith("/altas-extemporaneas") or path == f"/partos/{BIRTH}":
            return httpx.Response(201 if method == "POST" else 200, json={
                "id": BIRTH, "rancho_id": state["birth_ranch"], "alta_extemporanea": True,
                "correccion_origen_id": CORRECTION, "fotos": [{"id": PHOTO}],
                "fecha_parto": "2026-10-10", "crias_nacidas": 1, "madre_folio": "79"})
        if path == "/fotos/firma":
            return httpx.Response(200, json={"foto_id": PHOTO, "metodo": "PUT", "url_subida": state["url"],
                "encabezados": {"content-type": "image/jpeg"},
                "vence_en": (datetime.now(timezone.utc) + timedelta(hours=2)).isoformat()})
        if path == f"/fotos/{PHOTO}/confirmar":
            return httpx.Response(200, json={"foto_id": PHOTO, "estado_subida": "subida"})
        raise AssertionError(path)

    monkeypatch.setattr(panel, "api", api)
    with TestClient(app) as client:
        client.cookies.set(panel.TOKEN, crear_access_token("00000000-0000-4000-8000-000000000001"))
        client.cookies.set(panel.CSRF, "csrf-prueba")
        client.cookies.set(panel.ACTIVO, RANCH)
        yield client, state


def headers(ranch=RANCH):
    return {"X-CSRF-Token": "csrf-prueba", "X-Rancho-Id": ranch}


def test_real_form_has_shared_header_api_mothers_and_server_date(setup, monkeypatch):
    client, state = setup
    monkeypatch.setattr(panel_hu30, "hoy_jalisco", lambda: date(2026, 11, 30))
    response = client.get(PREFIX)
    assert response.status_code == 200
    assert "Cambiar rancho" in response.text and "Rancho Uno" in response.text
    assert "79 · Lucera" in response.text and '<option value="' + OTHER + '">312' not in response.text
    assert '"today": "2026-11-30"' in response.text
    assert '"correctionAvailable": false' in response.text
    assert 'src="/panel/static/hu30/panel.mjs"' in response.text
    assert client.cookies[panel.TOKEN] not in response.text
    assert response.headers["cache-control"] == "no-store"
    csp = response.headers["content-security-policy"]
    assert f"connect-src 'self' {ORIGIN}" in csp and f"img-src 'self' blob: {ORIGIN}" in csp
    assert "*" not in csp


def test_save_keeps_api_payload_and_server_ranch(setup):
    client, state = setup
    response = client.post(PREFIX + "/guardar", json=birth_payload(), headers=headers())
    assert response.status_code == 201
    method, path, sent = state["calls"][-1]
    assert (method, path) == ("POST", f"/ranchos/{RANCH}/altas-extemporaneas")
    assert sent["json"]["id"] == BIRTH and sent["json"]["motivo"] == "Registro atrasado de prueba"
    assert "rancho_id" not in sent["json"]
    assert response.headers["cache-control"] == "no-store"


@pytest.mark.parametrize("path,body", [("/guardar", birth_payload()),
    (f"/{BIRTH}/firma", photo_payload()), (f"/{BIRTH}/fotos/{PHOTO}/confirmar", None)])
def test_all_writes_reject_missing_csrf_before_api(setup, path, body):
    client, state = setup
    response = client.post(PREFIX + path, json=body)
    assert response.status_code == 403 and state["calls"] == []


def test_other_tab_ranch_change_rejects_old_form_without_write(setup):
    client, state = setup
    client.cookies.set(panel.ACTIVO, OTHER)
    response = client.post(PREFIX + "/guardar", json=birth_payload(), headers=headers())
    assert response.status_code == 409 and "Cambió el rancho" in response.text
    assert state["calls"] == []


def test_forged_ranch_rejected(setup):
    client, state = setup
    assert client.post(PREFIX + "/guardar", json=birth_payload(), headers=headers(OTHER)).status_code == 409
    assert state["calls"] == []


def test_revoked_capability_blocks_page_and_write(setup):
    client, state = setup
    state["capability"] = False
    response = client.get(PREFIX)
    assert response.status_code == 403 and "data-birth-form" not in response.text
    assert client.post(PREFIX + "/guardar", json=birth_payload(), headers=headers()).status_code == 403
    assert all(path == "/auth/yo" for _, path, _ in state["calls"])


@pytest.mark.parametrize("role", ["productor", "encargado"])
def test_non_association_is_rejected_in_server(setup, monkeypatch, role):
    client, state = setup
    def deny(uid):
        raise HTTPException(403, panel.SOLO_ASOCIACION)
    monkeypatch.setattr(panel, "contexto_asociacion", deny)
    assert client.get(PREFIX).status_code == 403
    assert client.post(PREFIX + "/guardar", json=birth_payload(), headers=headers()).status_code == 403
    assert state["calls"] == []


def test_missing_session_redirects_page_and_rejects_post(setup):
    client, state = setup
    client.cookies.delete(panel.TOKEN)
    response = client.get(PREFIX, follow_redirects=False)
    assert response.status_code == 303 and response.headers["location"] == "/panel/login"
    assert client.post(PREFIX + "/guardar", json=birth_payload(), headers=headers()).status_code == 401
    assert state["calls"] == []


def test_evidence_uses_real_photo_contract(setup):
    client, state = setup
    assert client.post(PREFIX + f"/{BIRTH}/firma", json=photo_payload(), headers=headers()).status_code == 200
    response = client.post(PREFIX + f"/{BIRTH}/fotos/{PHOTO}/confirmar", headers=headers())
    assert response.status_code == 200 and response.json()["estado_subida"] == "subida"
    assert [p for m, p, _ in state["calls"] if m == "POST"] == ["/fotos/firma", f"/fotos/{PHOTO}/confirmar"]


@pytest.mark.parametrize("changed", ["ranch", "photo", "correction", "entity"])
def test_evidence_is_bound_to_active_ranch_birth_and_photo(setup, changed):
    client, state = setup
    body = photo_payload()
    if changed == "ranch": state["birth_ranch"] = OTHER
    if changed == "photo": body["foto_id"] = OTHER
    if changed == "correction": body["entidad_id"] = OTHER
    if changed == "entity": body["entidad"] = "animal"
    assert client.post(PREFIX + f"/{BIRTH}/firma", json=body, headers=headers()).status_code == 404
    assert not any(m == "POST" for m, _, _ in state["calls"])


@pytest.mark.parametrize("url", ["https://evil.example/photo", "http://prueba.supabase.co/photo",
    "https://prueba.supabase.co.evil.example/photo", "https://user@prueba.supabase.co/photo"])
def test_signed_url_must_match_storage_origin(setup, url):
    client, state = setup
    state["url"] = url
    response = client.post(PREFIX + f"/{BIRTH}/firma", json=photo_payload(), headers=headers())
    assert response.status_code == 502 and url not in response.text


@pytest.mark.parametrize("code", [401, 403, 404, 503])
def test_api_errors_do_not_render_form(setup, code):
    client, state = setup
    state["status"] = code
    response = client.get(PREFIX, follow_redirects=False)
    assert response.status_code == (303 if code == 401 else code)
    assert "data-birth-form" not in response.text


def test_validation_rejects_missing_photo_or_short_reason(setup):
    client, state = setup
    body = birth_payload()
    body["fotos"] = []
    assert client.post(PREFIX + "/guardar", json=body, headers=headers()).status_code == 422
    body = birth_payload()
    body["motivo"] = " corto "
    assert client.post(PREFIX + "/guardar", json=body, headers=headers()).status_code == 422
    assert state["calls"] == []


@pytest.mark.parametrize("path,body", [("/guardar", birth_payload()),
    (f"/{BIRTH}/firma", photo_payload()), (f"/{BIRTH}/fotos/{PHOTO}/confirmar", None)])
@pytest.mark.parametrize("expired_at", ["session", "auth_yo"])
def test_expired_session_clears_all_panel_cookies(setup, path, body, expired_at):
    client, state = setup
    if expired_at == "session":
        client.cookies.set(panel.TOKEN, "token-no-valido")
    else:
        state["status"] = 401
    response = client.post(PREFIX + path, json=body, headers=headers())
    assert response.status_code == 401
    cookies = response.headers.get_list("set-cookie")
    assert all(any(name in cookie and "Max-Age=0" in cookie for cookie in cookies)
               for name in (panel.TOKEN, panel.ACTIVO, panel.CSRF))
    assert response.headers["cache-control"] == "no-store"


def test_forbidden_page_keeps_shared_header(setup):
    client, state = setup
    state["capability"] = False
    response = client.get(PREFIX)
    assert response.status_code == 403
    assert "No se puede abrir el formulario" in response.text
    assert "Cambiar rancho" in response.text and "Rancho Uno" in response.text
    assert [call[1] for call in state["calls"]] == ["/auth/yo"]
