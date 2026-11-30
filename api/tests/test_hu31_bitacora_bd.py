"""HU-31: integración contra Neon dev, usando el rol arete_api y RLS reales.

Se omiten sin la BD de desarrollo. Las correcciones de los fixtures se preparan
con las funciones SQL existentes, no con una API HU-28 inventada. La evidencia
es solo metadata de prueba: este archivo no sube ni firma archivos en Supabase.
"""
import hashlib
import json
from datetime import timedelta
from uuid import uuid4

import pytest
from sqlalchemy import text

from app.db import engine
from app.schemas.animal import hoy_jalisco
from tests.utilidades import (
    bd, client, como, crear_asociacion_con_tecnico, crear_encargado_directo,
    crear_rancho_con_productor, crear_usuario, encabezados, sufijo,
)

pytestmark = bd

REASON = "Reporte tardío para verificar la consulta de auditoría HU-31"


@pytest.fixture(scope="module")
def audit_users():
    association = crear_asociacion_con_tecnico("tecnico")
    foreign_association = crear_asociacion_con_tecnico("tecnico")
    ranch = crear_rancho_con_productor("HU-31 auditoría")
    other_ranch = crear_rancho_con_productor("HU-31 rancho ajeno")
    _, worker_email = crear_encargado_directo(
        ranch["rancho_id"], puede_capturar=True, puede_editar=True,
        puede_exportar=True,
    )
    with engine.begin() as conn:
        conn.execute(text("UPDATE rancho SET asociacion_id = :a WHERE id = :r"),
                     {"a": association["asociacion_id"], "r": ranch["rancho_id"]})
        vet_id, vet_email = crear_usuario(conn, "hu31-veterinario")
        conn.execute(text("""
            INSERT INTO membresia_asociacion (usuario_id, asociacion_id, rol)
            VALUES (:u, :a, 'veterinario')
        """), {"u": vet_id, "a": association["asociacion_id"]})
    return {
        "ranch_id": ranch["rancho_id"],
        "producer_id": ranch["productor_id"],
        "technician_id": association["tecnico_id"],
        "producer": encabezados(ranch["email"]),
        "technician": encabezados(association["email"]),
        "foreign_producer": encabezados(other_ranch["email"]),
        "foreign_technician": encabezados(foreign_association["email"]),
        "worker": encabezados(worker_email),
        "veterinarian": encabezados(vet_email),
    }


def create_late_birth(users):
    """Madre nueva para cada parto, evitando la regla de intervalo de 120 días."""
    mother = client.post(
        f"/ranchos/{users['ranch_id']}/animales", headers=users["producer"],
        json={"folio": "HU31-" + sufijo(), "sexo": "H", "categoria": "vientre",
              "motivo_ingreso": "registro_inicial", "raza_id": 1,
              "fecha_nacimiento": "2021-01-01"},
    )
    assert mother.status_code == 201, mother.text
    photo_id = str(uuid4())
    response = client.post(
        f"/ranchos/{users['ranch_id']}/altas-extemporaneas",
        headers=users["technician"],
        json={
            "id": str(uuid4()),
            "madre_id": mother.json()["id"],
            "fecha_parto": str(hoy_jalisco() - timedelta(days=40)),
            "observaciones": "Texto original de la captura HU-31",
            "motivo": REASON,
            "crias": [{"sexo": "H", "nacio_vivo": True,
                       "peso_nacimiento_kg": 3.4}],
            "fotos": [{"id": photo_id, "sha256": hashlib.sha256(b"hu31 fixture").hexdigest(),
                       "mime": "image/jpeg", "tamano_bytes": 1234}],
        },
    )
    assert response.status_code == 201, response.text
    return response.json()


def apply_observation_correction(users, birth_id, observation):
    """Fixture de corrección aplicada: solicitante y aprobador son distintos.

    estado_subida=subida solo representa metadata del fixture; no afirma que
    exista un archivo físico. Permite comprobar el enlace de consulta sin llamar
    al almacenamiento. La regla real de subida pertenece a HU-05/HU-28.
    """
    correction_id, photo_id = str(uuid4()), str(uuid4())
    reason = "Corrección documentada de la observación: " + observation
    with como(users["producer_id"]) as conn:
        conn.execute(text("""
            INSERT INTO correccion
                (id, rancho_id, tipo, parto_id, motivo, datos_propuestos, solicitada_por)
            VALUES (:id, :r, 'correccion_datos', :p, :m, CAST(:datos AS jsonb),
                    fn_usuario_actual())
        """), {"id": correction_id, "r": users["ranch_id"], "p": birth_id,
                "m": reason, "datos": json.dumps({"observaciones": observation})})
        conn.execute(text("""
            INSERT INTO foto_evidencia
                (id, rancho_id, correccion_id, ruta, sha256, mime, bytes,
                 estado_subida, subida_en)
            VALUES (:id, :r, :c, :ruta, :sha, 'image/jpeg', 1234, 'subida', now())
        """), {"id": photo_id, "r": users["ranch_id"], "c": correction_id,
                "ruta": f"hu31-fixture/{correction_id}/{photo_id}.jpg",
                "sha": hashlib.sha256(observation.encode()).hexdigest()})
    with como(users["technician_id"]) as conn:
        conn.execute(text("UPDATE correccion SET estado = 'aprobada' WHERE id = :c"),
                     {"c": correction_id})
        conn.execute(text("SELECT fn_iniciar_correccion(:c)"), {"c": correction_id})
        conn.execute(text("UPDATE parto SET observaciones = :o WHERE id = :p"),
                     {"o": observation, "p": birth_id})
        conn.execute(text("SELECT fn_finalizar_correccion(:c)"), {"c": correction_id})
        conn.execute(text("SET CONSTRAINTS ALL IMMEDIATE"))
    return correction_id, photo_id, reason


def read_audit(birth_id, headers, **params):
    return client.get(f"/partos/{birth_id}/bitacora", headers=headers, params=params)


def test_productor_y_tecnico_consultan_alta_con_aprobador_y_evidencia(audit_users):
    birth = create_late_birth(audit_users)
    for role in ("producer", "technician"):
        response = read_audit(birth["id"], audit_users[role])
        assert response.status_code == 200, response.text
        payload = response.json()
        assert payload["parto_id"] == birth["id"]
        assert payload["rancho_id"] == audit_users["ranch_id"]
        assert payload["total"] == 1
        item, = payload["items"]
        assert item["id"] == birth["correccion_id"]
        assert item["tipo"] == "alta_extemporanea"
        assert item["datos_antes"] is None  # el parto aún no existía
        assert item["datos_despues"]["parto"]["id"] == birth["id"]
        assert len(item["datos_despues"]["crias"]) == 1
        assert item["motivo"] == REASON
        assert item["aprobada_por"]["id"] == audit_users["technician_id"]
        assert item["aprobada_por"]["nombre"]
        assert set(item["aprobada_por"]) == {"id", "nombre"}
        assert item["aprobada_en"] and item["aplicada_en"]
        photo, = item["fotos"]
        assert photo["id"] == birth["fotos"][0]["id"]
        assert photo["estado_subida"] == "pendiente"
        assert photo["url_consulta"] is None


def test_dos_correcciones_conservan_original_y_orden_y_paginacion(audit_users):
    birth = create_late_birth(audit_users)
    first_id, first_photo, first_reason = apply_observation_correction(
        audit_users, birth["id"], "Primera observación corregida",
    )
    second_id, second_photo, second_reason = apply_observation_correction(
        audit_users, birth["id"], "Segunda observación corregida",
    )
    response = read_audit(birth["id"], audit_users["producer"])
    assert response.status_code == 200, response.text
    payload = response.json()
    assert payload["total"] == 3
    assert [item["id"] for item in payload["items"]] == [
        birth["correccion_id"], first_id, second_id,
    ]
    first, second = payload["items"][1:]
    assert first["datos_antes"]["parto"]["observaciones"] == "Texto original de la captura HU-31"
    assert first["datos_despues"]["parto"]["observaciones"] == "Primera observación corregida"
    assert second["datos_antes"]["parto"]["observaciones"] == "Primera observación corregida"
    assert second["datos_despues"]["parto"]["observaciones"] == "Segunda observación corregida"
    assert first["motivo"] == first_reason and second["motivo"] == second_reason
    assert first["fotos"][0]["url_consulta"] == f"/fotos/{first_photo}/url"
    assert second["fotos"][0]["url_consulta"] == f"/fotos/{second_photo}/url"
    page = read_audit(birth["id"], audit_users["producer"], limite=1, desplazamiento=1)
    assert page.status_code == 200, page.text
    assert page.json()["total"] == 3
    assert [item["id"] for item in page.json()["items"]] == [first_id]


@pytest.mark.parametrize("role", ["foreign_producer", "foreign_technician"])
def test_rancho_ajeno_no_revela_parto_ni_bitacora(audit_users, role):
    birth = create_late_birth(audit_users)
    existing = read_audit(birth["id"], audit_users[role])
    missing = read_audit(str(uuid4()), audit_users[role])
    assert existing.status_code == missing.status_code == 404
    assert existing.json() == missing.json()


@pytest.mark.parametrize("role", ["worker", "veterinarian"])
def test_lectores_sin_rol_de_auditoria_reciben_403(audit_users, role):
    birth = create_late_birth(audit_users)
    # Tienen lectura del rancho, pero RF-19 limita esta consulta a Productor/Técnico.
    assert client.get(f"/partos/{birth['id']}", headers=audit_users[role]).status_code == 200
    assert read_audit(birth["id"], audit_users[role]).status_code == 403


def test_consulta_sin_sesion_no_expone_auditoria(audit_users):
    birth = create_late_birth(audit_users)
    assert read_audit(birth["id"], {}).status_code == 401


@pytest.mark.parametrize("role", ["producer", "technician"])
def test_no_hay_escritura_en_bitacora_y_el_historial_permanece(audit_users, role):
    birth = create_late_birth(audit_users)
    path = f"/partos/{birth['id']}/bitacora"
    before = read_audit(birth["id"], audit_users[role])
    assert before.status_code == 200, before.text
    for method in ("POST", "PUT", "PATCH", "DELETE"):
        response = client.request(method, path, headers=audit_users[role], json={})
        assert response.status_code == 405, (method, response.text)
    after = read_audit(birth["id"], audit_users[role])
    assert after.status_code == 200, after.text
    assert after.json() == before.json()


def test_solicitud_sin_aplicar_no_se_presenta_como_correccion_realizada(audit_users):
    birth = create_late_birth(audit_users)
    pending_id = str(uuid4())
    with como(audit_users["producer_id"]) as conn:
        conn.execute(text("""
            INSERT INTO correccion
                (id, rancho_id, tipo, parto_id, motivo, datos_propuestos, solicitada_por)
            VALUES (:id, :r, 'correccion_datos', :p, 'Solicitud todavía pendiente',
                    '{}'::jsonb, fn_usuario_actual())
        """), {"id": pending_id, "r": audit_users["ranch_id"], "p": birth["id"]})
    response = read_audit(birth["id"], audit_users["producer"])
    assert response.status_code == 200, response.text
    assert response.json()["total"] == 1
    assert pending_id not in {item["id"] for item in response.json()["items"]}
