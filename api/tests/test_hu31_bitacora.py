"""HU-31: contrato HTTP y límites de autorización sin conexión a Neon.

Las respuestas SQL se sustituyen; las pruebas de RLS real están en el archivo _bd.
"""
from copy import deepcopy
from datetime import timedelta
from uuid import UUID

import pytest
from fastapi import Depends
from fastapi.testclient import TestClient

from app.deps import get_db_usuario
from app.main import app
from app.seguridad import _crear_token, crear_access_token, crear_refresh_token, usuario_actual_id

USER = "00000000-0000-4000-8000-000000000031"
BIRTH = "00000000-0000-4000-8000-000000000032"
RANCH = "00000000-0000-4000-8000-000000000033"
PHOTO = "00000000-0000-4000-8000-000000000034"
PATH = f"/partos/{BIRTH}/bitacora"
HEADERS = {"Authorization": f"Bearer {crear_access_token(USER)}"}
client = TestClient(app)


def entry(index=1):
    return {
        "id": f"00000000-0000-4000-8000-00000000004{index}",
        "tipo": "correccion_datos",
        "datos_antes": {"parto": {"crias_nacidas": 3}, "crias": [{"orden": 1}, {"orden": 2}, {"orden": 3}]},
        "datos_despues": {"parto": {"crias_nacidas": 2}, "crias": [{"orden": 1}, {"orden": 2}]},
        "motivo": "Se reportó una cría de más por error de captura",
        "aprobada_por": {"id": USER, "nombre": "Técnico de prueba"},
        "aprobada_en": f"2026-11-2{index}T12:00:00Z",
        "aplicada_en": f"2026-11-2{index}T12:01:00Z",
        "fotos": [{"id": PHOTO, "mime": "image/jpeg", "estado_subida": "subida",
                   "url_consulta": f"/fotos/{PHOTO}/url"}],
    }


class Result:
    def __init__(self, value):
        self.value = value

    def mappings(self):
        return self

    def first(self):
        return self.value

    def scalar(self):
        return self.value

    def scalar_one(self):
        return self.value

    def all(self):
        return self.value


class ScriptedConnection:
    def __init__(self):
        self.values = []
        self.calls = []

    def execute(self, statement, parameters=None):
        self.calls.append((str(statement), parameters))
        assert self.values, "La consulta realizó una lectura no esperada"
        return Result(self.values.pop(0))


@pytest.fixture
def conn():
    connection = ScriptedConnection()

    def database(user_id=Depends(usuario_actual_id)):
        yield connection

    app.dependency_overrides[get_db_usuario] = database
    try:
        yield connection
    finally:
        app.dependency_overrides.pop(get_db_usuario, None)


def authorized(conn, items, total=None):
    conn.values = [{"id": UUID(BIRTH), "rancho_id": UUID(RANCH)}, True, True,
                   len(items) if total is None else total, items]


def test_returns_original_final_reason_actor_and_photo_without_modifying_snapshots(conn):
    row = entry()
    original = deepcopy(row)
    authorized(conn, [row])
    response = client.get(PATH, headers=HEADERS)
    assert response.status_code == 200
    data = response.json()
    assert data["parto_id"] == BIRTH and data["rancho_id"] == RANCH
    assert data["total"] == 1
    assert data["items"][0] == original
    assert row == original
    assert response.headers["cache-control"] == "no-store"


def test_late_birth_can_have_no_previous_record_and_pending_photo(conn):
    row = entry()
    row.update(tipo="alta_extemporanea", datos_antes=None)
    row["fotos"][0].update(estado_subida="pendiente", url_consulta=None)
    authorized(conn, [row])
    response = client.get(PATH, headers=HEADERS)
    assert response.status_code == 200
    result = response.json()["items"][0]
    assert result["datos_antes"] is None
    assert result["fotos"][0]["url_consulta"] is None
    assert result["datos_despues"] == row["datos_despues"]


def test_empty_history_is_not_an_error(conn):
    authorized(conn, [])
    response = client.get(PATH, headers=HEADERS)
    assert response.status_code == 200
    assert response.json()["items"] == []
    assert response.json()["total"] == 0


def test_pagination_preserves_total_and_historical_snapshots(conn):
    row = entry(2)
    authorized(conn, [row], total=2)
    response = client.get(PATH + "?limite=1&desplazamiento=1", headers=HEADERS)
    assert response.status_code == 200
    page = response.json()
    assert (page["total"], page["limite"], page["desplazamiento"]) == (2, 1, 1)
    assert page["items"][0]["datos_antes"] == row["datos_antes"]
    query, parameters = conn.calls[-1]
    assert parameters["limite"] == 1 and parameters["desplazamiento"] == 1
    assert "ORDER BY c.aplicada_en ASC, c.id ASC" in query


def test_unknown_birth_stops_before_history_or_permissions(conn):
    conn.values = [None]
    response = client.get(PATH, headers=HEADERS)
    assert response.status_code == 404
    assert response.json() == {"detail": "No encontrado"}
    assert len(conn.calls) == 1


def test_foreign_ranch_is_404_even_when_database_role_bypasses_rls(conn):
    conn.values = [{"id": UUID(BIRTH), "rancho_id": UUID(RANCH)}, False]
    response = client.get(PATH, headers=HEADERS)
    assert response.status_code == 404
    assert response.json() == {"detail": "No encontrado"}
    assert len(conn.calls) == 2
    assert all("FROM correccion" not in sql for sql, _ in conn.calls)


def test_ranch_reader_without_audit_role_gets_403_before_history(conn):
    conn.values = [{"id": UUID(BIRTH), "rancho_id": UUID(RANCH)}, True, False]
    assert client.get(PATH, headers=HEADERS).status_code == 403
    assert len(conn.calls) == 3
    assert all("FROM correccion" not in sql for sql, _ in conn.calls)


@pytest.mark.parametrize("headers", [
    {}, {"Authorization": "Bearer invalido"},
    {"Authorization": f"Bearer {_crear_token(USER, 'access', timedelta(seconds=-1))}"},
    {"Authorization": f"Bearer {crear_refresh_token(USER)}"},
])
def test_unauthorized_session_does_not_query_database(conn, headers):
    assert client.get(PATH, headers=headers).status_code == 401
    assert conn.calls == []


@pytest.mark.parametrize("query", ["limite=0", "limite=201", "desplazamiento=-1", "limite=texto"])
def test_pagination_bounds_reject_invalid_input_before_queries(conn, query):
    assert client.get(PATH + "?" + query, headers=HEADERS).status_code == 422
    assert conn.calls == []


def test_invalid_birth_uuid_is_rejected_before_queries(conn):
    assert client.get("/partos/no-es-uuid/bitacora", headers=HEADERS).status_code == 422
    assert conn.calls == []


@pytest.mark.parametrize("method", ["POST", "PUT", "PATCH", "DELETE"])
def test_audit_has_no_mutation_methods(conn, method):
    response = client.request(method, PATH, headers=HEADERS, json={"motivo": "Intento de cambio"})
    assert response.status_code == 405
    assert conn.calls == []


def test_contract_is_documented_and_contains_only_get():
    operation = client.get("/openapi.json").json()["paths"]["/partos/{parto_id}/bitacora"]
    assert set(operation) == {"get"}
    assert {"200", "401", "403", "404", "422"} <= set(operation["get"]["responses"])
    assert operation["get"]["security"]


def test_response_does_not_expose_extra_user_credentials_or_storage_metadata(conn):
    row = entry()
    row["aprobada_por"].update(email="privado@prueba.mx", password_hash="no-debe-salir")
    row["fotos"][0].update(bucket="privado", ruta="ruta-interna", sha256="huella")
    row["datos_propuestos"] = {"sin_publicar": True}
    authorized(conn, [row])
    response = client.get(PATH, headers=HEADERS)
    assert response.status_code == 200
    result = response.json()["items"][0]
    assert set(result["aprobada_por"]) == {"id", "nombre"}
    assert set(result["fotos"][0]) == {"id", "mime", "estado_subida", "url_consulta"}
    assert "datos_propuestos" not in result
