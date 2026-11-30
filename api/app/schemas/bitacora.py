"""Contrato de consulta HU-31; las instantáneas vienen de la corrección aplicada."""
from datetime import datetime
from typing import Any, Literal
from uuid import UUID

from pydantic import BaseModel, Field

from app.schemas.foto import EstadoSubida
from app.schemas.parto import Mime


class AuditApprover(BaseModel):
    id: UUID
    nombre: str


class AuditPhoto(BaseModel):
    id: UUID
    mime: Mime
    estado_subida: EstadoSubida
    url_consulta: str | None = Field(
        description="Ruta autenticada de HU-05 que devuelve una URL temporal de lectura. "
                    "Es null mientras la evidencia no esté subida; no es la URL del archivo."
    )


class BirthAuditEntry(BaseModel):
    id: UUID
    tipo: Literal["correccion_datos", "alta_extemporanea", "anulacion"]
    datos_antes: dict[str, Any] | None = Field(
        description="Instantánea original (parto y crías). Null en el alta extemporánea, "
                    "porque el parto aún no existía."
    )
    datos_despues: dict[str, Any]
    motivo: str
    aprobada_por: AuditApprover
    aprobada_en: datetime
    aplicada_en: datetime
    fotos: list[AuditPhoto]


class BirthAuditPage(BaseModel):
    parto_id: UUID
    rancho_id: UUID
    total: int
    limite: int
    desplazamiento: int
    items: list[BirthAuditEntry]
