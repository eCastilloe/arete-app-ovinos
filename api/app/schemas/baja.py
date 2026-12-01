"""Esquemas de las bajas lógicas (HU-21 · RF-17, RN-07)."""
from datetime import date
from decimal import Decimal
from typing import Annotated, Literal
from uuid import UUID

from pydantic import AfterValidator, BaseModel, Field, model_validator
from pydantic_core import PydanticCustomError

from app.schemas.pesaje import FechaNoFutura

# 'transferencia' existe en la BD pero RF-17 solo pide muerte, venta o desecho.
TipoBaja = Literal["muerte", "venta", "desecho"]
EtapaBaja = Literal["al_nacer", "predestete", "engorda", "recria", "adulto"]

PesoBaja = Annotated[Decimal, Field(gt=0, le=200, max_digits=5, decimal_places=2)]
Precio = Annotated[Decimal, Field(ge=0, max_digits=12, decimal_places=2)]


def _limpio(v):
    return (v or "").strip() or None


# Texto libre: se recorta y un texto en blanco queda como None.
Causa = Annotated[str | None, Field(max_length=250), AfterValidator(_limpio)]
Observaciones = Annotated[str | None, Field(max_length=500), AfterValidator(_limpio)]
Comprador = Annotated[str | None, Field(max_length=120), AfterValidator(_limpio)]


class BajaCrear(BaseModel):
    id: UUID | None = None                 # la app lo genera para poder trabajar offline
    tipo: TipoBaja
    fecha: FechaNoFutura
    causa: Causa = None
    observaciones: Observaciones = None
    etapa: EtapaBaja | None = None         # para estadísticas de mortalidad
    comprador: Comprador = None
    precio_total: Precio | None = None
    peso_kg: PesoBaja | None = None

    @model_validator(mode="after")
    def _reglas(self):
        # CA-17.1: la muerte se registra "con fecha y causa" (RF-17: causa u observación).
        if self.tipo == "muerte" and not (self.causa or self.observaciones):
            raise PydanticCustomError("causa_requerida", "Indica la causa de la muerte")
        if self.tipo != "venta" and (self.comprador or self.precio_total is not None):
            raise PydanticCustomError(
                "solo_venta", "El comprador y el precio solo aplican a una venta")
        return self


class BajaSalida(BaseModel):
    id: UUID
    animal_id: UUID
    tipo: str
    fecha: date
    causa: str | None
    observaciones: str | None
    etapa: str | None
    comprador: str | None
    precio_total: float | None
    peso_kg: float | None
    situacion: str                         # muerto | vendido | desecho: cómo quedó el animal
    madre_en_mantenimiento: bool           # la madre dejó de estar en lactancia (estado 'vacia')
