"""HU-45 · Carga real a la BD: crea animales, partos y pesajes sin errores de triggers y se puede reejecutar."""
from datetime import datetime

import pytest
from openpyxl import Workbook
from sqlalchemy import text

from scripts.semilla_sabana import cargar, hoy_jalisco, leer_sabana, planear
from tests.test_hu45_semilla import ENCABEZADOS, fila
from tests.utilidades import PASSWORD, bd, como, sufijo
from app.db import engine


@pytest.fixture()
def sabana(tmp_path):
    corte = datetime(2026, 11, 18, 19, 0)
    filas = [
        fila(A="OV-001", D=datetime(2022, 3, 1), S="Dorper", W="Hembra", X=corte),
        fila(A="SEM-01", D=datetime(2021, 5, 10), K=90, L=34, S="Dorper", W="Macho", X=corte),
        fila(A="OV-101", D=datetime(2026, 6, 1), E=datetime(2026, 8, 15), H=4.2, I=28.5, M=22.0,
             P="SEM-01", R="OV-001", U="MN", W="Hembra", X=corte),
        fila(A="OV-102", D=datetime(2026, 6, 1), E=datetime(2026, 8, 15), H=4.5, M=23.0,
             P="SEM-01", R="OV-001", W="Macho", X=corte),
        fila(A="OV-201", D=datetime(2026, 10, 20), R="EXT-77", W="Hembra", X=corte),
    ]
    wb = Workbook()
    wb.active.append(ENCABEZADOS)
    for f in filas:
        wb.active.append(f)
    ruta = tmp_path / "sabana.xlsx"
    wb.save(ruta)
    return str(ruta)


def _cargar(plan, nombres):
    return cargar(plan, asociacion=nombres["aso"], rancho=nombres["rancho"],
                  email_tecnico=nombres["tec"], email_productor=nombres["prod"],
                  pedir_password=lambda: PASSWORD)


@bd
def test_carga_completa_y_reejecucion_sin_duplicar(sabana):
    s = sufijo()
    nombres = {"aso": f"Asociación semilla {s}", "rancho": f"Rancho semilla {s}",
               "tec": f"tec-{s}@prueba.mx", "prod": f"prod-{s}@prueba.mx"}
    registros, _ = leer_sabana(sabana)
    plan = planear(registros, hoy=hoy_jalisco())

    r1 = _cargar(plan, nombres)
    assert r1.fallos == []
    assert r1.contadores["animales_creados"] == 5
    assert r1.contadores["partos_creados"] == 1
    assert r1.contadores["destetes_creados"] == 2
    assert r1.contadores["pesajes_creados"] >= 4  # d120, evaluación y los dos pesos de destete

    r2 = _cargar(plan, nombres)
    assert r2.fallos == []
    assert r2.contadores["animales_creados"] == 0 and r2.contadores["animales_ya_existian"] == 5
    assert r2.contadores["partos_creados"] == 0 and r2.contadores["partos_ya_existian"] == 1
    assert r2.contadores["pesajes_creados"] == 0 and r2.contadores["destetes_creados"] == 0

    with engine.begin() as conn:
        tec = conn.execute(text("SELECT id FROM usuario WHERE email = :e"), {"e": nombres["tec"]}).scalar_one()
        rancho = conn.execute(text("SELECT id FROM rancho WHERE nombre = :n"), {"n": nombres["rancho"]}).scalar_one()
    with como(str(tec)) as conn:
        q = lambda sql, **p: conn.execute(text(sql), {"r": rancho, **p})
        assert q("SELECT count(*) FROM animal WHERE rancho_id = :r AND NOT es_externo").scalar_one() == 5
        assert q("SELECT count(*) FROM animal WHERE rancho_id = :r AND es_externo").scalar_one() == 1
        parto = q("SELECT alta_extemporanea, crias_nacidas, tipo_parto FROM parto WHERE rancho_id = :r").mappings().one()
        assert (parto["alta_extemporanea"], parto["crias_nacidas"], parto["tipo_parto"]) == (True, 2, "gemelar")
        assert q("SELECT estado_reproductivo FROM animal WHERE rancho_id = :r AND folio = 'OV-001'").scalar_one() == "vacia"
        fila101 = q('SELECT * FROM v_sabana WHERE rancho_id = :r AND "A_folio" = \'OV-101\'').mappings().one()
        assert float(fila101["I_peso_120"]) == 28.5 and float(fila101["M_peso_destete"]) == 22.0
        assert float(fila101["H_peso_nacimiento"]) == 4.2
        assert float(q('SELECT "L_circ_testicular" FROM v_sabana WHERE rancho_id = :r AND "A_folio" = \'SEM-01\'').scalar_one()) == 34
