"""HU-15 · Batería de pruebas de autorización (RNF-02, CA-N02.1, criterio de éxito 3).

Un usuario de otro rancho (y un técnico de otra asociación) ataca cada endpoint de la API
con IDs del rancho R2. Todo debe responder 403 o 404 sin mostrar datos de R2.

La lista de endpoints sale del OpenAPI: si alguien agrega uno y no lo pone en ATAQUES
(o en EXCLUIDOS con su motivo), test_tabla_cubre_todo_openapi falla y dice cuál.
Las pruebas marcadas @bd necesitan BD: el .env de la rama dev o el Postgres del CI.
"""
import hashlib
import os
import uuid
from dataclasses import dataclass
from typing import Callable

import pytest
from sqlalchemy import text
from sqlalchemy.exc import DBAPIError

from app.almacenamiento import obtener_almacenamiento
from app.db import engine
from app.main import app
from app.schemas.animal import hoy_jalisco
from app.seguridad import crear_access_token
from tests.test_hu05_fotos import StorageFalso
from tests.test_hu24_partos import VIVA_H, VIVO_M, foto
from tests.utilidades import (
    bd, client, como, crear_animal, crear_asociacion_con_tecnico, crear_encargado_directo,
    crear_rancho_con_productor, encabezados, sufijo,
)

METODOS = {"get", "post", "put", "patch", "delete"}
HOY = str(hoy_jalisco())


@dataclass(frozen=True)
class Ataque:
    quien: str                                        # "atacante" o "tecnico_ajeno"
    params: Callable[[dict], dict]                    # parámetros de ruta con IDs de R2
    cuerpo: Callable[[dict], dict] | None = None      # cuerpo válido para su esquema
    query: Callable[[dict], dict] | None = None


# Endpoints que no son de un rancho: no hay nada de R2 que atacar.
EXCLUIDOS = {
    ("GET", "/salud"): "público: estado del servicio",
    ("GET", "/razas"): "catálogo público, igual para todos",
    ("POST", "/auth/login"): "público: inicio de sesión",
    ("POST", "/auth/refresh"): "solo con el refresh token propio",
    ("GET", "/auth/yo"): "devuelve solo los datos del propio usuario",
    ("POST", "/ranchos"): "alta de rancho de la Asociación; no recibe un rancho existente",
}

def _r2(e): return {"rancho_id": e["r2"]}
def _animal(e): return {"animal_id": e["animal"]}
def _parto(e): return {"parto_id": e["parto"]}
def _correccion(e): return {"correccion_id": e["correccion"]}
def _foto(e): return {"foto_id": e["foto"]}


ATAQUES: dict[tuple[str, str], Ataque] = {
    # Animales de R2 por su ID (CA-04.3)
    ("GET", "/animales/{animal_id}"): Ataque("atacante", _animal),
    ("PATCH", "/animales/{animal_id}"): Ataque("atacante", _animal, lambda e: {"version": 1, "nombre": "Hackeada"}),
    ("POST", "/animales/{animal_id}/baja"): Ataque("atacante", _animal, lambda e: {"tipo": "venta", "fecha": HOY}),
    ("GET", "/animales/{animal_id}/pesos"): Ataque("atacante", _animal),
    # Partos de R2 (RN-04: PUT/PATCH/DELETE no existen para nadie)
    ("GET", "/partos/{parto_id}"): Ataque("atacante", _parto),
    ("PUT", "/partos/{parto_id}"): Ataque("atacante", _parto),
    ("PATCH", "/partos/{parto_id}"): Ataque("atacante", _parto),
    ("DELETE", "/partos/{parto_id}"): Ataque("atacante", _parto),
    ("GET", "/partos/{parto_id}/bitacora"): Ataque("atacante", _parto),
    # Correcciones y altas: las usa la Asociación, así que ataca un técnico de OTRA asociación
    ("POST", "/partos/{parto_id}/correcciones"): Ataque("tecnico_ajeno", _parto, lambda e: {
        "motivo": "Intento de corregir un parto de otra asociación", "fotos": [foto()],
        "crias": [VIVA_H | {"orden": 1}, VIVO_M]}),
    ("GET", "/correcciones/{correccion_id}"): Ataque("tecnico_ajeno", _correccion),
    ("POST", "/correcciones/{correccion_id}/aplicar"): Ataque("tecnico_ajeno", _correccion),
    ("POST", "/correcciones/{correccion_id}/rechazar"): Ataque("tecnico_ajeno", _correccion,
                                                             lambda e: {"comentario": "Rechazo desde otra asociación"}),
    ("POST", "/ranchos/{rancho_id}/altas-extemporaneas"): Ataque("tecnico_ajeno", _r2, lambda e: {
        "madre_id": e["hembra"], "fecha_parto": "2026-01-15", "motivo": "Parto atrasado de otra asociación",
        "metodo_concepcion": "MN", "crias": [VIVA_H], "fotos": [foto()]}),
    # Reproducción
    ("PATCH", "/empadres/{evento_id}/diagnostico"): Ataque("atacante", lambda e: {"evento_id": e["empadre"]},
                                                           lambda e: {"prenez_estado": "vacia"}),
    ("POST", "/ranchos/{rancho_id}/empadres"): Ataque("atacante", _r2, lambda e: {
        "hembra_ids": [e["hembra"]], "metodo": "IA", "fecha_inicio": HOY}),
    ("GET", "/ranchos/{rancho_id}/empadres"): Ataque("atacante", _r2),
    ("GET", "/ranchos/{rancho_id}/partos-esperados"): Ataque("atacante", _r2),
    # Fotos de evidencia de R2 (CA-N02.3)
    ("POST", "/fotos/firma"): Ataque("atacante", lambda e: {}, lambda e: {
        "foto_id": str(uuid.uuid4()), "entidad": "parto", "entidad_id": e["parto"],
        "sha256": hashlib.sha256(os.urandom(16)).hexdigest(), "mime": "image/jpeg", "tamano_bytes": 1000}),
    ("POST", "/fotos/{foto_id}/confirmar"): Ataque("atacante", _foto),
    ("GET", "/fotos/{foto_id}/url"): Ataque("atacante", _foto),
    # Todo lo que cuelga de /ranchos/R2
    ("POST", "/ranchos/{rancho_id}/animales"): Ataque("atacante", _r2, lambda e: {
        "folio": "INTRUSO-" + sufijo(), "sexo": "H", "categoria": "vientre", "motivo_ingreso": "compra"}),
    ("GET", "/ranchos/{rancho_id}/animales"): Ataque("atacante", _r2),
    ("POST", "/ranchos/{rancho_id}/destetes"): Ataque("atacante", _r2, lambda e: {
        "cria_id": e["cria"], "fecha": HOY, "peso_kg": 15, "destino": "engorda"}),
    ("POST", "/ranchos/{rancho_id}/encargados"): Ataque("atacante", _r2, lambda e: {
        "nombre": "Intruso", "email": f"intruso-{sufijo()}@prueba.mx", "password": "Prueba123!"}),
    ("GET", "/ranchos/{rancho_id}/encargados"): Ataque("atacante", _r2),
    ("PATCH", "/ranchos/{rancho_id}/encargados/{usuario_id}"): Ataque(
        "atacante", lambda e: {"rancho_id": e["r2"], "usuario_id": e["encargado"]}, lambda e: {"puede_editar": True}),
    ("GET", "/ranchos/{rancho_id}/indicadores"): Ataque("atacante", _r2),
    ("GET", "/ranchos/{rancho_id}/parametros"): Ataque("atacante", _r2),
    ("POST", "/ranchos/{rancho_id}/partos"): Ataque("atacante", _r2, lambda e: {
        "madre_id": e["hembra"], "fecha_parto": HOY, "metodo_concepcion": "MN", "crias": [VIVA_H], "fotos": [foto()]}),
    ("GET", "/ranchos/{rancho_id}/partos"): Ataque("atacante", _r2),
    ("POST", "/ranchos/{rancho_id}/pesajes"): Ataque("atacante", _r2, lambda e: {
        "animal_id": e["animal"], "fecha": HOY, "tipo": "control", "peso_kg": 40}),
    ("GET", "/ranchos/{rancho_id}/pesajes"): Ataque("atacante", _r2, query=lambda e: {"animal_id": e["animal"]}),
    ("GET", "/ranchos/{rancho_id}/sabana"): Ataque("atacante", _r2),
    # Sincronización
    ("GET", "/sync/pull"): Ataque("atacante", lambda e: {}, query=lambda e: {"rancho_id": e["r2"]}),
    ("POST", "/sync/push"): Ataque("atacante", lambda e: {}, lambda e: {
        "dispositivo_id": e["dispositivo"], "operaciones": [{
            "op_id": str(uuid.uuid4()), "rancho_id": e["r2"], "entidad": "animal", "entidad_id": e["animal"],
            "tipo": "actualizar", "version_base": 1, "capturado_en": f"{HOY}T08:00:00-06:00",
            "payload": {"nombre": "Hackeada"}}]}),
}


# ---------- Escenario: R1 (atacante), R2 (víctima) y un técnico de otra asociación ----------

@pytest.fixture(scope="module")
def escena():
    if "localhost/x" in os.environ.get("DATABASE_URL", "localhost/x"):
        pytest.skip("Sin BD real: carga el .env de la rama dev o corre en CI")
    app.dependency_overrides[obtener_almacenamiento] = lambda: StorageFalso()
    try:
        r1 = crear_rancho_con_productor("Rancho atacante")
        ajena = crear_asociacion_con_tecnico("tecnico")          # sin ranchos
        aso2 = crear_asociacion_con_tecnico("tecnico")           # la asociación de R2
        r2 = crear_rancho_con_productor("Rancho victima")
        with engine.begin() as conn:
            conn.execute(text("UPDATE rancho SET asociacion_id = :a WHERE id = :r"),
                         {"a": aso2["asociacion_id"], "r": r2["rancho_id"]})
            nombre_r2 = conn.execute(text("SELECT nombre FROM rancho WHERE id = :r"),
                                     {"r": r2["rancho_id"]}).scalar_one()
        h_prod2 = encabezados(r2["email"])
        folio_r2 = "R2-" + sufijo()
        animal = crear_animal(r2["productor_id"], r2["rancho_id"], folio=folio_r2, sexo="H",
                              categoria="vientre", fecha_nacimiento="2022-01-01")
        hembra = crear_animal(r2["productor_id"], r2["rancho_id"], sexo="H", categoria="vientre",
                              fecha_nacimiento="2022-01-01")
        p = client.post(f"/ranchos/{r2['rancho_id']}/partos", headers=h_prod2, json={
            "madre_id": animal, "fecha_parto": HOY, "metodo_concepcion": "MN",
            "crias": [VIVA_H], "fotos": [foto()]})
        assert p.status_code == 201, p.text
        parto = p.json()
        c = client.post(f"/partos/{parto['id']}/correcciones", headers=encabezados(aso2["email"]), json={
            "motivo": "Corrección legítima de la asociación de R2", "fotos": [foto()],
            "crias": [VIVA_H | {"orden": 1}, VIVO_M]})
        assert c.status_code == 201, c.text
        em = client.post(f"/ranchos/{r2['rancho_id']}/empadres", headers=h_prod2, json={
            "hembra_ids": [hembra], "metodo": "IA", "fecha_inicio": HOY})
        assert em.status_code == 201, em.text
        encargado, _ = crear_encargado_directo(r2["rancho_id"])
        yield {
            "r1": r1["rancho_id"], "r2": r2["rancho_id"], "nombre_r2": nombre_r2, "folio": folio_r2,
            "atacante": encabezados(r1["email"]), "tecnico_ajeno": encabezados(ajena["email"]),
            # Control positivo: los dueños legítimos de R2 sí ven lo mismo con los mismos IDs.
            "dueno": {"atacante": h_prod2, "tecnico_ajeno": encabezados(aso2["email"])},
            "productor_r1": r1["productor_id"], "productor_r2": r2["productor_id"], "animal": animal, "hembra": hembra,
            "parto": parto["id"], "cria": parto["crias"][0]["cria_id"], "foto": parto["fotos"][0]["id"],
            "correccion": c.json()["id"], "empadre": _evento_id(em.json()), "encargado": encargado,
            "dispositivo": str(uuid.uuid4()),
        }
    finally:
        app.dependency_overrides.pop(obtener_almacenamiento, None)


def _evento_id(respuesta) -> str:
    """POST /empadres devuelve los eventos creados (uno por hembra)."""
    eventos = respuesta if isinstance(respuesta, list) else respuesta.get("eventos", [respuesta])
    return eventos[0]["id"]


def _atacar(escena, metodo, ruta, ataque: Ataque, headers=None):
    url = ruta.format(**ataque.params(escena))
    return client.request(metodo, url, headers=headers or escena[ataque.quien],
                          json=ataque.cuerpo(escena) if ataque.cuerpo else None,
                          params=ataque.query(escena) if ataque.query else None)


@bd
@pytest.mark.parametrize("metodo, ruta", sorted(k for k in ATAQUES if k != ("POST", "/sync/push")),
                         ids=lambda v: v)
def test_ataque(escena, metodo, ruta):  # CA-N02.1
    resp = _atacar(escena, metodo, ruta, ATAQUES[(metodo, ruta)])
    assert resp.status_code in (403, 404), f"{metodo} {ruta} → {resp.status_code}: {resp.text[:300]}"
    assert escena["folio"] not in resp.text and escena["nombre_r2"] not in resp.text


def rutas_openapi() -> set[tuple[str, str]]:
    return {(m.upper(), ruta) for ruta, ops in app.openapi()["paths"].items() for m in ops if m in METODOS}


def test_tabla_cubre_todo_openapi():
    rutas = rutas_openapi()
    cubiertas = set(ATAQUES) | set(EXCLUIDOS)
    faltan, sobran = sorted(rutas - cubiertas), sorted(cubiertas - rutas)
    assert not faltan and not sobran, (
        f"Endpoints sin ataque ni exclusión ({len(faltan)}): {faltan}\nEn la tabla pero ya no existen: {sobran}")


@bd
@pytest.mark.parametrize("ruta", sorted(r for m, r in ATAQUES if m == "GET"), ids=lambda v: v)
def test_control_el_dueno_si_ve_lo_mismo(escena, ruta):
    """Si el dueño de R2 no recibe 403/404 con los mismos IDs, el 403/404 del atacante es por
    aislamiento y no por un ID mal armado en la batería. (La foto da 409: existe pero no se ha subido.)"""
    ataque = ATAQUES[("GET", ruta)]
    resp = _atacar(escena, "GET", ruta, ataque, headers=escena["dueno"][ataque.quien])
    assert resp.status_code not in (401, 403, 404), f"GET {ruta} como dueño → {resp.status_code}: {resp.text[:300]}"


# ---------- Casos especiales ----------

def _contar(usuario_id, sql, **p) -> int:
    with como(usuario_id) as conn:
        return conn.execute(text(sql), p).scalar_one()


def _version_animal(escena) -> int:
    return _contar(escena["productor_r2"], "SELECT version FROM animal WHERE id = :a", a=escena["animal"])


@bd
def test_sync_push_sobre_r2_se_rechaza_sin_escribir(escena):
    """/sync/push responde 200 con un resultado por operación: aquí el 403/404 va en cada resultado."""
    version_antes = _version_animal(escena)
    nuevo = str(uuid.uuid4())
    op = {"capturado_en": f"{HOY}T08:00:00-06:00", "entidad": "animal"}
    ops = [
        op | {"op_id": str(uuid.uuid4()), "rancho_id": escena["r2"], "entidad_id": escena["animal"],
              "tipo": "actualizar", "version_base": version_antes, "payload": {"nombre": "Hackeada"}},
        op | {"op_id": str(uuid.uuid4()), "rancho_id": escena["r2"], "entidad_id": nuevo, "tipo": "crear",
              "payload": {"folio": "INTRUSO-" + sufijo(), "sexo": "H", "categoria": "vientre", "motivo_ingreso": "compra"}},
        # Referencia cruzada: rancho propio (R1) pero el animal es de R2.
        op | {"op_id": str(uuid.uuid4()), "rancho_id": escena["r1"], "entidad_id": escena["animal"],
              "tipo": "actualizar", "version_base": version_antes, "payload": {"nombre": "Hackeada"}},
    ]
    resp = client.post("/sync/push", headers=escena["atacante"],
                       json={"dispositivo_id": str(uuid.uuid4()), "operaciones": ops})
    assert resp.status_code == 200, resp.text
    assert [r["estado"] for r in resp.json()["resultados"]] == ["rechazada"] * 3, resp.text
    assert escena["folio"] not in resp.text and escena["nombre_r2"] not in resp.text
    assert _version_animal(escena) == version_antes
    assert _contar(escena["productor_r2"], "SELECT count(*) FROM animal WHERE id = :a", a=nuevo) == 0


CRUZADAS = {  # el atacante usa SU rancho (R1) con IDs de R2 en el cuerpo
    "pesajes": (lambda e: {"animal_id": e["animal"], "fecha": HOY, "tipo": "control", "peso_kg": 40},
                "SELECT count(*) FROM pesaje WHERE animal_id = :a", "animal"),
    "destetes": (lambda e: {"cria_id": e["cria"], "fecha": HOY, "peso_kg": 15, "destino": "engorda"},
                 "SELECT count(*) FROM destete WHERE cria_id = :a", "cria"),
    "empadres": (lambda e: {"hembra_ids": [e["hembra"]], "metodo": "IA", "fecha_inicio": HOY},
                 "SELECT count(*) FROM evento_reproductivo WHERE hembra_id = :a", "hembra"),
    "partos": (lambda e: {"madre_id": e["hembra"], "fecha_parto": HOY, "metodo_concepcion": "MN",
                          "crias": [VIVA_H], "fotos": [foto()]},
               "SELECT count(*) FROM parto WHERE madre_id = :a", "hembra"),
}


@bd
@pytest.mark.parametrize("recurso", sorted(CRUZADAS))
def test_referencia_cruzada_no_escribe(escena, recurso):
    cuerpo, conteo, clave = CRUZADAS[recurso]
    antes_r2 = _contar(escena["productor_r2"], conteo, a=escena[clave])
    antes_r1 = _contar(escena["productor_r1"], conteo, a=escena[clave])
    resp = client.post(f"/ranchos/{escena['r1']}/{recurso}", headers=escena["atacante"], json=cuerpo(escena))
    assert not 200 <= resp.status_code < 300, f"{recurso} → {resp.status_code}: {resp.text[:300]}"
    assert escena["folio"] not in resp.text and escena["nombre_r2"] not in resp.text
    assert _contar(escena["productor_r2"], conteo, a=escena[clave]) == antes_r2
    assert _contar(escena["productor_r1"], conteo, a=escena[clave]) == antes_r1


TOKEN = {"Authorization": f"Bearer {crear_access_token(str(uuid.uuid4()))}"}


def test_delete_de_animal_no_existe():  # CA-17.3 / RN-07
    assert client.delete(f"/animales/{uuid.uuid4()}", headers=TOKEN).status_code == 405


@pytest.mark.parametrize("metodo", ["PUT", "PATCH", "DELETE"])
def test_bitacora_no_se_edita_por_api(metodo):  # RF-19
    assert client.request(metodo, f"/partos/{uuid.uuid4()}/bitacora", headers=TOKEN).status_code == 405


@bd
@pytest.mark.parametrize("sql", [
    "UPDATE bitacora_auditoria SET operacion = operacion WHERE rancho_id = :r",
    "DELETE FROM bitacora_auditoria WHERE rancho_id = :r",
], ids=["update", "delete"])
def test_bitacora_no_se_edita_en_la_bd(escena, sql):
    """Ni el dueño del rancho, con el rol de la API, puede cambiar o borrar la bitácora."""
    conteo = "SELECT count(*) FROM bitacora_auditoria WHERE rancho_id = :r"
    antes = _contar(escena["productor_r2"], conteo, r=escena["r2"])
    with pytest.raises(DBAPIError):
        with como(escena["productor_r2"]) as conn:
            conn.execute(text(sql), {"r": escena["r2"]})
    assert _contar(escena["productor_r2"], conteo, r=escena["r2"]) == antes


def test_bd_disponible_en_ci():
    """En CI las pruebas con BD no se pueden saltar: si DATABASE_URL no llega al job, el CI
    saldría en verde sin haber probado el aislamiento."""
    if os.environ.get("CI") == "true":
        assert "localhost/x" not in os.environ.get("DATABASE_URL", "localhost/x"), \
            "El CI corrió sin base de datos: revisa el servicio de Postgres en pruebas-backend.yml"
