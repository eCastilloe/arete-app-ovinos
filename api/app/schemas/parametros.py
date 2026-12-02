"""Parámetros del rancho que usa la app para los avisos locales (HU-39 · RF-11, RF-21)."""
from uuid import UUID

from pydantic import BaseModel, Field


class ParametrosRancho(BaseModel):
    """Los valores por omisión son los DEFAULT de la tabla parametros_rancho (una prueba lo vigila)."""
    rancho_id: UUID
    zona_horaria: str = Field("America/Mexico_City", description="Zona IANA del rancho para calcular 'hoy'")
    dias_gestacion: int = Field(150, description="Días de gestación para calcular la ventana de parto")
    ventana_parto_dias: int = Field(2, description="Días de holgura antes y después de la fecha probable de parto")
    aviso_parto_dias_antes: int = Field(7, description="Días antes de la ventana para avisar 'Mover a corral de parto'")
    dias_alerta_destete: int = Field(75, description="Edad en días para avisar 'Destete pendiente' (60, 75 o 90)")
    horas_gracia_sync: int = Field(48, description="Horas después del cierre de mes en que aún se aceptan capturas sin señal")
    intervalo_min_partos: int = Field(120, description="Días mínimos entre dos partos de la misma madre")
