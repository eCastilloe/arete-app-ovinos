"""Render real de las plantillas y host simulado; no equivale a autenticación HU-16."""
import pytest
from fastapi.testclient import TestClient

from tests.hu32_preview import app, templates
from tests.test_hu32_reader import ACTIVE, audit, page

client = TestClient(app)


@pytest.mark.parametrize("view", ["audit", "expected"])
@pytest.mark.parametrize("scenario,status", [
    ("normal", 200), ("empty", 200), ("pending", 200),
    ("denied", 403), ("expired", 401), ("error", 503), ("foreign", 404),
])
def test_preview_renders_states_without_exposing_old_data(view, scenario, status):
    result = client.get(f"/preview/{view}?scenario={scenario}")
    assert result.status_code == status, result.text
    assert "Datos simulados" in result.text
    assert result.headers["cache-control"] == "no-store"
    assert 'script-src' in result.headers["content-security-policy"]
    if status != 200:
        assert "No se pudo mostrar la información" in result.text
        assert 'class="hu32-entry"' not in result.text
        assert 'class="hu32-animal-tag"' not in result.text


def test_before_after_and_removed_lamb_remain_readonly():
    html = client.get("/preview/audit").text
    assert '>Antes</th>' in html and '>Después</th>' in html
    assert "Retirada del registro; original conservado" in html
    assert "Evidencia simulada" in html
    assert '<img src="http://127.0.0.1:8032/fixture/fixturephoto.svg"' in html
    assert "Guardar" not in html and '<form' not in html


def test_pagination_keeps_selected_ranch_and_scenario():
    html = client.get("/preview/audit?ranch=b&limit=1").text
    assert "La Esperanza" in html and "Mostrando 1–1 de 2" in html
    assert 'ranch=b&amp;scenario=normal&amp;offset=1&amp;limit=1' in html
    next_page = client.get("/preview/audit?ranch=b&limit=1&offset=1").text
    assert "Mostrando 2–2 de 2" in next_page
    assert 'ranch=b&amp;scenario=normal&amp;offset=0&amp;limit=1' in next_page


def test_expected_ranch_change_replaces_folios():
    first = client.get("/preview/expected?ranch=a").text
    second = client.get("/preview/expected?ranch=b").text
    assert '>79</strong>' in first and '>79</strong>' not in second
    assert '>E-179</strong>' in second
    assert '4 partos esperados' in first
    assert 'Mover a corral de parto' in first and 'En ventana de parto' in first


def test_untrusted_text_is_escaped_in_templates():
    raw = page()
    raw["items"][0]["motivo"] = '<script>alert("x")</script>'
    raw["items"][0]["datos_antes"]["parto"]["observaciones"] = '<img src=x onerror=alert(1)>'
    result, _ = audit(raw)
    html = templates.env.get_template("hu32/audit.html").render(
        ranch=ACTIVE, error=None, audit=result, preview=False,
        url_for=lambda *args, **kwargs: "/panel/static/hu32/views.css",
    )
    assert '<script>' not in html and '<img src=x' not in html
    assert '&lt;script&gt;' in html and '&lt;img src=x' in html


def test_no_production_preview_routes_are_mounted():
    from app.main import app as production
    # app.routes solo ve las rutas montadas directo; las de routers incluidos salen en OpenAPI.
    assert not any(getattr(route, "path", "").startswith("/preview") for route in production.routes)
    assert not any(path.startswith("/preview") for path in production.openapi()["paths"])


def test_empty_agenda_distinguishes_both_sections():
    html = client.get("/preview/expected?scenario=empty").text
    assert "No hay partos esperados para estas fechas" in html
    assert "No hay partos vencidos sin registrar" in html


def test_overdue_folio_is_escaped_like_weekly_folio():
    import asyncio
    from datetime import date
    from app.panel.hu32 import PanelReader
    from tests.test_hu32_reader import Transport, expected_row

    row = expected_row(1, "2026-11-20", "2026-11-28", "vencido_sin_parto")
    row["folio"] = '<img src=x onerror=alert(1)>'
    schedule = asyncio.run(PanelReader(Transport([row])).expected(ACTIVE, date(2026, 11, 29)))
    html = templates.env.get_template("hu32/expected.html").render(
        ranch=ACTIVE, error=None, schedule=schedule, preview=False,
        url_for=lambda *args, **kwargs: "/panel/static/hu32/views.css",
    )
    assert '<img src=x' not in html and '&lt;img src=x' in html
    assert "hu32-alert-overdue" in html
