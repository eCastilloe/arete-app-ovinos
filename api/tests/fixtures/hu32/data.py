"""Datos ficticios reproducibles de HU-32; nunca consultan servicios externos."""

from copy import deepcopy
from datetime import date


CUTOFF_DATE = date(2026, 11, 29)
PHOTO_ORIGIN = "http://127.0.0.1:8032"
PHOTO_URL = f"{PHOTO_ORIGIN}/fixture/fixturephoto.svg"


def fixture_id(number: int) -> str:
    return f"00000000-0000-4000-8000-{number:012d}"


RANCHES = {
    "a": {
        "id": fixture_id(32),
        "name": "Los Encinos · ejemplo",
        "birth_id": fixture_id(101),
        "mother_id": fixture_id(79),
        "folio": "79",
    },
    "b": {
        "id": fixture_id(33),
        "name": "La Esperanza · ejemplo",
        "birth_id": fixture_id(102),
        "mother_id": fixture_id(180),
        "folio": "E-180",
    },
}

SCENARIOS = (
    ("normal", "Con datos"),
    ("empty", "Sin registros"),
    ("denied", "Sin permiso"),
    ("expired", "Sesión vencida"),
    ("error", "Servicio no disponible"),
    ("pending", "Evidencia pendiente"),
    ("foreign", "Otro rancho"),
)


def _snapshot(ranch_key: str, count: int, observations: str, *, corrected: bool) -> dict:
    ranch = RANCHES[ranch_key]
    offset = 0 if ranch_key == "a" else 100
    return {
        "parto": {
            "id": ranch["birth_id"],
            "rancho_id": ranch["id"],
            "madre_id": ranch["mother_id"],
            "fecha_parto": "2026-11-12",
            "crias_nacidas": count,
            "crias_vivas": count,
            "tipo_parto": "triple" if count == 3 else "gemelar",
            "observaciones": observations,
            "asistido": False,
            "alta_extemporanea": False,
            "estado": "corregido" if corrected else "registrado",
        },
        "crias": [
            {
                "id": fixture_id(400 + offset + index),
                "parto_id": ranch["birth_id"],
                "rancho_id": ranch["id"],
                "orden": index,
                "sexo": "H" if index == 1 else "M",
                "nacio_vivo": True,
                "peso_nacimiento_kg": "3.20" if index == 1 else "3.50",
                "cria_id": fixture_id(600 + offset + index),
                "observaciones": None,
            }
            for index in range(1, count + 1)
        ],
    }


def audit_entries(ranch_key: str, *, pending: bool = False) -> list[dict]:
    """Dos instantáneas sucesivas: tres a dos crías y después una observación."""
    offset = 0 if ranch_key == "a" else 10
    original = _snapshot(ranch_key, 3, "Registro inicial del parto.", corrected=False)
    first_change = _snapshot(ranch_key, 2, "Registro inicial del parto.", corrected=True)
    second_change = _snapshot(
        ranch_key, 2, "Se confirmó que ambas crías permanecen con su madre.", corrected=True
    )
    entries = []
    for index, (before, after, reason, moment) in enumerate(
        (
            (original, first_change, "Se capturó una cría dos veces; se conserva el registro original.", "2026-11-18T10:30:00-06:00"),
            (first_change, second_change, "Se completa la observación después de revisar a la madre y sus crías.", "2026-11-21T09:15:00-06:00"),
        ),
        start=1,
    ):
        photo_id = fixture_id(300 + offset + index)
        entries.append({
            "id": fixture_id(200 + offset + index),
            "tipo": "correccion_datos",
            "datos_antes": deepcopy(before),
            "datos_despues": deepcopy(after),
            "motivo": reason,
            "aprobada_por": {"id": fixture_id(900), "nombre": "Técnica de ejemplo"},
            "aprobada_en": moment,
            "aplicada_en": moment,
            "fotos": [{
                "id": photo_id,
                "mime": "image/jpeg",
                "estado_subida": "pendiente" if pending else "subida",
                "url_consulta": None if pending else f"/fotos/{photo_id}/url",
            }],
        })
    return entries


def audit_page(ranch_key: str, *, offset: int = 0, limit: int = 10,
               empty: bool = False, pending: bool = False, foreign: bool = False) -> dict:
    """Forma exacta de HU-31, con paginación aplicada sobre la lista completa."""
    data_key = ("b" if ranch_key == "a" else "a") if foreign else ranch_key
    entries = [] if empty else audit_entries(data_key, pending=pending)
    return {
        "parto_id": RANCHES[ranch_key]["birth_id"],
        "rancho_id": RANCHES[data_key]["id"],
        "total": len(entries),
        "limite": limit,
        "desplazamiento": offset,
        "items": entries[offset:offset + limit],
    }


def expected_births(ranch_key: str, *, empty: bool = False) -> list[dict]:
    """Array HU-37, sin rancho_id. Incluye bordes y filas fuera de la semana."""
    if empty:
        return []
    offset = 0 if ranch_key == "a" else 100
    rows = (
        # Una ventana ya iniciada también intersecta los próximos siete días.
        (79, "2026-11-27", "2026-12-01", "IA", "en_ventana"),
        (82, "2026-11-29", "2026-12-03", "MN", "en_ventana"),
        (91, "2026-12-02", "2026-12-06", "IA", "mover_a_corral_parto"),
        (108, "2026-12-05", "2026-12-09", "TE", "mover_a_corral_parto"),
        # Fuera de la semana: los futuros se omiten; el vencido va en su sección.
        (120, "2026-12-06", "2026-12-10", "MN", "mover_a_corral_parto"),
        (121, "2026-12-20", "2026-12-24", "IA", "programado"),
        (122, "2026-11-24", "2026-11-28", "MN", "vencido_sin_parto"),
    )
    result = [{
        "evento_id": fixture_id(1000 + offset + index),
        "hembra_id": fixture_id(folio + offset),
        "folio": str(folio) if ranch_key == "a" else f"E-{folio + offset}",
        "metodo": method,
        "fpp_desde": start,
        "fpp_hasta": end,
        "dias_para_inicio": (date.fromisoformat(start) - CUTOFF_DATE).days,
        "alerta": alert,
    } for index, (folio, start, end, method, alert) in enumerate(rows, start=1)]
    # El orden de transporte no debe determinar el orden de presentación.
    return list(reversed(result))
