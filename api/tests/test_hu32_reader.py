"""Contrato y presentación HU-32 con transporte simulado; no prueban RLS real."""
import asyncio
from copy import deepcopy
from datetime import date, datetime, timezone
from uuid import UUID

import pytest

from app.panel.hu32 import ActiveRanch, PanelError, PanelReader

RANCH = UUID("00000000-0000-4000-8000-000000000032")
OTHER = UUID("00000000-0000-4000-8000-000000000033")
BIRTH = UUID("00000000-0000-4000-8000-000000000101")
PHOTO = UUID("00000000-0000-4000-8000-000000000102")
ACTIVE = ActiveRanch(RANCH, "Rancho Uno")
NOW = datetime(2026, 11, 29, 12, tzinfo=timezone.utc)


def snapshot(count=3, note="Original"):
    return {"parto": {"id": str(BIRTH), "rancho_id": str(RANCH), "fecha_parto": "2026-11-01",
                      "crias_nacidas": count, "crias_vivas": count, "observaciones": note,
                      "asistido": False, "estado": "registrado"},
            "crias": [{"id": f"00000000-0000-4000-8000-00000000020{i}", "orden": i,
                       "sexo": "H", "nacio_vivo": True, "peso_nacimiento_kg": 3.2}
                      for i in range(1, count + 1)]}


def entry(index=1):
    return {"id": f"00000000-0000-4000-8000-00000000030{index}", "tipo": "correccion_datos",
            "datos_antes": snapshot(), "datos_despues": snapshot(2, "Corregido"),
            "motivo": "Error de captura", "aprobada_por": {"id": str(OTHER), "nombre": "Técnico"},
            "aprobada_en": f"2026-11-2{index}T12:00:00Z", "aplicada_en": f"2026-11-2{index}T13:00:00Z",
            "fotos": []}


def page(items=None, **overrides):
    items = [entry()] if items is None else items
    return {"parto_id": str(BIRTH), "rancho_id": str(RANCH), "limite": 10,
            "desplazamiento": 0, "total": len(items), "items": items, **overrides}


def expected_row(index, start, end, alert="en_ventana"):
    return {"evento_id": f"00000000-0000-4000-8000-00000000040{index}",
            "hembra_id": str(BIRTH), "folio": str(index), "metodo": "IA",
            "fpp_desde": start, "fpp_hasta": end, "dias_para_inicio": 0, "alerta": alert}


class Transport:
    def __init__(self, *results):
        self.results = list(results)
        self.calls = []

    async def __call__(self, path):
        self.calls.append(path)
        result = self.results.pop(0)
        if isinstance(result, Exception):
            raise result
        return result


def audit(data, *more, **kwargs):
    transport = Transport(data, *more)
    reader = PanelReader(transport, clock=lambda: NOW, **kwargs)
    return asyncio.run(reader.audit(ACTIVE, BIRTH)), transport


def test_audit_preserves_original_removed_lamb_and_chronological_order():
    raw = page([entry(2), entry(1)])
    original = deepcopy(raw)
    rendered, transport = audit(raw)
    assert raw == original
    assert [item["id"] for item in rendered["entries"]] == [entry(1)["id"], entry(2)["id"]]
    first = rendered["entries"][0]
    assert first["rows"][1] == {"label": "Crías nacidas", "before": "3", "after": "2", "changed": True}
    assert "original conservado" in first["lamb_rows"][2]["after"]
    assert "06:00" in first["approved_at"]  # UTC → México, no reloj del navegador
    assert transport.calls == [f"/partos/{BIRTH}/bitacora?limite=10&desplazamiento=0"]


def test_reordered_lambs_match_identity_not_array_position():
    data = page()
    data["items"][0]["datos_despues"] = snapshot()
    data["items"][0]["datos_despues"]["crias"].reverse()
    rendered, _ = audit(data)
    assert not any(row["changed"] for row in rendered["entries"][0]["lamb_rows"])


def test_late_birth_shows_that_original_did_not_exist():
    data = page()
    data["items"][0].update(tipo="alta_extemporanea", datos_antes=None)
    rendered, _ = audit(data)
    assert rendered["entries"][0]["rows"][0]["before"] == "No existía el registro"


def test_changed_lamb_record_reference_is_visible_and_metadata_does_not_fake_changes():
    data = page()
    data["items"][0]["datos_despues"] = snapshot()
    before = data["items"][0]["datos_antes"]["crias"]
    after = data["items"][0]["datos_despues"]["crias"]
    before[0]["cria_id"], after[0]["cria_id"] = str(BIRTH), str(OTHER)
    after[1]["actualizado_en"] = "2026-11-29T00:00:00Z"
    result, _ = audit(data)
    rows = result["entries"][0]["lamb_rows"]
    assert str(BIRTH) in rows[0]["before"] and str(OTHER) in rows[0]["after"]
    assert rows[0]["changed"] and not rows[1]["changed"]


@pytest.mark.parametrize("location", ["page", "before", "after", "lamb"])
def test_foreign_ranch_payload_is_discarded(location):
    data = page()
    if location == "page":
        data["rancho_id"] = str(OTHER)
    elif location == "lamb":
        data["items"][0]["datos_despues"]["crias"][0]["rancho_id"] = str(OTHER)
    else:
        key = "datos_antes" if location == "before" else "datos_despues"
        data["items"][0][key]["parto"]["rancho_id"] = str(OTHER)
    with pytest.raises(PanelError) as error:
        audit(data)
    assert error.value.status == 404


def test_empty_history_is_not_a_connection_error():
    rendered, _ = audit(page([]))
    assert rendered["entries"] == [] and rendered["total"] == 0


def test_pagination_preserves_api_total_and_requests_correct_slice():
    transport = Transport(page([entry(2)], limite=1, desplazamiento=1, total=3))
    result = asyncio.run(PanelReader(transport).audit(ACTIVE, BIRTH, offset=1, limit=1))
    assert result["start"] == result["end"] == 2
    assert result["has_previous"] and result["has_next"]
    assert transport.calls == [f"/partos/{BIRTH}/bitacora?limite=1&desplazamiento=1"]


@pytest.mark.parametrize("data", [page(total=0), page(limite=2), page(desplazamiento=4),
                                  page([entry(), entry()])])
def test_bad_pagination_cannot_display_incomplete_or_repeated_data(data):
    with pytest.raises(PanelError) as error:
        audit(data)
    assert error.value.status == 502


@pytest.mark.parametrize("status", [401, 403, 404, 503])
def test_api_errors_propagate_without_old_data(status):
    with pytest.raises(PanelError) as error:
        audit(PanelError(status, "Consulta no disponible"))
    assert error.value.status == status


def photo_page(state="subida", path=None):
    data = page()
    data["items"][0]["fotos"] = [{"id": str(PHOTO), "estado_subida": state,
                                  "url_consulta": path or f"/fotos/{PHOTO}/url"}]
    return data


def signed_photo(url="https://evidencia.example/foto?firma=temporal", expires="2026-11-29T12:05:00Z"):
    return {"foto_id": str(PHOTO), "url": url, "vence_en": expires}


def test_uploaded_photo_resolves_authenticated_reference_before_rendering():
    result, transport = audit(photo_page(), signed_photo(), allowed_photo_origins=["https://evidencia.example"])
    assert result["entries"][0]["photos"][0]["url"].startswith("https://evidencia.example/")
    assert transport.calls[-1] == f"/fotos/{PHOTO}/url"


@pytest.mark.parametrize("state", ["pendiente", "fallida"])
def test_pending_photo_does_not_request_signed_url(state):
    result, transport = audit(photo_page(state))
    assert result["entries"][0]["photos"][0]["url"] is None
    assert len(transport.calls) == 1


@pytest.mark.parametrize("url,expires", [
    ("https://otro.example/foto", "2026-11-29T12:05:00Z"),
    ("javascript:alert(1)", "2026-11-29T12:05:00Z"),
    ("https://evidencia.example/foto", "2026-11-29T11:59:00Z"),
    ("https://usuario:clave@evidencia.example/foto", "2026-11-29T12:05:00Z"),
])
def test_unknown_or_expired_photo_url_is_never_embedded(url, expires):
    result, _ = audit(photo_page(), signed_photo(url, expires), allowed_photo_origins=["https://evidencia.example"])
    assert result["entries"][0]["photos"][0]["url"] is None


def test_arbitrary_photo_reference_is_not_fetched():
    with pytest.raises(PanelError) as error:
        audit(photo_page(path="https://otro.example/robar"))
    assert error.value.status == 502


def test_photo_authentication_error_hides_whole_history():
    with pytest.raises(PanelError) as error:
        audit(photo_page(), PanelError(401, "Sesión vencida"))
    assert error.value.status == 401


def test_expected_includes_intersection_and_boundaries_but_not_old_or_future():
    data = [expected_row(1, "2026-12-06", "2026-12-10"),
            expected_row(2, "2026-12-05", "2026-12-09", "mover_a_corral_parto"),
            expected_row(3, "2026-11-20", "2026-11-28", "vencido_sin_parto"),
            expected_row(4, "2026-11-20", "2026-11-29"),
            expected_row(5, "2026-11-29", "2026-12-02")]
    transport = Transport(data)
    result = asyncio.run(PanelReader(transport).expected(ACTIVE, date(2026, 11, 29)))
    assert [row["folio"] for row in result["rows"]] == ["4", "5", "2"]
    assert result["end"] == "5 dic 2026"
    assert result["rows"][0]["alert_label"] == "En ventana de parto"
    assert transport.calls == [f"/ranchos/{RANCH}/partos-esperados"]


def test_ranch_change_uses_new_request_and_never_reuses_previous_rows():
    transport = Transport([expected_row(1, "2026-11-29", "2026-12-02")], [])
    reader = PanelReader(transport)
    first = asyncio.run(reader.expected(ACTIVE, date(2026, 11, 29)))
    second = asyncio.run(reader.expected(ActiveRanch(OTHER, "Otro"), date(2026, 11, 29)))
    assert first["total"] == 1 and second["total"] == 0
    assert transport.calls[1] == f"/ranchos/{OTHER}/partos-esperados"


def test_unknown_alert_gets_neutral_label_not_injected_css():
    row = expected_row(1, "2026-11-29", "2026-12-02", '" onclick="error')
    result = asyncio.run(PanelReader(Transport([row])).expected(ACTIVE, date(2026, 11, 29)))
    assert result["rows"][0]["alert_class"] == "unknown"


def test_invalid_expected_window_fails_instead_of_inventing_dates():
    with pytest.raises(PanelError) as error:
        asyncio.run(PanelReader(Transport([expected_row(1, "2026-12-02", "2026-11-29")])).expected(ACTIVE, date(2026, 11, 29)))
    assert error.value.status == 502


def test_overdue_is_separate_sorted_and_keeps_weekly_boundaries():
    data = [expected_row(3, "2026-11-20", "2026-11-28", "vencido_sin_parto"),
            expected_row(2, "2026-11-20", "2026-11-27", "vencido_sin_parto"),
            expected_row(1, "2026-11-20", "2026-11-27", "vencido_sin_parto"),
            expected_row(4, "2026-11-20", "2026-11-29"),
            expected_row(5, "2026-12-05", "2026-12-09", "mover_a_corral_parto"),
            expected_row(6, "2026-12-06", "2026-12-10", "programado")]
    original = deepcopy(data)
    transport = Transport(data)
    result = asyncio.run(PanelReader(transport).expected(ACTIVE, date(2026, 11, 29)))
    assert [row["folio"] for row in result["rows"]] == ["4", "5"]
    assert [row["folio"] for row in result["overdue_rows"]] == ["1", "2", "3"]
    assert result["total"] == 2 and result["overdue_total"] == 3
    assert all(row["alert_class"] == "overdue" for row in result["overdue_rows"])
    assert data == original
    assert transport.calls == [f"/ranchos/{RANCH}/partos-esperados"]


def test_dates_alone_do_not_invent_an_overdue_alert():
    data = [expected_row(1, "2026-11-20", "2026-11-28", "estado_nuevo"),
            expected_row(2, "2026-11-20", "2026-11-28", "en_ventana"),
            expected_row(3, "2026-11-20", "2026-11-29", "vencido_sin_parto")]
    result = asyncio.run(PanelReader(Transport(data)).expected(ACTIVE, date(2026, 11, 29)))
    assert result["overdue_rows"] == [] and result["overdue_total"] == 0
    # La ventana que termina hoy sigue en la semana; no se altera la alerta remota.
    assert [row["folio"] for row in result["rows"]] == ["3"]


def test_only_overdue_and_ranch_switch_do_not_reuse_previous_results():
    data = [expected_row(1, "2026-11-20", "2026-11-28", "vencido_sin_parto")]
    transport = Transport(data, [])
    reader = PanelReader(transport)
    first = asyncio.run(reader.expected(ACTIVE, date(2026, 11, 29)))
    second = asyncio.run(reader.expected(ActiveRanch(OTHER, "Otro"), date(2026, 11, 29)))
    assert first["total"] == 0 and first["overdue_total"] == 1
    assert second["rows"] == [] and second["overdue_rows"] == []
    assert second["total"] == second["overdue_total"] == 0
    assert transport.calls[-1] == f"/ranchos/{OTHER}/partos-esperados"
