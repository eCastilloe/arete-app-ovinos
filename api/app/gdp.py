"""Cálculo de la ganancia diaria de peso, GDP (HU-36 · RF-15).

Funciones puras, sin base de datos: así se prueban con casos borde sin infraestructura.

    GDP = (peso final − peso inicial) / días transcurridos        [kg/día]

Se redondea a 3 decimales, con empate hacia arriba (lejos del cero), igual que el
`round(numeric, 3)` de PostgreSQL con el que la vista v_pesos_gdp calcula la GDP de la Sábana.
"""
from datetime import date
from decimal import ROUND_HALF_UP, Decimal
from typing import Any, Iterable

TRES_DECIMALES = Decimal("0.001")


def _decimal(valor: Any) -> Decimal | None:
    if valor is None:
        return None
    return valor if isinstance(valor, Decimal) else Decimal(str(valor))  # str: 28.5 y no 28.5000000001


def calcular_gdp(peso_inicial: Any, fecha_inicial: date | None,
                 peso_final: Any, fecha_final: date | None) -> Decimal | None:
    """GDP en kg/día entre dos pesos, o None si no se puede calcular.

    No se puede calcular (None, nunca un error ni una división entre cero) cuando falta algún
    peso o fecha, cuando son del mismo día (0 días) o cuando la fecha final es anterior.
    Una pérdida de peso sí da un valor, negativo.
    """
    inicial, final = _decimal(peso_inicial), _decimal(peso_final)
    if inicial is None or final is None or fecha_inicial is None or fecha_final is None:
        return None
    dias = (fecha_final - fecha_inicial).days
    if dias <= 0:
        return None
    return ((final - inicial) / dias).quantize(TRES_DECIMALES, rounding=ROUND_HALF_UP)


def armar_tramos(puntos: Iterable[dict]) -> list[dict]:
    """Tramos entre pesos consecutivos, en el orden recibido (de más viejo a más nuevo).

    Cada punto trae `tipo`, `fecha` y `peso_kg`. Con un solo punto, o ninguno, no hay tramos.
    Un tramo entre dos pesos del mismo día se conserva con `dias = 0` y GDP None.
    """
    puntos = list(puntos)
    tramos = []
    for ini, fin in zip(puntos, puntos[1:]):
        gdp = calcular_gdp(ini["peso_kg"], ini["fecha"], fin["peso_kg"], fin["fecha"])
        tramos.append({
            "desde_tipo": ini["tipo"], "desde_fecha": ini["fecha"],
            "hasta_tipo": fin["tipo"], "hasta_fecha": fin["fecha"],
            "dias": (fin["fecha"] - ini["fecha"]).days,
            "ganancia_kg": _decimal(fin["peso_kg"]) - _decimal(ini["peso_kg"]),
            "gdp_kg_dia": gdp,
        })
    return tramos
