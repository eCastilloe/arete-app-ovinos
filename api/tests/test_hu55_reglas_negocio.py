"""HU-55 · Pruebas automatizadas de reglas de negocio (RNF-03, RNF-06).

CA-N03.3: cada regla anti-fraude RN-03 a RN-06 y RN-09 tiene al menos una prueba en verde.
CA-N06.2: un parto a las 23:30 del último día del mes (hora de Jalisco) se evalúa con
America/Mexico_City y no con UTC.

Este archivo:
  1. Lleva la matriz regla → pruebas. Si alguien renombra o borra una de esas pruebas, falla.
  2. Prueba CA-N06.2 en la API con el reloj congelado (sin BD; corre en CI).
  3. Prueba en el trigger de la BD que RN-03 usa la zona del rancho y que por omisión es
     America/Mexico_City (@bd: necesita el .env de la rama dev).
"""
import importlib
from datetime import date, datetime
from zoneinfo import ZoneInfo

import pytest
from pydantic import ValidationError
from sqlalchemy import text
from sqlalchemy.exc import DBAPIError

import app.schemas.animal as animal_schema
from app.schemas.parto import PartoCrear
from tests.test_hu24_partos import VIVA_H, foto
from tests.utilidades import bd, como, crear_animal, crear_rancho_con_productor

JALISCO = ZoneInfo("America/Mexico_City")

# ---------- 1. Matriz regla → pruebas (CA-N03.3) ----------

MATRIZ = {
    "RN-03 · parto solo en el mes en curso": [
        "test_hu24_partos::test_parto_de_mes_cerrado_da_409",
        "test_hu29_alta_extemporanea::test_el_productor_sigue_sin_poder_registrar_mes_cerrado",
        "test_hu41_sync::test_parto_de_mes_cerrado_fuera_de_gracia_se_rechaza_con_ov002",
        "test_hu55_reglas_negocio::test_23_30_del_ultimo_dia_del_mes_sigue_siendo_ese_mes",
        "test_hu55_reglas_negocio::test_el_trigger_usa_la_zona_del_rancho_y_no_utc",
    ],
    "RN-04 · parto guardado bloqueado para Productor y Encargado": [
        "test_hu24_partos::test_parto_guardado_no_se_edita_ni_se_borra",
        "test_hu28_correcciones::test_el_productor_sigue_sin_poder_editar_el_parto",
        "test_hu17_animales::test_nacimiento_bloqueado_de_cria_da_403_con_mensaje",
    ],
    "RN-05 · solo la Asociación corrige o da altas fuera de ventana, con foto y motivo": [
        "test_hu28_correcciones::test_productor_y_encargado_reciben_403",
        "test_hu28_correcciones::test_sin_foto_se_rechaza",
        "test_hu28_correcciones::test_sin_motivo_o_motivo_corto_se_rechaza",
        "test_hu29_alta_extemporanea::test_tecnico_da_de_alta_parto_de_mes_cerrado",
        "test_hu29_alta_extemporanea::test_productor_recibe_403",
    ],
    "RN-06 · una corrección nunca sobrescribe el original": [
        "test_hu28_correcciones::test_parto_de_3_crias_se_corrige_a_2_y_la_tercera_queda_anulada",
        "test_hu31_bitacora::test_returns_original_final_reason_actor_and_photo_without_modifying_snapshots",
    ],
    "RN-09 · fecha probable de parto = monta + 150 (148–152)": [
        "test_hu37_reproduccion::test_ia_calcula_ventana_148_a_152",
        "test_hu37_reproduccion::test_monta_en_grupo_varias_hembras",
    ],
}


@pytest.mark.parametrize("regla", MATRIZ)
def test_cada_regla_tiene_pruebas_que_existen(regla):
    assert MATRIZ[regla], f"{regla} no tiene pruebas"
    for ref in MATRIZ[regla]:
        modulo, funcion = ref.split("::")
        prueba = getattr(importlib.import_module(f"tests.{modulo}"), funcion, None)
        assert callable(prueba), f"{regla}: no existe {ref} (¿se renombró o se borró?)"


# ---------- 2. CA-N06.2 en la API: reloj congelado, sin BD ----------

NOCHE = datetime(2026, 11, 30, 23, 30, tzinfo=JALISCO)  # en UTC ya es 1 dic, 05:30


class RelojCongelado(datetime):
    @classmethod
    def now(cls, tz=None):
        return NOCHE.astimezone(tz) if tz else NOCHE.replace(tzinfo=None)


def _parto(fecha):
    return {"madre_id": "00000000-0000-0000-0000-000000000001", "fecha_parto": str(fecha),
            "metodo_concepcion": "MN", "crias": [VIVA_H], "fotos": [foto()]}


def test_23_30_del_ultimo_dia_del_mes_sigue_siendo_ese_mes(monkeypatch):  # CA-N06.2
    monkeypatch.setattr(animal_schema, "datetime", RelojCongelado)
    assert NOCHE.astimezone(ZoneInfo("UTC")).date() == date(2026, 12, 1)
    assert animal_schema.hoy_jalisco() == date(2026, 11, 30)
    # El parto de esa noche es de noviembre: se acepta.
    assert PartoCrear.model_validate(_parto(date(2026, 11, 30))).fecha_parto == date(2026, 11, 30)
    # Con UTC ya sería 1 de diciembre; en Jalisco todavía es futuro.
    with pytest.raises(ValidationError, match="no puede ser futura"):
        PartoCrear.model_validate(_parto(date(2026, 12, 1)))


# ---------- 3. RN-03 en el trigger de la BD: zona del rancho ----------

def _rancho_con_zona(zona: str | None):
    r = crear_rancho_con_productor()
    if zona:
        with como(r["productor_id"]) as conn:
            conn.execute(text("INSERT INTO parametros_rancho (rancho_id, zona_horaria) VALUES (:r, :z)"),
                         {"r": r["rancho_id"], "z": zona})
    r["madre"] = crear_animal(r["productor_id"], r["rancho_id"], sexo="H", categoria="vientre",
                              fecha_nacimiento=date(2022, 1, 1))
    return r


class _Deshacer(Exception):
    """Para salir del bloque y deshacer: el parto se valida pero no se guarda."""


def _alta_de_parto(r, fecha: date):
    """Inserta un parto directo en la BD y lo deshace. None si el trigger lo acepta; el SQLSTATE si no."""
    try:
        with como(r["productor_id"]) as conn:
            conn.execute(text("""INSERT INTO parto (rancho_id, madre_id, fecha_parto, crias_nacidas,
                                                    crias_vivas, capturado_en)
                                 VALUES (:r, :m, :f, 1, 1, now())"""),
                         {"r": r["rancho_id"], "m": r["madre"], "f": fecha})
            raise _Deshacer  # antes del COMMIT: no corren los triggers diferidos (crías y foto)
    except _Deshacer:
        return None
    except DBAPIError as e:
        return getattr(e.orig, "sqlstate", None)


@bd
def test_el_trigger_usa_la_zona_del_rancho_y_no_utc():  # RN-03 / CA-N06.2
    # UTC+14 y UTC−12 están separados 26 horas: sus fechas locales siempre son distintas,
    # sin importar a qué hora corra la prueba.
    adelantado = _rancho_con_zona("Pacific/Kiritimati")  # UTC+14
    atrasado = _rancho_con_zona("Etc/GMT+12")            # UTC−12 (el signo de Etc/ va al revés)
    hoy_adelantado = datetime.now(ZoneInfo("Pacific/Kiritimati")).date()
    assert _alta_de_parto(adelantado, hoy_adelantado) is None
    # Para el rancho en UTC−12 esa fecha todavía no llega.
    assert _alta_de_parto(atrasado, hoy_adelantado) == "OV002"


@bd
def test_sin_parametros_el_trigger_usa_hora_de_jalisco():  # CA-N06.2
    r = _rancho_con_zona(None)  # sin fila en parametros_rancho
    assert _alta_de_parto(r, datetime.now(JALISCO).date()) is None
    with como(r["productor_id"]) as conn:
        conn.execute(text("INSERT INTO parametros_rancho (rancho_id) VALUES (:r)"), {"r": r["rancho_id"]})
        zona = conn.execute(text("SELECT zona_horaria FROM parametros_rancho WHERE rancho_id = :r"),
                            {"r": r["rancho_id"]}).scalar_one()
    assert zona == "America/Mexico_City"
