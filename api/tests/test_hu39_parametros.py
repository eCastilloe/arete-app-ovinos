"""HU-39 · Parámetros del rancho para los avisos locales (RF-11, RF-21).

  GET /ranchos/{rancho_id}/parametros

La app los necesita para calcular los avisos sin internet (días de aviso de parto, días de
destete y zona horaria). Antes solo llegaban bajando todo el rancho con /sync/pull.
Las pruebas marcadas @bd necesitan la rama dev de Neon (.env).
"""
from sqlalchemy import text

from app.main import app
from app.schemas.parametros import ParametrosRancho
from tests.utilidades import (
    bd, client, como, crear_encargado_directo, crear_rancho_con_productor, encabezados,
)

RUTA = "/ranchos/{rancho_id}/parametros"
CAMPOS = ["zona_horaria", "dias_gestacion", "ventana_parto_dias", "aviso_parto_dias_antes",
          "dias_alerta_destete", "horas_gracia_sync", "intervalo_min_partos"]


def test_la_ruta_esta_documentada_en_openapi():
    # app.routes no muestra las rutas de los routers incluidos con FastAPI 0.163; OpenAPI sí.
    assert "get" in app.openapi()["paths"][RUTA]


def _con_fila(rancho, **valores):
    """Crea (o ajusta) la fila de parámetros con la identidad del productor, como lo haría RLS."""
    sets = ", ".join(f"{c} = :{c}" for c in valores)
    with como(rancho["productor_id"]) as conn:
        conn.execute(text("INSERT INTO parametros_rancho (rancho_id) VALUES (:r) ON CONFLICT DO NOTHING"),
                     {"r": rancho["rancho_id"]})
        if valores:
            conn.execute(text(f"UPDATE parametros_rancho SET {sets} WHERE rancho_id = :r"),
                         {"r": rancho["rancho_id"], **valores})


def _de_la_bd(rancho):
    with como(rancho["productor_id"]) as conn:
        return dict(conn.execute(text(f"SELECT {', '.join(CAMPOS)} FROM parametros_rancho WHERE rancho_id = :r"),
                                 {"r": rancho["rancho_id"]}).mappings().one())


@bd
def test_el_productor_lee_los_parametros_de_su_rancho():
    r = crear_rancho_con_productor()
    _con_fila(r, dias_alerta_destete=60, aviso_parto_dias_antes=10)
    resp = client.get(f"/ranchos/{r['rancho_id']}/parametros", headers=encabezados(r["email"]))
    assert resp.status_code == 200, resp.text
    datos = resp.json()
    assert datos["rancho_id"] == r["rancho_id"]
    assert datos["dias_alerta_destete"] == 60
    assert datos["aviso_parto_dias_antes"] == 10
    assert datos["zona_horaria"] == "America/Mexico_City"
    assert set(CAMPOS) <= set(datos)


@bd
def test_un_encargado_sin_permisos_tambien_los_lee():
    # Es lectura: los avisos corren en el celular de cualquier miembro del rancho.
    r = crear_rancho_con_productor()
    _con_fila(r, dias_alerta_destete=90)
    _, email = crear_encargado_directo(r["rancho_id"], puede_capturar=False)
    resp = client.get(f"/ranchos/{r['rancho_id']}/parametros", headers=encabezados(email))
    assert resp.status_code == 200, resp.text
    assert resp.json()["dias_alerta_destete"] == 90


@bd
def test_otro_rancho_da_404():
    propio = crear_rancho_con_productor()
    ajeno = crear_rancho_con_productor()
    _con_fila(ajeno)
    resp = client.get(f"/ranchos/{ajeno['rancho_id']}/parametros", headers=encabezados(propio["email"]))
    assert resp.status_code == 404


@bd
def test_sin_fila_de_parametros_regresa_los_valores_de_la_bd():
    # Un rancho sin fila (p. ej. creado antes de HU-09) usa los DEFAULT de la tabla.
    r = crear_rancho_con_productor()
    resp = client.get(f"/ranchos/{r['rancho_id']}/parametros", headers=encabezados(r["email"]))
    assert resp.status_code == 200, resp.text
    _con_fila(r)
    assert {c: resp.json()[c] for c in CAMPOS} == _de_la_bd(r)


@bd
def test_los_valores_por_omision_del_esquema_son_los_de_la_tabla():
    # Si alguien cambia un DEFAULT en la BD, esta prueba avisa que hay que cambiarlo aquí también.
    r = crear_rancho_con_productor()
    _con_fila(r)
    omision = ParametrosRancho(rancho_id=r["rancho_id"]).model_dump()
    assert {c: omision[c] for c in CAMPOS} == _de_la_bd(r)
