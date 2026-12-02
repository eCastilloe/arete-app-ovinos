"""HU-30: contratos/rutas reales con API sustituida, sin afirmar RLS ni Supabase real."""
from copy import deepcopy
from datetime import datetime, timedelta, timezone
from uuid import UUID

import httpx
import pytest
from fastapi import HTTPException
from fastapi.testclient import TestClient

from app.config import settings
from app.main import app
from app.routers import panel
from app.schemas.parto import CriaSalida
from app.seguridad import crear_access_token

RANCH = "00000000-0000-4000-8000-000000000030"
OTHER = "00000000-0000-4000-8000-000000000040"
MOTHER = "00000000-0000-4000-8000-000000000079"
BIRTH = "00000000-0000-4000-8000-000000000031"
CORRECTION = "00000000-0000-4000-8000-000000000032"
PHOTO = "00000000-0000-4000-8000-000000000033"
ORIGIN = "https://prueba.supabase.co"
BASE = "/panel/correcciones"
FORM = BASE + f"/partos/{BIRTH}"
STATUS = BASE + f"/{CORRECTION}"
TIMESTAMP = "2026-11-30T12:00:00Z"


def birth_data():
    return {"id": BIRTH, "rancho_id": RANCH, "madre_id": MOTHER,
            "madre_folio": "79", "fecha_parto": "2026-10-10", "tipo_parto": "gemelar",
            "crias_nacidas": 2, "crias_vivas": 1, "estado": "bloqueado",
            "alta_extemporanea": False, "evento_reproductivo_id": None,
            "correccion_origen_id": None, "bloqueado": True, "resumen": "1 cría viva",
            "crias": [
                {"orden": 1, "sexo": "H", "nacio_vivo": True, "peso_nacimiento_kg": 3.4,
                 "cria_id": OTHER, "folio": "79-1", "observaciones": "Revisar toma de calostro"},
                {"orden": 3, "sexo": "M", "nacio_vivo": False, "peso_nacimiento_kg": None,
                 "cria_id": None, "folio": None, "observaciones": None}], "fotos": []}


def correction_data():
    return {"id": CORRECTION, "rancho_id": RANCH, "parto_id": BIRTH,
            "tipo": "correccion_datos", "estado": "solicitada", "motivo": "Error de captura de peso",
            "datos_antes": {"parto": birth_data(), "crias": birth_data()["crias"]},
            "datos_propuestos": {"fecha_parto": "2026-10-11"}, "datos_despues": None,
            "solicitada_por": OTHER, "solicitada_en": TIMESTAMP,
            "resuelta_por": None, "resuelta_en": None, "comentario_resolucion": None,
            "aplicada_en": None,
            "fotos": [{"id": PHOTO, "mime": "image/jpeg", "estado_subida": "pendiente"}]}


def request_payload():
    return {"motivo": "Error de captura de peso", "fecha_parto": "2026-10-11",
            "fotos": [{"id": PHOTO, "sha256": "a" * 64, "mime": "image/jpeg", "tamano_bytes": 123}]}


def signature_payload():
    return {"foto_id": PHOTO, "entidad": "correccion", "entidad_id": CORRECTION,
            "sha256": "a" * 64, "mime": "image/jpeg", "tamano_bytes": 123}


def headers(ranch=RANCH):
    return {"X-CSRF-Token": "csrf-prueba", "X-Rancho-Id": ranch}


@pytest.fixture
def setup(monkeypatch):
    state = {"calls": [], "capability": True, "birth": birth_data(), "correction": correction_data(),
             "current_mother_active": True, "other_mother_ranch": False, "error": None,
             "wrong_result": None, "url": ORIGIN + "/storage/v1/object/upload/sign/evidencias/foto?token=prueba"}
    ranches = [{"id": UUID(r), "nombre": name} for r, name in [(RANCH, "Rancho Uno"), (OTHER, "Rancho Dos")]]
    monkeypatch.setattr(panel, "contexto_asociacion", lambda uid: ([{"rol": "tecnico"}], ranches))
    monkeypatch.setattr(settings, "supabase_url", ORIGIN)

    async def api(request, method, path, **kwargs):
        state["calls"].append((method, path, kwargs))
        assert kwargs["headers"]["Authorization"].startswith("Bearer ")
        if state["error"] and (method, path) == state["error"][:2]:
            return httpx.Response(state["error"][2], json=state["error"][3])
        if path == "/auth/yo":
            return httpx.Response(200, json={"ranchos": [{"rancho_id": RANCH,
                                                          "puede_corregir": state["capability"]}]})
        if path.endswith("/animales"):
            items = [{"id": MOTHER, "rancho_id": RANCH, "folio": "79", "sexo": "H",
                      "situacion": "activo", "es_externo": False}] if state["current_mother_active"] else []
            return httpx.Response(200, json={"rancho_id": RANCH, "total": len(items), "items": items})
        if path == f"/animales/{MOTHER}":
            return httpx.Response(200, json={"id": MOTHER, "rancho_id": OTHER if state["other_mother_ranch"] else RANCH,
                                            "sexo": "H", "situacion": "vendido", "es_externo": False})
        if path.startswith(f"/ranchos/{RANCH}/partos?"):
            return httpx.Response(200, json=[state["birth"]])
        if path == f"/partos/{BIRTH}":
            return httpx.Response(200, json=state["birth"])
        if path == f"/partos/{BIRTH}/correcciones":
            return httpx.Response(201, json=state["correction"])
        if path == f"/correcciones/{CORRECTION}":
            return httpx.Response(200, json=state["correction"])
        if path == "/fotos/firma":
            return httpx.Response(200, json={"foto_id": PHOTO, "metodo": "PUT", "url_subida": state["url"],
                "encabezados": {"content-type": "image/jpeg"},
                "vence_en": (datetime.now(timezone.utc) + timedelta(minutes=5)).isoformat()})
        if path == f"/fotos/{PHOTO}/confirmar":
            return httpx.Response(200, json={"foto_id": state["wrong_result"] or PHOTO, "estado_subida": "subida"})
        if path == f"/correcciones/{CORRECTION}/aplicar":
            return httpx.Response(200, json=state["birth"] | {
                "rancho_id": state["wrong_result"] or RANCH, "estado": "corregido", "correccion_id": CORRECTION,
                "motivo": "Error de captura de peso", "aprobada_por": OTHER,
                "aplicada_en": TIMESTAMP, "crias_anuladas": [3]})
        raise AssertionError(path)

    monkeypatch.setattr(panel, "api", api)
    with TestClient(app) as client:
        client.cookies.set(panel.TOKEN, crear_access_token(OTHER))
        client.cookies.set(panel.CSRF, "csrf-prueba")
        client.cookies.set(panel.ACTIVO, RANCH)
        yield client, state


def test_form_loads_current_values_order_gaps_notes_and_shared_layout(setup):
    client, state = setup
    response = client.get(FORM)
    assert response.status_code == 200
    assert "Cambiar rancho" in response.text and "Rancho Uno" in response.text
    assert '"order": 3' in response.text and '"order": 1' in response.text
    assert '"observations": "Revisar toma de calostro"' in response.text
    assert '"correctionAvailable": true' in response.text and '"birthDate": "2026-10-10"' in response.text
    assert client.cookies[panel.TOKEN] not in response.text
    assert response.headers["cache-control"] == "no-store"
    assert f"connect-src 'self' {ORIGIN}" in response.headers["content-security-policy"]


def test_current_mother_can_be_inactive_but_must_belong_to_ranch(setup):
    client, state = setup
    state["current_mother_active"] = False
    assert "Madre del registro original" in client.get(FORM).text
    state["other_mother_ranch"] = True
    response = client.get(FORM)
    assert response.status_code == 404 and "data-birth-form" not in response.text


def test_cancelled_birth_has_no_editor(setup):
    client, state = setup
    state["birth"]["estado"] = "anulado"
    assert client.get(FORM).status_code == 409


def test_create_sends_only_requested_fields_and_existing_notes(setup):
    client, state = setup
    payload = request_payload()
    response = client.post(FORM, headers=headers(), json=payload)
    assert response.status_code == 201
    assert state["calls"][-1][2]["json"] == payload
    payload["crias"] = [{"orden": 1, "sexo": "H", "nacio_vivo": True,
                         "peso_nacimiento_kg": 3.6, "observaciones": "Revisar toma de calostro"}]
    assert client.post(FORM, headers=headers(), json=payload).status_code == 201
    assert state["calls"][-1][2]["json"]["crias"][0]["observaciones"] == "Revisar toma de calostro"


def test_status_photo_and_apply_use_fixed_real_contracts(setup):
    client, state = setup
    assert client.get(STATUS, headers=headers()).json()["estado"] == "solicitada"
    assert client.post(STATUS + "/firma", headers=headers(), json=signature_payload()).status_code == 200
    assert client.post(STATUS + f"/fotos/{PHOTO}/confirmar", headers=headers()).status_code == 200
    response = client.post(STATUS + "/aplicar", headers=headers())
    assert response.status_code == 200 and response.json()["estado"] == "corregido"
    assert response.json()["crias_anuladas"] == [3]
    assert [path for method, path, _ in state["calls"] if method == "POST"] == [
        "/fotos/firma", f"/fotos/{PHOTO}/confirmar", f"/correcciones/{CORRECTION}/aplicar"]


WRITES = [(FORM, request_payload()), (STATUS + "/firma", signature_payload()),
          (STATUS + f"/fotos/{PHOTO}/confirmar", None), (STATUS + "/aplicar", None)]


@pytest.mark.parametrize("path,body", WRITES)
def test_all_writes_require_csrf_before_api(setup, path, body):
    client, state = setup
    assert client.post(path, json=body).status_code == 403
    assert state["calls"] == []


@pytest.mark.parametrize("path,body", WRITES)
def test_old_form_ranch_is_rejected_without_api_write(setup, path, body):
    client, state = setup
    client.cookies.set(panel.ACTIVO, OTHER)
    assert client.post(path, json=body, headers=headers()).status_code == 409
    assert state["calls"] == []


def test_status_cannot_read_old_ranch_from_another_tab(setup):
    client, state = setup
    assert client.get(STATUS, headers=headers(OTHER)).status_code == 409
    assert not any(path.startswith("/correcciones/") for _, path, _ in state["calls"])


@pytest.mark.parametrize("path,body", WRITES)
def test_revoked_capability_prevents_writes(setup, path, body):
    client, state = setup
    state["capability"] = False
    assert client.post(path, json=body, headers=headers()).status_code == 403
    assert all(path == "/auth/yo" for _, path, _ in state["calls"])


@pytest.mark.parametrize("role", ["productor", "encargado"])
def test_non_association_has_no_page_or_write(setup, monkeypatch, role):
    client, state = setup
    def reject(uid):
        raise HTTPException(403, panel.SOLO_ASOCIACION)
    monkeypatch.setattr(panel, "contexto_asociacion", reject)
    assert client.get(FORM).status_code == 403
    assert client.post(FORM, headers=headers(), json=request_payload()).status_code == 403
    assert not state["calls"]


@pytest.mark.parametrize("source", ["session", "auth", "apply"])
def test_expired_session_clears_cookies_and_never_reports_success(setup, source):
    client, state = setup
    if source == "session": client.cookies.set(panel.TOKEN, "invalid")
    if source == "auth": state["error"] = ("GET", "/auth/yo", 401, {"detail": "Sesión vencida"})
    if source == "apply": state["error"] = ("POST", f"/correcciones/{CORRECTION}/aplicar", 401, {"detail": "Sesión vencida"})
    response = client.post(STATUS + "/aplicar", headers=headers())
    assert response.status_code == 401
    assert all(any(name in cookie and "Max-Age=0" in cookie for cookie in response.headers.get_list("set-cookie"))
               for name in (panel.TOKEN, panel.ACTIVO, panel.CSRF))


@pytest.mark.parametrize("target", ["birth", "correction"])
def test_other_ranch_records_never_reach_mutation(setup, target):
    client, state = setup
    state[target]["rancho_id"] = OTHER
    assert client.post(STATUS + "/aplicar", headers=headers()).status_code == 404
    assert not any(method == "POST" for method, _, _ in state["calls"])


@pytest.mark.parametrize("changed", ["photo", "entity", "correction", "mime"])
def test_photo_metadata_bound_to_correction(setup, changed):
    client, state = setup
    body = signature_payload()
    body[{"photo": "foto_id", "entity": "entidad", "correction": "entidad_id", "mime": "mime"}[changed]] = {
        "photo": OTHER, "entity": "animal", "correction": OTHER, "mime": "image/webp"}[changed]
    assert client.post(STATUS + "/firma", headers=headers(), json=body).status_code == 404
    assert not any(method == "POST" for method, _, _ in state["calls"])


@pytest.mark.parametrize("url", ["http://prueba.supabase.co/photo", "https://other.example/photo",
                                "https://user@prueba.supabase.co/photo", "https://prueba.supabase.co/photo#x",
                                "https://[invalid/photo"])
def test_signature_rejects_untrusted_upload_destinations(setup, url):
    client, state = setup
    state["url"] = url
    response = client.post(STATUS + "/firma", headers=headers(), json=signature_payload())
    assert response.status_code == 502 and url not in response.text


@pytest.mark.parametrize("changed,value", [("parto_id", OTHER), ("rancho_id", OTHER),
                                          ("tipo", "alta_extemporanea"), ("estado", "aplicada")])
def test_create_does_not_trust_a_mismatching_success(setup, changed, value):
    client, state = setup
    state["correction"][changed] = value
    assert client.post(FORM, headers=headers(), json=request_payload()).status_code == 502
    assert len([1 for method, _, _ in state["calls"] if method == "POST"]) == 1


@pytest.mark.parametrize("path", [STATUS + "/aplicar", STATUS + f"/fotos/{PHOTO}/confirmar"])
def test_mismatching_success_response_is_not_reported_as_success(setup, path):
    client, state = setup
    state["wrong_result"] = OTHER
    assert client.post(path, headers=headers()).status_code == 502


@pytest.mark.parametrize("status,body", [
    (409, {"codigo": "PARTO_CAMBIO", "detalle": "Cambió el parto"}),
    (409, {"codigo": "FOTO_PENDIENTE", "detalle": "Sube la foto"}),
    (422, {"detail": "La corrección no cambia ningún dato"}),
    (503, {"detail": "Servicio no disponible"})])
def test_api_failures_keep_codes_and_are_not_retried(setup, status, body):
    client, state = setup
    path = f"/correcciones/{CORRECTION}/aplicar"
    state["error"] = ("POST", path, status, body)
    response = client.post(STATUS + "/aplicar", headers=headers())
    assert response.status_code == status and response.json() == body
    assert len([1 for method, p, _ in state["calls"] if method == "POST" and p == path]) == 1


def test_required_reason_and_photo_are_enforced_server_side(setup):
    client, state = setup
    for changed in [{"motivo": "corto"}, {"fotos": []}]:
        assert client.post(FORM, headers=headers(), json=request_payload() | changed).status_code == 422
    assert not state["calls"]


def test_birth_list_only_shows_correction_for_active_ranch_capability(setup):
    client, state = setup
    assert f'href="{FORM}"' in client.get("/panel/partos").text
    state["capability"] = False
    assert f'href="{FORM}"' not in client.get("/panel/partos").text
    state["capability"] = True
    state["birth"]["estado"] = "anulado"
    assert f'href="{FORM}"' not in client.get("/panel/partos").text


def test_read_contract_preserves_notes_and_remains_backwards_compatible():
    lamb = deepcopy(birth_data()["crias"][0])
    assert CriaSalida.model_validate(lamb).model_dump()["observaciones"] == "Revisar toma de calostro"
    lamb.pop("observaciones")
    assert CriaSalida.model_validate(lamb).observaciones is None
