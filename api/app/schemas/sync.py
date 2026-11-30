"""Esquemas de la sincronización offline (HU-41 · RF-14, RN-11)."""
from typing import Any, Literal
from uuid import UUID

from pydantic import AwareDatetime, BaseModel, Field, model_validator
from pydantic_core import PydanticCustomError

Entidad = Literal["animal", "parto", "pesaje", "destete", "baja", "evento_reproductivo"]
TipoOp = Literal["crear", "actualizar", "eliminar"]
EstadoOp = Literal["aplicada", "rechazada", "conflicto"]

MAX_OPERACIONES = 100


class Operacion(BaseModel):
    op_id: UUID                            # lo genera el celular y NO cambia entre reintentos
    rancho_id: UUID
    entidad: Entidad
    entidad_id: UUID                       # id del registro (parto, pesaje…) generado en el celular
    tipo: TipoOp
    version_base: int | None = Field(default=None, ge=1,
                                     description="Versión que editó el cliente (obligatoria al actualizar)")
    capturado_en: AwareDatetime            # hora del celular con zona horaria (ISO 8601)
    payload: dict[str, Any] = Field(default_factory=dict)

    @model_validator(mode="after")
    def _version_al_actualizar(self):
        if self.tipo == "actualizar" and self.version_base is None:
            raise PydanticCustomError("version_base",
                                      "Para actualizar hay que mandar la versión que se editó (version_base)")
        return self


class PushEntrada(BaseModel):
    dispositivo_id: UUID
    modelo: str | None = Field(default=None, max_length=80)
    version_app: str | None = Field(default=None, max_length=20)
    operaciones: list[Operacion] = Field(min_length=1, max_length=MAX_OPERACIONES)


class ResultadoOperacion(BaseModel):
    op_id: UUID
    entidad: Entidad
    entidad_id: UUID
    estado: EstadoOp
    codigo: str | None = None              # OVxxx, CONFLICTO_VERSION, DATOS_INVALIDOS…
    detalle: str | None = None             # mensaje en español para el productor
    version: int | None = None             # versión final en el servidor
    repetida: bool = False                 # el op_id ya se había procesado (CA-14.3)


class PushSalida(BaseModel):
    resultados: list[ResultadoOperacion]


class PullSalida(BaseModel):
    rancho_id: UUID
    desde: int
    hasta: int                             # el siguiente pull usa desde = hasta (con traslape)
    hay_mas: bool
    tablas: dict[str, list[dict[str, Any]]]
