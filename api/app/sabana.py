"""HU-47 · Generador de la Sábana .xlsx (RF-13, SRS §3.4.1).

Convierte las filas de la vista v_sabana en un libro de Excel con las 24 columnas A–X, en el
orden y con los encabezados del formato de la Asociación. No consulta la BD: recibe las filas
ya filtradas (rancho, fechas y bajas los decide el endpoint de HU-48).

Reglas del formato:
- Fechas como fecha de Excel en dd/mm/aaaa; la fecha de corte (X) con hora.
- Pesos en kg con 1 decimal. Un dato que no existe queda vacío, nunca 0 (CA-13.3).
- La circunferencia testicular solo viene en machos; en hembras L queda vacía (CA-13.2).
- Un texto que empieza con =, +, - o @ se guarda como texto: un folio o un color no puede
  convertirse en fórmula al abrir el archivo.
"""
from __future__ import annotations

from datetime import date, datetime
from decimal import Decimal
from io import BytesIO
from typing import Any, Iterable

from openpyxl import Workbook
from openpyxl.styles import Font
from openpyxl.utils import get_column_letter

from app.schemas.animal import ZONA as ZONA_JALISCO

# (columna de v_sabana, encabezado de la Sábana, tipo de dato)
COLUMNAS: list[tuple[str, str, str]] = [
    ("A_folio", "Folio", "texto"),
    ("B_adn", "ADN", "texto"),
    ("C_chip_siniiga", "Chip SINIIGA", "texto"),
    ("D_fecha_nacimiento", "Fecha nacimiento", "fecha"),
    ("E_fecha_destete", "Fecha destete", "fecha"),
    ("F_edad_meses", "Edad meses", "entero"),
    ("G_edad_dias", "Edad días", "entero"),
    ("H_peso_nacimiento", "Peso nacimiento", "kg"),
    ("I_peso_120", "Peso 120 días", "kg"),
    ("J_peso_150", "Peso 150 días", "kg"),
    ("K_peso_evaluacion", "Peso a la evaluación", "kg"),
    ("L_circ_testicular", "Circ. testicular", "cm"),
    ("M_peso_destete", "Peso destete", "kg"),
    ("N_tipo_destete_parto", "Tipo destete/parto", "texto"),
    ("O_padre", "Padre", "texto"),
    ("P_folio_padre", "Folio padre", "texto"),
    ("Q_madre", "Madre", "texto"),
    ("R_folio_madre", "Folio madre", "texto"),
    ("S_raza", "Raza", "texto"),
    ("T_tipo_parto", "Tipo de parto", "tipo_parto"),
    ("U_concepcion", "Concepción", "texto"),
    ("V_color", "Color", "texto"),
    ("W_sexo", "Sexo", "sexo"),
    ("X_fecha_corte", "Fecha de corte", "fecha_hora"),
]

TIPOS_PARTO = {"simple": "Simple", "gemelar": "Gemelar", "triple": "Triple",
               "cuadruple": "Cuádruple", "quintuple": "Quíntuple"}
FORMATOS = {"fecha": "DD/MM/YYYY", "fecha_hora": "DD/MM/YYYY HH:MM", "kg": "0.0", "cm": "0.0", "entero": "0"}
INICIO_FORMULA = ("=", "+", "-", "@")


def _valor(tipo: str, valor: Any) -> Any:
    if valor is None or valor == "":
        return None
    if tipo in ("kg", "cm"):
        return round(float(valor), 1)
    if tipo == "entero":
        return int(valor)
    if tipo == "fecha":
        return valor if isinstance(valor, date) else date.fromisoformat(str(valor))
    if tipo == "fecha_hora":
        # Excel no guarda zona: se escribe la hora de Jalisco, la misma del corte de F y G.
        momento = valor if isinstance(valor, datetime) else datetime.fromisoformat(str(valor))
        if momento.tzinfo is not None:
            momento = momento.astimezone(ZONA_JALISCO).replace(tzinfo=None)
        return momento.replace(microsecond=0)
    if tipo == "tipo_parto":
        return TIPOS_PARTO.get(str(valor), str(valor))
    if tipo == "sexo":
        # SRS §3.4.1: la columna W lleva H / M.
        return {"Hembra": "H", "Macho": "M"}.get(str(valor), str(valor))
    if isinstance(valor, Decimal):
        valor = format(valor, "f")
    return str(valor)


def generar_xlsx(filas: Iterable[dict[str, Any]]) -> tuple[bytes, int]:
    """Regresa el archivo y el número de filas de datos."""
    libro = Workbook()
    hoja = libro.active
    hoja.title = "Sábana"
    hoja.append([encabezado for _, encabezado, _ in COLUMNAS])
    for celda in hoja[1]:
        celda.font = Font(bold=True)
    hoja.freeze_panes = "A2"

    total = 0
    for numero, fila in enumerate(filas, start=2):
        total += 1
        for indice, (columna, _, tipo) in enumerate(COLUMNAS, start=1):
            valor = _valor(tipo, fila.get(columna))
            if valor is None:
                continue
            celda = hoja.cell(row=numero, column=indice, value=valor)
            if isinstance(valor, str) and valor.startswith(INICIO_FORMULA):
                celda.data_type = "s"
            if tipo in FORMATOS:
                celda.number_format = FORMATOS[tipo]

    for indice, (_, encabezado, tipo) in enumerate(COLUMNAS, start=1):
        ancho = 18 if tipo in ("fecha", "fecha_hora") else max(10, len(encabezado) + 2)
        hoja.column_dimensions[get_column_letter(indice)].width = ancho

    salida = BytesIO()
    libro.save(salida)
    return salida.getvalue(), total
