"""Esquemas del historial de pesos y la GDP de un animal (HU-36 · RF-15)."""
from datetime import date
from uuid import UUID

from pydantic import BaseModel, Field


class PuntoPeso(BaseModel):
    tipo: str = Field(description="nacimiento, destete, d120, d150, evaluacion o control")
    fecha: date
    peso_kg: float
    edad_dias: int | None = Field(description="Edad del animal ese día; null si no tiene fecha de nacimiento")
    pesaje_id: UUID | None = Field(description="null para el peso al nacer, que viene del parto")


class TramoGdp(BaseModel):
    desde_tipo: str
    desde_fecha: date
    hasta_tipo: str
    hasta_fecha: date
    dias: int
    ganancia_kg: float = Field(description="Peso final menos peso inicial; negativo si bajó de peso")
    gdp_kg_dia: float | None = Field(
        description="Ganancia diaria en kg/día con 3 decimales; null si los dos pesos son del mismo día")


class ResumenGdp(BaseModel):
    """Las GDP por hito que usa la Sábana, tal como las calcula la vista v_pesos_gdp."""
    gdp_nac_destete: float | None = Field(description="Del nacimiento al destete; null si falta el peso al nacer o el destete")
    gdp_destete_150: float | None = Field(description="Del destete a los 150 días; null si falta alguno")


class HistorialPesos(BaseModel):
    animal_id: UUID
    folio: str
    fecha_nacimiento: date | None
    pesos: list[PuntoPeso] = Field(description="De más viejo a más nuevo; el peso al nacer va primero si existe")
    tramos: list[TramoGdp] = Field(description="GDP entre pesos consecutivos, para la tabla o gráfica de la ficha")
    resumen: ResumenGdp
