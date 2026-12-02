"""Cálculo de los indicadores productivos esenciales (HU-50 · RF-10).

Funciones puras, sin base de datos: reciben conteos y devuelven los indicadores, así se
prueban con casos borde (periodo sin expuestas, redondeo) sin infraestructura.

Fórmulas (SRS RF-10, contexto §8; D-09 sigue pendiente del caso oficial del Mtro. Meléndez):

    % preñez            = preñadas / expuestas
    % partos            = paridas / preñadas
    prolificidad        = crías nacidas / partos (una hembra que pare dos veces cuenta dos)
    % mortalidad        = crías muertas antes del destete / crías nacidas
    peso al destete     = promedio de los pesos de destete

Si el denominador es 0 el indicador queda en None ("Sin datos"): nunca hay una división
entre cero (CA-10.3). Los porcentajes llevan 1 decimal, la prolificidad 2 y el peso 1; el
redondeo es "half up", igual que round(numeric) de PostgreSQL.
"""
from decimal import ROUND_HALF_UP, Decimal
from typing import Any

SIN_DATOS = "Sin datos"


def _redondear(valor: Decimal, decimales: int) -> Decimal:
    return valor.quantize(Decimal(1).scaleb(-decimales), rounding=ROUND_HALF_UP)


def _indicador(numerador, denominador: int, factor: int, decimales: int, unidad: str) -> dict[str, Any]:
    """Un indicador con su valor, su texto para mostrar y los conteos con los que se calculó."""
    if not denominador:
        return {"valor": None, "texto": SIN_DATOS, "numerador": _numero(numerador), "denominador": 0}
    valor = _redondear(Decimal(str(numerador)) * factor / denominador, decimales)
    texto = f"{valor:.{decimales}f}" + (f" {unidad}" if unidad else "")
    return {"valor": float(valor), "texto": texto, "numerador": _numero(numerador),
            "denominador": denominador}


def _numero(valor):
    valor = Decimal(str(valor or 0))
    return int(valor) if valor == valor.to_integral_value() else float(valor)


def calcular_indicadores(c: dict[str, Any]) -> dict[str, dict[str, Any]]:
    """Los cinco indicadores a partir de los conteos del periodo.

    Claves de `c`: expuestas, prenadas, paridas (empadres del periodo); partos,
    crias_nacidas, nacidas_muertas, muertas_predestete (partos del periodo);
    destetadas y suma_peso_destete (pesos de destete de esas crías).
    """
    muertas = c["nacidas_muertas"] + c["muertas_predestete"]
    return {
        "pct_prenez": _indicador(c["prenadas"], c["expuestas"], 100, 1, "%"),
        "pct_partos": _indicador(c["paridas"], c["prenadas"], 100, 1, "%"),
        "prolificidad": _indicador(c["crias_nacidas"], c["partos"], 1, 2, ""),
        # CA-17.4: la cría muerta antes del destete cuenta, haya nacido muerta o no.
        "pct_mortalidad_nac_destete": _indicador(muertas, c["crias_nacidas"], 100, 1, "%"),
        "peso_promedio_destete_kg": _indicador(c["suma_peso_destete"], c["destetadas"], 1, 1, "kg"),
    }
