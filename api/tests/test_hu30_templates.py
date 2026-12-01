"""UI HU30: pruebas sin BD; no sustituyen las de permisos/RLS de integración."""
from fastapi.testclient import TestClient

from tests.hu30_preview import app, environment, preview_context

client = TestClient(app)


def test_late_form_requires_reason_and_photo_and_starts_disabled():
    response = client.get("/preview/late")
    assert response.status_code == 200
    assert 'name="reason"' in response.text
    assert 'type="file"' in response.text
    assert 'data-save disabled' in response.text
    assert 'Prueba local' in response.text
    assert "No se guarda nada" in response.text


def test_missing_capability_omits_form_and_initial_data():
    response = client.get("/preview/late?denied=true")
    assert 'No tienes permiso' in response.text
    assert '<form' not in response.text
    assert 'data-birth-config' not in response.text
    assert 'Lucera' not in response.text


def test_correction_shows_original_but_does_not_claim_connected():
    response = client.get("/preview/correction")
    assert 'Ver los datos originales' in response.text
    assert '79-1' in response.text and '79-3' in response.text
    assert 'cuando se conecte el servicio de correcciones' in response.text
    assert '"correctionAvailable": false' in response.text


def test_template_escapes_names_and_script_terminators():
    context = preview_context("correction")
    context['ranch_name'] = '<img src=x onerror=alert(1)>'
    context['initial']['lambs'][0]['folio'] = '</script><script>alert(1)</script>'
    html = environment.get_template('hu30/birth_form.html').render(**context)
    assert '<img src=x' not in html
    assert '<script>alert(1)</script>' not in html
    assert '\\u003c/script\\u003e' in html


def test_static_modules_are_served_as_javascript():
    response = client.get('/panel/static/hu30/form.mjs')
    assert response.status_code == 200
    assert 'javascript' in response.headers['content-type']


def test_preview_does_not_expose_write_api():
    assert client.post('/ranchos/example/altas-extemporaneas').status_code == 404
    assert client.post('/fotos/firma').status_code == 404
