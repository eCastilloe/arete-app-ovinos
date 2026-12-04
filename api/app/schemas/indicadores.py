"""Esquemas de los indicadores productivos (HU-50 · RF-10)."""
from datetime import date
from uuid import UUID

from pydantic import BaseModel, Field


class Indicador(BaseModel):
    valor: float | None = Field(description="Valor redondeado; null si no hay datos para calcularlo")
    texto: str = Field(description='Para mostrar tal cual: "90.0 %", "1.50", "17.5 kg" o "Sin datos"')
    numerador: float = Field(description="Con lo que se calculó, para poder revisarlo")
    denominador: int = Field(description="Cero significa Sin datos: nunca se divide entre cero")


class Conteos(BaseModel):
    expuestas: int = Field(description="Hembras con empadre o servicio que inició en el periodo")
    prenadas: int = Field(description="De las expuestas, las confirmadas gestantes (incluye las que ya parieron o abortaron)")
    paridas: int = Field(description="De las expuestas, las que ya parieron")
    hembras_paridas_periodo: int = Field(description="Hembras distintas con parto en el periodo")
    partos_periodo: int = Field(description="Partos del periodo; denominador de la prolificidad")
    crias_nacidas: int = Field(description="Crías de los partos del periodo, vivas y muertas")
    nacidas_muertas: int
    muertas_antes_destete: int = Field(description="Nacieron vivas y murieron antes del destete")
    destetadas: int


class Indicadores(BaseModel):
    rancho_id: UUID
    desde: date
    hasta: date
    pct_prenez: Indicador
    pct_partos: Indicador
    prolificidad: Indicador
    pct_mortalidad_nac_destete: Indicador
    peso_promedio_destete_kg: Indicador
    conteos: Conteos
