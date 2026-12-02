"""HU-47 · Generador de la Sábana .xlsx (RF-13).

  consultar_filas(conn, rancho_id, ...)  lee las filas de la vista v_sabana, con filtros
  generar_sabana(filas, corte)           arma el .xlsx y lo devuelve como bytes

El archivo se arma en memoria (BytesIO): no se escribe nada a disco. El endpoint que lo
entrega, con permisos y bitácora de exportación, es HU-48.

Formato (docs/02_SRS.md §3.4.1): 24 columnas A–X con los encabezados de la Sábana de la
Asociación; fechas dd/mm/aaaa; pesos en kg con 1 decimal. Una celda sin dato queda vacía
(nunca 0). X es la fecha y hora de corte como valor fijo, y F y G se calculan a esa fecha,
no a la del momento en que alguien abre el archivo.
"""
from datetime import date, datetime
from decimal import ROUND_HALF_UP, Decimal
from io import BytesIO
from typing import Any, Iterable, Mapping
from uuid import UUID
from zoneinfo import ZoneInfo

from openpyxl import Workbook
from openpyxl.cell.cell import ILLEGAL_CHARACTERS_RE
from openpyxl.styles import Alignment, Font
from openpyxl.utils import get_column_letter
from sqlalchemy import text

ZONA = ZoneInfo("America/Mexico_City")
HOJA = "Sábana"
FORMATO_FECHA = "dd/mm/yyyy"
FORMATO_FECHA_HORA = "dd/mm/yyyy hh:mm"
FORMATO_PESO = "0.0"
MAX_TEXTO = 32767  # límite de caracteres de una celda de Excel
UN_DECIMAL = Decimal("0.1")

# (encabezado, clave en v_sabana, tipo, ancho). Orden = columnas A–X.
COLUMNAS = [
    ("Folio", "A_folio", "texto", 14),
    ("ADN", "B_adn", "texto", 14),
    ("Chip SINIIGA", "C_chip_siniiga", "texto", 18),
    ("Fecha nacimiento", "D_fecha_nacimiento", "fecha", 16),
    ("Fecha destete", "E_fecha_destete", "fecha", 14),
    ("Edad meses", "F_edad_meses", "entero", 11),
    ("Edad días", "G_edad_dias", "entero", 11),
    ("Peso nacimiento", "H_peso_nacimiento", "peso", 15),
    ("Peso 120 días", "I_peso_120", "peso", 14),
    ("Peso 150 días", "J_peso_150", "peso", 14),
    ("Peso a la evaluación", "K_peso_evaluacion", "peso", 19),
    ("Circ. testicular", "L_circ_testicular", "numero", 15),
    ("Peso destete", "M_peso_destete", "peso", 13),
    ("Tipo destete/parto", "N_tipo_destete_parto", "texto", 18),
    ("Padre", "O_padre", "texto", 16),
    ("Folio padre", "P_folio_padre", "texto", 14),
    ("Madre", "Q_madre", "texto", 16),
    ("Folio madre", "R_folio_madre", "texto", 14),
    ("Raza", "S_raza", "texto", 14),
    ("Tipo de parto", "T_tipo_parto", "texto", 14),
    ("Concepción", "U_concepcion", "texto", 12),
    ("Color", "V_color", "texto", 14),
    ("Sexo", "W_sexo", "texto", 8),
    ("Fecha de corte", "X_fecha_corte", "fecha_hora", 18),
]
ENCABEZADOS = [c[0] for c in COLUMNAS]


def edad_a_fecha(nacimiento: date | None, fecha: date) -> tuple[int, int] | None:
    """(meses cumplidos, días totales) del animal a esa fecha; None si no se puede calcular.

    Meses de calendario, no de 30 días: nacido el 1 ago 2026 y a 12 nov 2026 son 3 meses y
    103 días (CA-15.1).
    """
    if nacimiento is None or nacimiento > fecha:
        return None
    meses = (fecha.year - nacimiento.year) * 12 + (fecha.month - nacimiento.month)
    if fecha.day < nacimiento.day:
        meses -= 1
    return meses, (fecha - nacimiento).days


def _corte_local(corte: datetime) -> datetime:
    """Fecha y hora de corte en hora de Jalisco, sin zona (Excel no guarda zonas), al segundo."""
    if corte.tzinfo is not None:
        corte = corte.astimezone(ZONA).replace(tzinfo=None)
    return corte.replace(microsecond=0)


def _peso(valor: Any) -> float | None:
    if valor is None:
        return None
    return float(Decimal(str(valor)).quantize(UN_DECIMAL, rounding=ROUND_HALF_UP))


def _fecha(valor: Any) -> date | None:
    return valor.date() if isinstance(valor, datetime) else valor


def _texto(valor: Any) -> str | None:
    if valor is None:
        return None
    limpio = ILLEGAL_CHARACTERS_RE.sub("", str(valor))[:MAX_TEXTO]
    return limpio or None


def generar_sabana(filas: Iterable[Mapping[str, Any]], corte: datetime) -> bytes:
    """.xlsx de la Sábana con una fila por animal, como bytes (todo en memoria)."""
    corte_local = _corte_local(corte)
    wb = Workbook()
    ws = wb.active
    ws.title = HOJA
    wb.properties.creator = "Arete"
    wb.properties.title = "Sábana"

    for col, (encabezado, _, _, ancho) in enumerate(COLUMNAS, start=1):
        celda = ws.cell(row=1, column=col, value=encabezado)
        celda.font = Font(bold=True)
        celda.alignment = Alignment(horizontal="center", vertical="center", wrap_text=True)
        ws.column_dimensions[get_column_letter(col)].width = ancho
    ws.freeze_panes = "A2"

    for fila, datos in enumerate(filas, start=2):
        nacimiento = _fecha(datos.get("D_fecha_nacimiento"))
        edad = edad_a_fecha(nacimiento, corte_local.date())
        sexo = {"Hembra": "H", "Macho": "M"}.get(datos.get("W_sexo"), datos.get("W_sexo"))
        for col, (_, clave, tipo, _) in enumerate(COLUMNAS, start=1):
            valor = datos.get(clave)
            if clave == "F_edad_meses":
                valor = edad[0] if edad else None          # a la fecha de corte (CA-13.4)
            elif clave == "G_edad_dias":
                valor = edad[1] if edad else None
            elif clave == "X_fecha_corte":
                valor = corte_local                         # valor fijo, no una fórmula
            elif clave == "W_sexo":
                valor = sexo
            elif clave == "L_circ_testicular" and sexo != "M":
                valor = None                                # solo machos (CA-13.2)
            if valor is None:
                continue                                    # vacía, nunca 0 (CA-13.3)

            if tipo == "texto":
                valor = _texto(valor)
            elif tipo == "peso":
                valor = _peso(valor)
            elif tipo == "numero":
                valor = float(valor)
            elif tipo == "entero":
                valor = int(valor)
            elif tipo == "fecha":
                valor = _fecha(valor)
            if valor is None:
                continue
            celda = ws.cell(row=fila, column=col, value=valor)
            if tipo == "texto":
                celda.data_type = "s"                       # un folio como "=1+1" no se evalúa
            elif tipo == "peso":
                celda.number_format = FORMATO_PESO
            elif tipo == "fecha":
                celda.number_format = FORMATO_FECHA
            elif tipo == "fecha_hora":
                celda.number_format = FORMATO_FECHA_HORA

    ws.auto_filter.ref = f"A1:{get_column_letter(len(COLUMNAS))}{max(ws.max_row, 1)}"
    salida = BytesIO()
    wb.save(salida)
    return salida.getvalue()


def consultar_filas(conn, rancho_id: UUID, desde: date | None = None, hasta: date | None = None,
                    incluir_bajas: bool = False) -> list[dict]:
    """Filas de v_sabana de un rancho, ordenadas por folio.

    Sin filtros trae los animales activos. `desde` y `hasta` filtran por fecha de nacimiento
    (inclusive; los animales sin fecha de nacimiento quedan fuera si se usa alguno).
    `incluir_bajas` agrega los animales muertos, vendidos o desechados (RN-07: no se borran).
    La vista usa security_invoker, así que RLS limita las filas a los ranchos del usuario.
    """
    condiciones = ['s.rancho_id = :r']
    params: dict[str, Any] = {"r": rancho_id}
    if not incluir_bajas:
        condiciones.append("a.situacion = 'activo'")
    if desde is not None:
        condiciones.append('s."D_fecha_nacimiento" >= :desde')
        params["desde"] = desde
    if hasta is not None:
        condiciones.append('s."D_fecha_nacimiento" <= :hasta')
        params["hasta"] = hasta
    filas = conn.execute(
        text(f"""SELECT s.* FROM v_sabana s
                   JOIN animal a ON a.rancho_id = s.rancho_id AND lower(a.folio) = lower(s."A_folio")
                                AND NOT a.es_externo AND a.eliminado_en IS NULL
                  WHERE {' AND '.join(condiciones)}
                  ORDER BY lower(s."A_folio")"""),
        params,
    ).mappings().all()
    return [dict(f) for f in filas]
