"""Esquemas de la corrección auditada de partos (HU-28 · RF-07, RN-05, RN-06, CA-07.1/2/4)."""
from datetime import date, datetime
from uuid import UUID

from pydantic import BaseModel, Field, field_validator, model_validator
from pydantic_core import PydanticCustomError

from app.schemas.animal import hoy_jalisco
from app.schemas.parto import CriaCrear, FotoCrear, PartoSalida


def _error(tipo: str, mensaje: str) -> PydanticCustomError:
    return PydanticCustomError(tipo, mensaje)


def _motivo(v: str, que: str) -> str:
    v = v.strip()
    if len(v) < 10:                                          # mismo mínimo que el CHECK de la BD
        raise _error("motivo", f"Escribe {que} (mínimo 10 caracteres)")
    return v


class CriaCorregida(CriaCrear):
    """Una cría del parto tal como debe quedar.

    Con `orden` se refiere a una cría que ya está en el parto (se conserva y se corrige).
    Sin `orden` es una cría que faltaba y se agrega. Las crías actuales que no aparezcan
    en la lista quedan anuladas, nunca borradas (CA-07.1).
    `folio` y `color` solo se usan al crear una ficha nueva; las fichas existentes
    se siguen editando por HU-19.
    """
    orden: int | None = Field(default=None, ge=1, le=5,
                              description="Orden de la cría actual que se corrige; vacío = cría nueva")


class CambiosParto(BaseModel):
    """Lo que la Asociación propone cambiar. Un campo vacío significa 'se queda igual'."""
    fecha_parto: date | None = None
    madre_id: UUID | None = None
    crias: list[CriaCorregida] | None = Field(
        default=None, description="Lista COMPLETA de crías como deben quedar (1 a 5)")

    @field_validator("fecha_parto")
    @classmethod
    def _no_futura(cls, v):
        if v is not None and v > hoy_jalisco():
            raise _error("fecha_futura", "La fecha del parto no puede ser futura")
        return v

    @model_validator(mode="after")
    def _reglas(self):
        if self.fecha_parto is None and self.madre_id is None and self.crias is None:
            raise _error("sin_cambios", "Indica qué se corrige: fecha, madre o crías")
        if self.crias is not None:
            if not 1 <= len(self.crias) <= 5:
                raise _error("crias", "Un parto debe tener entre 1 y 5 crías")
            ordenes = [c.orden for c in self.crias if c.orden is not None]
            if len(ordenes) != len(set(ordenes)):
                raise _error("crias", "Una cría del parto aparece dos veces")
        return self


class CorreccionCrear(CambiosParto):
    motivo: str = Field(max_length=1000, description="Por qué se corrige (mínimo 10 caracteres)")
    fotos: list[FotoCrear] = Field(default_factory=list,
                                   description="Evidencia; se sube después con /fotos/firma")

    @field_validator("motivo")
    @classmethod
    def _limpiar_motivo(cls, v):
        return _motivo(v, "el motivo de la corrección")

    @model_validator(mode="after")
    def _foto(self):
        if not self.fotos:                                   # CA-07.2 / RN-05
            raise _error("foto", "La corrección requiere foto de evidencia")
        return self


class AplicarEntrada(BaseModel):
    comentario: str | None = Field(default=None, max_length=1000)

    @field_validator("comentario")
    @classmethod
    def _limpiar(cls, v):
        return (v or "").strip() or None


class RechazarEntrada(BaseModel):
    comentario: str = Field(max_length=1000, description="Por qué se rechaza (mínimo 10 caracteres)")

    @field_validator("comentario")
    @classmethod
    def _limpiar(cls, v):
        return _motivo(v, "por qué se rechaza la corrección")


class FotoCorreccion(BaseModel):
    id: UUID
    mime: str
    estado_subida: str


class CorreccionSalida(BaseModel):
    id: UUID
    rancho_id: UUID
    parto_id: UUID
    tipo: str
    estado: str
    motivo: str
    datos_antes: dict | None
    datos_propuestos: dict
    datos_despues: dict | None
    solicitada_por: UUID
    solicitada_en: datetime
    resuelta_por: UUID | None
    resuelta_en: datetime | None
    comentario_resolucion: str | None
    aplicada_en: datetime | None
    fotos: list[FotoCorreccion]


class PartoCorregidoSalida(PartoSalida):
    correccion_id: UUID
    motivo: str
    aprobada_por: UUID
    aplicada_en: datetime
    crias_anuladas: list[int] = Field(description="Orden de las crías que quedaron anuladas")
