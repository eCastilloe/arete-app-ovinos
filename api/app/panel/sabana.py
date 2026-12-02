"""HU-49: formulario y entrega de archivo de la Sábana en el panel.

La ruta real (app/routers/panel_sabana.py) inyecta la sesión, el CSRF y el rancho activo
de HU-16, y el servicio que llama al endpoint de HU-48. Aquí se validan las fechas, que el
rancho no cambie mientras se genera y que lo recibido sea un .xlsx. No se guarda en disco.
"""
from dataclasses import dataclass
from datetime import date
from hashlib import sha256
import json
import re
from typing import Awaitable, Callable, Mapping, Protocol


OFFLINE_MESSAGE = "La Sábana se genera en línea; inténtalo cuando tengas internet"
UNAVAILABLE_MESSAGE = "La generación de la Sábana aún no está disponible. Inténtalo más tarde."
XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"


class SabanaError(Exception):
    def __init__(self, status: int, message: str):
        super().__init__(message)
        self.status = status
        self.message = message


@dataclass(frozen=True)
class ExportContext:
    session_key: str
    ranch_id: str
    ranch_name: str
    can_export: bool

    @property
    def form_key(self) -> str:
        # A stale form cannot export a newly selected ranch. This is not CSRF
        # or authorization: both belong to the authenticated host.
        return sha256(json.dumps(
            [self.session_key, self.ranch_id, self.can_export],
            separators=(",", ":"), ensure_ascii=True,
        ).encode()).hexdigest()


@dataclass(frozen=True)
class ExportRequest:
    born_from: date | None = None
    born_to: date | None = None
    include_inactive: bool = False

    @classmethod
    def from_form(cls, form: Mapping[str, str]):
        first, last = form.get("born_from", "").strip(), form.get("born_to", "").strip()
        if bool(first) != bool(last):
            raise SabanaError(400, "Completa las dos fechas o deja ambas vacías.")
        try:
            if first and not all(re.fullmatch(r"\d{4}-\d{2}-\d{2}", value) for value in (first, last)):
                raise ValueError("Formato de fecha")
            start, end = (date.fromisoformat(first), date.fromisoformat(last)) if first else (None, None)
        except ValueError as exc:
            raise SabanaError(400, "Escribe fechas de nacimiento válidas.") from exc
        if start and end < start:
            raise SabanaError(400, "La fecha final debe ser igual o posterior a la inicial.")
        include = form.get("include_inactive", "")
        if include not in ("", "on"):
            raise SabanaError(400, "Revisa la opción de incluir bajas.")
        return cls(start, end, include == "on")


@dataclass(frozen=True)
class ExportDocument:
    filename: str
    content: bytes

    def validate(self):
        if (not self.filename.endswith(".xlsx") or len(self.filename) > 160
                or any(ord(char) < 32 for char in self.filename)
                or any(char in self.filename for char in '/\\:"<>|?*')
                or not self.content or not self.content.startswith(b"PK")):
            raise SabanaError(502, "No se recibió un archivo Excel válido. Inténtalo de nuevo.")


class ExportService(Protocol):
    async def generate(self, context: ExportContext, request: ExportRequest) -> ExportDocument: ...


class UnavailableExportService:
    async def generate(self, context: ExportContext, request: ExportRequest) -> ExportDocument:
        raise SabanaError(503, UNAVAILABLE_MESSAGE)


class SabanaPanel:
    def __init__(self, get_context: Callable[[], Awaitable[ExportContext | None]],
                 service: ExportService | None = None):
        self.get_context = get_context
        self.service = service or UnavailableExportService()

    async def context(self) -> ExportContext:
        context = await self.get_context()
        if context is None or not context.session_key or not context.ranch_id:
            raise SabanaError(401, "Tu sesión venció. Vuelve a iniciar sesión.")
        if not context.can_export:
            raise SabanaError(403, "No tienes permiso para exportar la Sábana de este rancho.")
        return context

    async def generate(self, form: Mapping[str, str]) -> ExportDocument:
        before = await self.context()
        if form.get("context_key") != before.form_key:
            raise SabanaError(409, "Cambió la sesión o el rancho. Vuelve a abrir la Sábana.")
        request = ExportRequest.from_form(form)
        try:
            document = await self.service.generate(before, request)
        except (ConnectionError, TimeoutError) as exc:
            raise SabanaError(503, "No se pudo conectar. Revisa tu conexión e inténtalo de nuevo.") from exc
        after = await self.context()
        if before.form_key != after.form_key:
            raise SabanaError(409, "Cambió la sesión o el rancho. Vuelve a abrir la Sábana.")
        document.validate()
        return document
