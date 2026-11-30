import asyncio
from datetime import date
from io import BytesIO
import re
from zipfile import ZipFile

from fastapi.testclient import TestClient
import pytest

from app.panel.sabana import (
    ExportContext, ExportDocument, ExportRequest, OFFLINE_MESSAGE,
    SabanaError, SabanaPanel, UNAVAILABLE_MESSAGE, XLSX_MIME,
)
from tests.hu49_preview import app, fixture_xlsx, sessions


CONTEXT = ExportContext("session-a", "a", "Rancho A", True)


def run(coroutine):
    return asyncio.run(coroutine)


def valid_form(context=CONTEXT, **extra):
    return {"context_key": context.form_key, **extra}


@pytest.mark.parametrize("form,message", [
    ({"born_from": "2026-01-01"}, "dos fechas"),
    ({"born_to": "2026-01-01"}, "dos fechas"),
    ({"born_from": "2026-02-29", "born_to": "2026-03-01"}, "válidas"),
    ({"born_from": "20260101", "born_to": "2026-03-01"}, "válidas"),
    ({"born_from": "2026-12-01", "born_to": "2026-01-01"}, "posterior"),
    ({"include_inactive": "false"}, "incluir bajas"),
])
def test_invalid_filters(form, message):
    with pytest.raises(SabanaError, match=message):
        ExportRequest.from_form(form)


def test_optional_dates_and_leap_date():
    assert ExportRequest.from_form({}) == ExportRequest()
    assert ExportRequest.from_form({"born_from": "2024-02-29", "born_to": "2024-02-29", "include_inactive": "on"}) == ExportRequest(date(2024, 2, 29), date(2024, 2, 29), True)


class RecordingService:
    def __init__(self):
        self.calls = []

    async def generate(self, context, request):
        self.calls.append((context, request))
        return ExportDocument("Sabana_DE_PRUEBA.xlsx", fixture_xlsx(context, request))


def test_trusted_ranch_is_passed_to_service_not_hidden_input():
    service = RecordingService()
    async def context(): return CONTEXT
    document = run(SabanaPanel(context, service).generate(valid_form(ranch_id="foreign", born_from="2026-01-01", born_to="2026-11-29")))
    assert service.calls[0][0].ranch_id == "a"
    assert service.calls[0][1].born_from == date(2026, 1, 1)
    assert document.filename.endswith(".xlsx")


@pytest.mark.parametrize("context,status", [(None, 401), (ExportContext("s", "a", "A", False), 403)])
def test_denied_context_never_calls_service(context, status):
    service = RecordingService()
    async def current(): return context
    with pytest.raises(SabanaError) as error:
        run(SabanaPanel(current, service).generate(valid_form()))
    assert error.value.status == status
    assert service.calls == []


def test_stale_form_after_ranch_change_is_rejected_before_export():
    service = RecordingService()
    async def context(): return ExportContext("session-a", "b", "Rancho B", True)
    with pytest.raises(SabanaError, match="Cambió"):
        run(SabanaPanel(context, service).generate(valid_form()))
    assert service.calls == []


@pytest.mark.parametrize("after", [None, ExportContext("session-b", "a", "Rancho A", True), ExportContext("session-a", "b", "Rancho B", True), ExportContext("session-a", "a", "Rancho A", False)])
def test_context_changes_during_export_prevent_delivery(after):
    contexts = iter([CONTEXT, after])
    async def current(): return next(contexts)
    with pytest.raises(SabanaError):
        run(SabanaPanel(current, RecordingService()).generate(valid_form()))


def test_real_service_is_unavailable_by_default():
    async def current(): return CONTEXT
    with pytest.raises(SabanaError, match=UNAVAILABLE_MESSAGE):
        run(SabanaPanel(current).generate(valid_form()))


@pytest.mark.parametrize("filename,content", [("../x.xlsx", b"PK12"), ("bad\r\n.xlsx", b"PK12"), ("x.html", b"PK12"), ("x.xlsx", b"<html>")])
def test_unsafe_or_wrong_download_is_rejected(filename, content):
    with pytest.raises(SabanaError):
        ExportDocument(filename, content).validate()


@pytest.fixture
def client():
    sessions.clear()
    with TestClient(app) as client:
        yield client
    sessions.clear()


def form_from_page(client, url="/preview/sabana"):
    response = client.get(url)
    fields = {name: re.search(f'name="{name}" value="([^"]*)"', response.text).group(1) for name in ("csrf_token", "context_key")}
    return response, fields


def test_preview_download_is_real_xlsx_fixture_not_real_ranch_export(client):
    page, form = form_from_page(client)
    assert "Archivo de prueba" in page.text and "Fecha de nacimiento" in page.text
    response = client.post("/preview/download", data={**form, "born_from": "2026-01-01", "born_to": "2026-11-29", "include_inactive": "on", "ranch_id": "b"})
    assert response.status_code == 200
    assert response.headers["content-type"] == XLSX_MIME
    assert "DE_PRUEBA_a.xlsx" in response.headers["content-disposition"]
    assert response.headers["cache-control"] == "no-store"
    with ZipFile(BytesIO(response.content)) as archive:
        sheet = archive.read("xl/worksheets/sheet1.xml").decode()
        assert "SIN ANIMALES REALES" in sheet and "Rancho de ejemplo A" in sheet
        assert "2026-01-01" in sheet and "Incluir bajas: Sí" in sheet
        assert "Rancho de ejemplo B" not in sheet


def test_preview_old_tab_cannot_export_new_active_ranch(client):
    _, form = form_from_page(client)
    client.get("/preview/sabana?ranch=b")
    response = client.post("/preview/download", data=form, headers={"Accept": "application/json"})
    assert response.status_code == 409
    assert "Cambió" in response.json()["message"]
    assert "content-disposition" not in response.headers


def test_invalid_form_preserves_values_without_javascript(client):
    _, form = form_from_page(client)
    response = client.post("/preview/download", data={**form, "born_from": "2026-12-01", "born_to": "2026-01-01", "include_inactive": "on"})
    assert response.status_code == 400
    assert 'value="2026-12-01"' in response.text
    assert 'name="include_inactive" checked' in response.text
    assert "posterior a la inicial" in response.text


@pytest.mark.parametrize("scenario,status,text", [("offline", 503, OFFLINE_MESSAGE), ("denied", 403, "No tienes permiso"), ("unavailable", 503, UNAVAILABLE_MESSAGE)])
def test_preview_errors_do_not_download(client, scenario, status, text):
    _, form = form_from_page(client)
    client.get(f"/preview/sabana?scenario={scenario}")
    if scenario == "unavailable":
        _, form = form_from_page(client, f"/preview/sabana?scenario={scenario}")
    response = client.post("/preview/download", data=form, headers={"Accept": "application/json"})
    assert response.status_code == status
    assert text in response.json()["message"]
    assert "content-disposition" not in response.headers


def test_denied_screen_hides_export_option_and_csrf_is_enforced(client):
    page = client.get("/preview/sabana?scenario=denied")
    assert page.status_code == 403
    assert 'id="sabana-form"' not in page.text
    _, form = form_from_page(client)
    response = client.post("/preview/download", data={**form, "csrf_token": "wrong"})
    assert response.status_code == 403


def test_html_escapes_untrusted_inputs(client):
    _, form = form_from_page(client)
    response = client.post("/preview/download", data={**form, "born_from": '"><script>alert(1)</script>', "born_to": "2026-01-01"})
    assert response.status_code == 400
    assert "<script>alert(1)</script>" not in response.text
    assert "&lt;script&gt;" in response.text


def test_request_without_preview_session_cannot_download(client):
    response = client.post("/preview/download", data={}, headers={"Accept": "application/json"})
    assert response.status_code == 401
    assert "content-disposition" not in response.headers
