"""Códigos de error de la BD (OVxxx de los triggers) y su traducción para el productor.

Vive aparte de app/main.py para que los routers (p. ej. /sync, HU-41) puedan
traducir errores sin importar la app y sin crear un import circular.
"""

OV = {
    "OV001": (403, "El parto está bloqueado y no se puede modificar"),
    "OV002": (409, "Fuera de la ventana de registro: solicita el alta a la Asociación"),
    "OV003": (422, "El número de crías no coincide"),
    "OV004": (422, "Falta la foto de evidencia"),
    "OV005": (422, "Los datos de una cría son inconsistentes"),
    "OV006": (422, "La madre o el semental no son válidos"),
    "OV007": (422, "La corrección no es válida"),
    "OV008": (403, "No se permite borrar registros"),
    "OV009": (409, "El animal no está disponible"),
    "OV010": (403, "No tienes permiso para esta acción"),
}


def codigo_bd(exc) -> str | None:
    """SQLSTATE del error original de Postgres (OVxxx, 23505, …)."""
    return getattr(exc.orig, "sqlstate", None) or getattr(exc.orig, "pgcode", None)


def traducir_bd(exc) -> tuple[str, str]:
    """(codigo, detalle) para un DBAPIError. OVxxx → su mensaje; 23505 → DUPLICADO;
    23514/23503/23502 → DATOS_INVALIDOS; otro → ERROR_BD."""
    code = codigo_bd(exc)
    if code in OV:
        return code, OV[code][1]
    if code == "23505":
        return "DUPLICADO", "El registro ya existe"
    if code == "23514":
        return "DATOS_INVALIDOS", "Los datos no son coherentes (categoría, sexo o estado reproductivo)"
    if code == "23503":
        return "DATOS_INVALIDOS", "La raza, el animal o el registro relacionado no existe"
    if code == "23502":
        return "DATOS_INVALIDOS", "Falta un campo obligatorio"
    return "ERROR_BD", "No se pudo guardar el registro; inténtalo de nuevo"
