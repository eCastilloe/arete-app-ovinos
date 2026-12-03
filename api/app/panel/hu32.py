"""HU-32: lectura y presentación para las rutas del panel integrado.

El host HU-16 proporciona un GET autenticado y el rancho autorizado.
Contratos integrados: HU-31 (bitácora), HU-37 (esperados) y HU-05 (fotos).
No se consulta la BD, no se escribe ni se recalcula la gestación o su alerta.
"""
from dataclasses import dataclass
from datetime import date, datetime, timedelta, timezone
from typing import Any, Awaitable, Callable, Literal
from urllib.parse import urlsplit
from uuid import UUID
from zoneinfo import ZoneInfo

from pydantic import AwareDatetime, BaseModel, Field, ValidationError, model_validator

MEXICO = ZoneInfo("America/Mexico_City")
MONTHS = ("ene", "feb", "mar", "abr", "may", "jun", "jul", "ago", "sep", "oct", "nov", "dic")
METHODS = {"MN": "Monta natural", "IA": "Inseminación artificial", "TE": "Transferencia de embriones"}
ALERTS = {
    "programado": ("Programado", "scheduled"),
    "mover_a_corral_parto": ("Mover a corral de parto", "upcoming"),
    "en_ventana": ("En ventana de parto", "window"),
    "vencido_sin_parto": ("Parto no registrado: revisar", "overdue"),
}
TYPES = {"correccion_datos": "Corrección de datos", "alta_extemporanea": "Alta extemporánea", "anulacion": "Anulación"}
STATES = {"registrado": "Registrado", "corregido": "Corregido", "anulado": "Anulado"}


@dataclass(frozen=True)
class ActiveRanch:
    id: UUID
    name: str


class PanelError(Exception):
    """Mensaje seguro para la pantalla; no propaga cuerpos de errores remotos."""
    def __init__(self, status: int, message: str):
        super().__init__(message)
        self.status = status
        self.message = message


class Approver(BaseModel):
    id: UUID
    nombre: str


class Photo(BaseModel):
    id: UUID
    estado_subida: Literal["pendiente", "subida", "fallida"]
    url_consulta: str | None


class AuditEntry(BaseModel):
    id: UUID
    tipo: Literal["correccion_datos", "alta_extemporanea", "anulacion"]
    datos_antes: dict[str, Any] | None
    datos_despues: dict[str, Any]
    motivo: str
    aprobada_por: Approver
    aprobada_en: AwareDatetime
    aplicada_en: AwareDatetime
    fotos: list[Photo]


class AuditPage(BaseModel):
    parto_id: UUID
    rancho_id: UUID
    total: int = Field(ge=0)
    limite: int = Field(ge=1, le=200)
    desplazamiento: int = Field(ge=0)
    items: list[AuditEntry]


class ExpectedBirth(BaseModel):
    evento_id: UUID
    hembra_id: UUID
    folio: str
    metodo: str
    fpp_desde: date
    fpp_hasta: date
    dias_para_inicio: int
    alerta: str

    @model_validator(mode="after")
    def valid_window(self):
        if self.fpp_hasta < self.fpp_desde:
            raise ValueError("Ventana de parto inválida")
        return self


def format_date(value: date) -> str:
    return f"{value.day} {MONTHS[value.month - 1]} {value.year}"


def format_time(value: datetime) -> str:
    if value.tzinfo is None:
        raise PanelError(502, "No se pudo interpretar la fecha del historial.")
    local = value.astimezone(MEXICO)
    return f"{format_date(local.date())}, {local:%H:%M} (hora de México)"


def display_value(value: Any) -> str:
    if value is None or value == "":
        return "Sin dato"
    if isinstance(value, bool):
        return "Sí" if value else "No"
    if isinstance(value, (dict, list)):
        raise PanelError(502, "El historial contiene un dato con formato inesperado.")
    return str(value)


def _snapshot(value, ranch_id: UUID, birth_id: UUID):
    if value is None:
        return None
    try:
        birth = value["parto"]
        if UUID(str(birth["id"])) != birth_id or UUID(str(birth["rancho_id"])) != ranch_id:
            raise PanelError(404, "No se encontró este historial en el rancho activo.")
        lambs = value["crias"]
        if not isinstance(lambs, list) or not all(isinstance(lamb, dict) for lamb in lambs):
            raise ValueError("Crías inválidas")
        ids = [str(UUID(str(lamb["id"]))) for lamb in lambs]
        for lamb in lambs:
            if (("rancho_id" in lamb and UUID(str(lamb["rancho_id"])) != ranch_id)
                    or ("parto_id" in lamb and UUID(str(lamb["parto_id"])) != birth_id)):
                raise PanelError(404, "No se encontró este historial en el rancho activo.")
        if len(ids) != len(set(ids)):
            raise ValueError("Identidades repetidas")
        return birth, {key: lamb for key, lamb in zip(ids, lambs)}
    except (KeyError, TypeError, ValueError, AttributeError) as exc:
        raise PanelError(502, "No se pudo interpretar el registro original y su corrección.") from exc


def _birth_value(birth, key):
    if birth is None:
        return "No existía el registro"
    value = birth.get(key)
    if key == "fecha_parto" and value:
        try:
            return format_date(date.fromisoformat(str(value)))
        except ValueError as exc:
            raise PanelError(502, "La fecha del parto no tiene un formato válido.") from exc
    if key == "estado":
        return STATES.get(value, display_value(value))
    if key == "metodo_concepcion":
        return METHODS.get(value, display_value(value))
    return display_value(value)


def _lamb_text(lamb):
    if lamb is None:
        return "No figura en este registro"
    sex = {"H": "♀ Hembra", "M": "♂ Macho"}.get(lamb.get("sexo"), "Sexo sin dato")
    alive = "Nació viva" if lamb.get("nacio_vivo") is True else "Nació muerta" if lamb.get("nacio_vivo") is False else "Nacimiento sin dato"
    weight = display_value(lamb.get("peso_nacimiento_kg"))
    weight = f"{weight} kg" if weight != "Sin dato" else "Peso sin dato"
    notes = display_value(lamb.get("observaciones"))
    suffix = f" · {notes}" if notes != "Sin dato" else ""
    return f"Cría {display_value(lamb.get('orden'))} · {sex} · {alive} · {weight}{suffix}"


def comparison_rows(before, after):
    old, old_lambs = before if before is not None else (None, {})
    new, new_lambs = after
    fields = [("fecha_parto", "Fecha del parto"), ("crias_nacidas", "Crías nacidas"),
              ("crias_vivas", "Crías vivas"), ("estado", "Estado"), ("asistido", "Parto asistido"),
              ("alta_extemporanea", "Alta extemporánea"), ("observaciones", "Observaciones")]
    # Las instantáneas guardan UUID, no folios históricos: no inventamos nombres.
    for key, label in (("madre_id", "Referencia de madre"), ("semental_id", "Referencia de semental")):
        if key in new or (old and key in old):
            fields.append((key, label))
    rows = []
    for key, label in fields:
        left, right = _birth_value(old, key), _birth_value(new, key)
        rows.append({"label": label, "before": left, "after": right, "changed": left != right})
    lamb_rows = []
    # Identidad histórica de parto_cria, nunca posición del array.
    for key in dict.fromkeys([*old_lambs, *new_lambs]):
        left, right = old_lambs.get(key), new_lambs.get(key)
        label = f"Cría {display_value((left or right).get('orden'))}"
        before_text = _lamb_text(left) if before else "No existía el registro"
        after_text = _lamb_text(right) if right else "Retirada del registro; original conservado"
        if left and right and left.get("cria_id") != right.get("cria_id"):
            before_text += f" · Referencia de ficha: {display_value(left.get('cria_id'))}"
            after_text += f" · Referencia de ficha: {display_value(right.get('cria_id'))}"
        lamb_rows.append({"label": label, "before": before_text, "after": after_text,
                          "changed": before_text != after_text})
    return rows, lamb_rows


class PanelReader:
    """Adaptador GET inyectado: el host conserva JWT y verifica la sesión en servidor."""
    def __init__(self, get_json: Callable[[str], Awaitable[Any]], allowed_photo_origins=(), clock=None):
        self.get_json = get_json
        self.allowed_photo_origins = frozenset(allowed_photo_origins)
        self.clock = clock or (lambda: datetime.now(timezone.utc))

    async def _get(self, path):
        try:
            return await self.get_json(path)
        except PanelError:
            raise
        except Exception as exc:
            raise PanelError(503, "No se pudo cargar la información. Vuelve a intentarlo.") from exc

    async def _photo(self, photo: Photo):
        result = {"id": str(photo.id), "state_label": "Foto pendiente de subir", "url": None}
        if photo.estado_subida != "subida":
            if photo.estado_subida == "fallida":
                result["state_label"] = "La subida de la foto falló"
            return result
        path = f"/fotos/{photo.id}/url"
        if photo.url_consulta != path:
            raise PanelError(502, "La referencia de la evidencia no es válida.")
        try:
            signed = await self._get(path)
            if UUID(str(signed["foto_id"])) != photo.id:
                raise ValueError("Foto distinta")
            expires = datetime.fromisoformat(signed["vence_en"].replace("Z", "+00:00"))
            url = signed["url"]
            parsed = urlsplit(url)
            origin = f"{parsed.scheme}://{parsed.netloc}"
            local = parsed.scheme == "http" and parsed.hostname in {"127.0.0.1", "localhost"}
            if (origin not in self.allowed_photo_origins or parsed.username or parsed.password
                    or parsed.fragment or not (parsed.scheme == "https" or local)
                    or expires.tzinfo is None or expires <= self.clock()):
                raise ValueError("Firma no utilizable")
            result.update(url=url, state_label="Foto de evidencia")
        except PanelError as exc:
            if exc.status in (401, 403, 404):
                raise
            result["state_label"] = "Foto no disponible. Vuelve a cargar la página para reintentar."
        except (KeyError, TypeError, ValueError, AttributeError):
            result["state_label"] = "Foto no disponible. Vuelve a cargar la página para reintentar."
        return result

    async def audit(self, ranch: ActiveRanch, birth_id: UUID, offset=0, limit=10):
        if not 1 <= limit <= 200 or offset < 0:
            raise PanelError(422, "La página solicitada no es válida.")
        birth_id = UUID(str(birth_id))
        raw = await self._get(f"/partos/{birth_id}/bitacora?limite={limit}&desplazamiento={offset}")
        try:
            page = AuditPage.model_validate(raw)
        except ValidationError as exc:
            raise PanelError(502, "La respuesta del historial no tiene el formato esperado.") from exc
        if page.rancho_id != ranch.id or page.parto_id != birth_id:
            raise PanelError(404, "No se encontró este historial en el rancho activo.")
        if (page.limite != limit or page.desplazamiento != offset or len(page.items) > limit
                or len({entry.id for entry in page.items}) != len(page.items)
                or (page.items and offset + len(page.items) > page.total)):
            raise PanelError(502, "La paginación del historial no es válida.")
        entries = []
        # Orden definido por HU-31; el orden se conserva también dentro de la página.
        for entry in sorted(page.items, key=lambda item: (item.aplicada_en, str(item.id))):
            before = _snapshot(entry.datos_antes, ranch.id, birth_id)
            after = _snapshot(entry.datos_despues, ranch.id, birth_id)
            if after is None or (before is None and entry.tipo != "alta_extemporanea"):
                raise PanelError(502, "Falta el registro original de la corrección.")
            rows, lamb_rows = comparison_rows(before, after)
            entries.append({"id": str(entry.id), "type_label": TYPES[entry.tipo],
                            "reason": entry.motivo, "approver": entry.aprobada_por.nombre,
                            "approved_at": format_time(entry.aprobada_en),
                            "applied_at": format_time(entry.aplicada_en), "rows": rows,
                            "lamb_rows": lamb_rows, "photos": [await self._photo(photo) for photo in entry.fotos]})
        return {"birth_id": str(birth_id), "birth_label": "Historial del parto",
                "total": page.total, "entries": entries, "start": offset + 1 if entries else 0,
                "end": offset + len(entries) if entries else 0,
                "has_previous": offset > 0, "has_next": offset + limit < page.total,
                "previous_url": None, "next_url": None}

    async def expected(self, ranch: ActiveRanch, today: date):
        raw = await self._get(f"/ranchos/{ranch.id}/partos-esperados")
        try:
            if not isinstance(raw, list):
                raise ValueError("Lista esperada")
            data = [ExpectedBirth.model_validate(item) for item in raw]
            if len({item.evento_id for item in data}) != len(data):
                raise ValueError("Eventos repetidos")
        except (ValidationError, ValueError) as exc:
            raise PanelError(502, "La lista de partos esperados no tiene el formato esperado.") from exc
        end = today + timedelta(days=6)
        weekly = sorted(
            (item for item in data if item.fpp_desde <= end and item.fpp_hasta >= today),
            key=lambda item: (item.fpp_desde, item.folio, str(item.evento_id)),
        )
        # HU-37 decide qué eventos siguen en curso y su alerta. La fecha solo
        # separa las ventanas ya terminadas de la agenda semanal; no inventa alertas.
        overdue = sorted(
            (item for item in data if item.alerta == "vencido_sin_parto" and item.fpp_hasta < today),
            key=lambda item: (item.fpp_hasta, item.folio, str(item.evento_id)),
        )

        def rows_for(items):
            rows = []
            for item in items:
                alert, css = ALERTS.get(item.alerta, ("Estado de alerta por confirmar", "unknown"))
                rows.append({"id": str(item.evento_id), "folio": item.folio,
                             "method_label": METHODS.get(item.metodo, "Método por confirmar"),
                             "start": format_date(item.fpp_desde), "end": format_date(item.fpp_hasta),
                             "alert_label": alert, "alert_class": css})
            return rows

        return {"start": format_date(today), "end": format_date(end),
                "total": len(weekly), "rows": rows_for(weekly),
                "overdue_total": len(overdue), "overdue_rows": rows_for(overdue)}
