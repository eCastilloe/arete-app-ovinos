"""HU-45 · Datos semilla desde la Sábana real (RF-13, RF-10).

Carga un rancho de prueba a partir de `SABANA OCT 2026 DORPER.xlsx` (24 columnas A–X):
animales, partos, pesajes y destetes. Qué columnas se usan y cuáles no: docs/06_datos_semilla.md.

Uso (desde api/, con el .env de la RAMA DEV de Neon):

    python -m scripts.semilla_sabana "SABANA OCT 2026 DORPER.xlsx" --solo-validar   # no toca la BD
    python -m scripts.semilla_sabana "SABANA OCT 2026 DORPER.xlsx"                  # carga

Se puede reejecutar sin duplicar: el folio es la llave natural de los animales y cada
paso revisa si ya existe antes de insertar.

Los partos de la Sábana son históricos y la BD bloquea altas de meses cerrados (RN-03).
Por eso cada parto entra por el camino oficial de la Asociación: una corrección de tipo
"alta extemporánea" aprobada por el técnico, con evidencia marcada como semilla.
Así los triggers corren completos y no se desactiva ninguna regla.
"""
from __future__ import annotations

import argparse
import getpass
import hashlib
import os
import re
import sys
import unicodedata
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta
from decimal import Decimal, InvalidOperation
from zoneinfo import ZoneInfo

# ----------------------------------------------------------------------------
# Constantes de negocio (ver docs/06_datos_semilla.md)
# ----------------------------------------------------------------------------
NUM_COLUMNAS = 24                      # A–X
PESO_MAX_KG = Decimal(200)             # mismo tope que la API (CA-08.3)
PESO_NAC_MAX_KG = Decimal(15)          # CHECK de parto_cria: < 15
CIRC_MAX_CM = Decimal(60)              # CHECK de pesaje: < 60
EDAD_LACTANTE_DIAS = 90                # sin destete y menor a esto → cría lactante
EDAD_PRIMER_EMPADRE_DIAS = 270         # Edad1Emp del Excel del Mtro. Meléndez
INTERVALO_MIN_PARTOS = 120             # default de parametros_rancho
CHIP_SINIIGA = re.compile(r"^484[0-9]{7,12}$")
TIPO_PARTO = {1: "simple", 2: "gemelar", 3: "triple", 4: "cuadruple", 5: "quintuple"}
DESTINO_POR_SEXO = {"H": "recria_reemplazo", "M": "engorda"}  # la Sábana no trae el destino
MARCA = "Semilla Sábana OCT 2026"
ZONA = ZoneInfo("America/Mexico_City")  # Render y GitHub corren en UTC: date.today() sería "mañana" tras las 18:00


def hoy_jalisco() -> date:
    return datetime.now(ZONA).date()


# ----------------------------------------------------------------------------
# Lectura del Excel
# ----------------------------------------------------------------------------
@dataclass
class Aviso:
    fila: int | None
    columna: str | None
    codigo: str
    mensaje: str


@dataclass
class Registro:
    fila: int
    folio: str
    sexo: str                                   # 'H' | 'M'
    adn: str | None = None
    siniiga: str | None = None
    fecha_nacimiento: date | None = None
    fecha_destete: date | None = None
    peso_nac: Decimal | None = None
    peso_120: Decimal | None = None
    peso_150: Decimal | None = None
    peso_eval: Decimal | None = None
    circ_testicular: Decimal | None = None
    padre_nombre: str | None = None
    padre_folio: str | None = None
    madre_nombre: str | None = None
    madre_folio: str | None = None
    raza: str | None = None
    concepcion: str | None = None
    color: str | None = None
    peso_destete: Decimal | None = None
    fecha_corte: date | None = None


def _norm(valor) -> str:
    s = unicodedata.normalize("NFKD", str(valor or "")).encode("ascii", "ignore").decode()
    return s.strip().lower()


def _txt(v) -> str | None:
    if v is None:
        return None
    if isinstance(v, float) and v.is_integer():
        v = int(v)
    s = str(v).strip()
    return s or None


def _fecha(v) -> date | None:
    if isinstance(v, datetime):
        return v.date()
    if isinstance(v, date):
        return v
    s = _txt(v)
    if s is None:
        return None
    for formato in ("%d/%m/%Y", "%d/%m/%y", "%Y-%m-%d", "%d-%m-%Y"):
        try:
            return datetime.strptime(s, formato).date()
        except ValueError:
            continue
    raise ValueError(f"fecha no reconocida: {s!r}")


def _num(v) -> Decimal | None:
    if v is None or isinstance(v, bool):
        return None
    if isinstance(v, (int, float, Decimal)):
        return Decimal(str(v))
    s = _txt(v)
    if s is None:
        return None
    try:
        return Decimal(s.replace(",", "."))
    except InvalidOperation:
        raise ValueError(f"número no reconocido: {s!r}")


def _sexo(v) -> str | None:
    return {"h": "H", "hembra": "H", "m": "M", "macho": "M"}.get(_norm(v))


def leer_sabana(ruta: str, hoja: str | None = None, fila_encabezado: int | None = None):
    """Devuelve (registros, avisos). No toca la BD."""
    from openpyxl import load_workbook

    wb = load_workbook(ruta, read_only=True, data_only=True)
    ws = wb[hoja] if hoja else wb.active
    filas = [tuple(f) + (None,) * (NUM_COLUMNAS - len(f))
             for f in ws.iter_rows(min_row=1, max_col=NUM_COLUMNAS, values_only=True)]
    wb.close()

    if fila_encabezado is None:
        fila_encabezado = next(
            (i for i, f in enumerate(filas[:25], start=1) if _norm(f[0]) == "folio"), None)
        if fila_encabezado is None:
            raise SystemExit("No encontré el encabezado 'Folio' en la columna A "
                             "(primeras 25 filas). Indica la fila con --fila-encabezado N.")

    avisos: list[Aviso] = []
    registros: list[Registro] = []
    vistos: set[str] = set()

    def av(fila, col, codigo, msg):
        avisos.append(Aviso(fila, col, codigo, msg))

    def valor(fn, f, idx, fila, col):
        try:
            return fn(f[idx])
        except ValueError as e:
            av(fila, col, "dato_invalido", f"{e}; se ignora")
            return None

    def peso(f, idx, fila, col, maximo):
        v = valor(_num, f, idx, fila, col)
        if v is None:
            return None
        if v <= 0 or v > maximo:
            av(fila, col, "peso_fuera_de_rango", f"{v} fuera de (0, {maximo}]; se ignora")
            return None
        return v

    for n, f in enumerate(filas[fila_encabezado:], start=fila_encabezado + 1):
        if all(c is None or _txt(c) is None for c in f):
            continue
        folio = _txt(f[0])
        if folio is None:
            av(n, "A", "sin_folio", "Fila con datos pero sin folio; se omite")
            continue
        if folio.lower() in vistos:
            av(n, "A", "folio_repetido", f"Folio {folio} repetido; se conserva la primera fila")
            continue
        sexo = _sexo(f[22])
        if sexo is None:
            av(n, "W", "sexo_invalido", f"Folio {folio}: sexo {f[22]!r} no es Hembra/Macho; se omite el animal")
            continue
        vistos.add(folio.lower())

        siniiga = _txt(f[2])
        if siniiga and not CHIP_SINIIGA.match(siniiga):
            av(n, "C", "siniiga_invalido", f"{siniiga!r} no cumple 484 + 7 a 12 dígitos; se ignora")
            siniiga = None
        concepcion = (_txt(f[20]) or "").upper() or None
        if concepcion and concepcion not in ("MN", "IA", "TE"):
            av(n, "U", "concepcion_invalida", f"{concepcion!r} no es MN/IA/TE; se ignora")
            concepcion = None

        circ = valor(_num, f, 11, n, "L")
        if circ is not None and not (0 < circ < CIRC_MAX_CM):
            av(n, "L", "circ_fuera_de_rango", f"{circ} cm fuera de rango; se ignora")
            circ = None

        registros.append(Registro(
            fila=n, folio=folio, sexo=sexo, adn=_txt(f[1]), siniiga=siniiga,
            fecha_nacimiento=valor(_fecha, f, 3, n, "D"),
            fecha_destete=valor(_fecha, f, 4, n, "E"),
            peso_nac=peso(f, 7, n, "H", PESO_NAC_MAX_KG - Decimal("0.01")),
            peso_120=peso(f, 8, n, "I", PESO_MAX_KG),
            peso_150=peso(f, 9, n, "J", PESO_MAX_KG),
            peso_eval=peso(f, 10, n, "K", PESO_MAX_KG),
            circ_testicular=circ,
            peso_destete=peso(f, 12, n, "M", PESO_MAX_KG),
            padre_nombre=_txt(f[14]), padre_folio=_txt(f[15]),
            madre_nombre=_txt(f[16]), madre_folio=_txt(f[17]),
            raza=_txt(f[18]), concepcion=concepcion, color=_txt(f[21]),
            fecha_corte=valor(_fecha, f, 23, n, "X"),
        ))
    return registros, avisos


# ----------------------------------------------------------------------------
# Plan: decide qué se crea, sin tocar la BD (se puede probar y validar en seco)
# ----------------------------------------------------------------------------
@dataclass
class AnimalPlan:
    r: Registro
    categoria: str
    estado_reproductivo: str | None
    madre_folio: str | None = None
    padre_folio: str | None = None


@dataclass
class PartoPlan:
    madre_folio: str
    fecha: date
    crias: list[str]


@dataclass
class PesajePlan:
    folio: str
    tipo: str
    fecha: date
    peso: Decimal
    circ: Decimal | None = None


@dataclass
class DestetePlan:
    folio: str
    fecha: date
    peso: Decimal
    destino: str


@dataclass
class Plan:
    animales: list[AnimalPlan] = field(default_factory=list)
    externos: dict[str, tuple[str, str | None]] = field(default_factory=dict)  # folio → (sexo, nombre)
    partos: list[PartoPlan] = field(default_factory=list)
    pesajes: list[PesajePlan] = field(default_factory=list)
    destetes: list[DestetePlan] = field(default_factory=list)
    avisos: list[Aviso] = field(default_factory=list)
    fecha_corte: date | None = None


def inferir_categoria(sexo: str, fecha_nac: date | None, tiene_destete: bool, hoy: date) -> str:
    if fecha_nac is None:
        return "vientre" if sexo == "H" else "semental"
    edad = (hoy - fecha_nac).days
    if not tiene_destete and edad < EDAD_LACTANTE_DIAS:
        return "cria_lactante"
    if edad < EDAD_PRIMER_EMPADRE_DIAS:
        return "cordera_recria" if sexo == "H" else "cordero_engorda"
    return "vientre" if sexo == "H" else "semental"


def planear(registros: list[Registro], hoy: date, fecha_corte: date | None = None,
            intervalo_min_partos: int = INTERVALO_MIN_PARTOS) -> Plan:
    plan = Plan()
    av = plan.avisos
    por_folio = {r.folio.lower(): r for r in registros}

    if fecha_corte is None:
        fecha_corte = next((r.fecha_corte for r in registros if r.fecha_corte), None)
    plan.fecha_corte = min(fecha_corte or hoy, hoy)

    # --- progenitores -----------------------------------------------------------
    def progenitor(r: Registro, rol: str) -> str | None:
        folio, nombre = ((r.madre_folio, r.madre_nombre) if rol == "madre"
                         else (r.padre_folio, r.padre_nombre))
        col = "R" if rol == "madre" else "P"
        sexo_esperado = "H" if rol == "madre" else "M"
        if folio is None:
            if nombre:
                av.append(Aviso(r.fila, col, "progenitor_sin_folio",
                                f"{r.folio}: {rol} '{nombre}' sin folio; no se puede ligar"))
            return None
        if folio.lower() == r.folio.lower():
            av.append(Aviso(r.fila, col, "progenitor_es_el_mismo", f"{r.folio}: se lista como su propio {rol}"))
            return None
        p = por_folio.get(folio.lower())
        if p is None:  # no está en la hoja: referencia externa (no cuenta en inventario)
            plan.externos.setdefault(folio, (sexo_esperado, nombre))
            return folio
        if p.sexo != sexo_esperado:
            av.append(Aviso(r.fila, col, "progenitor_sexo", f"{r.folio}: {rol} {folio} tiene sexo {p.sexo}; no se liga"))
            return None
        if p.fecha_nacimiento and r.fecha_nacimiento and p.fecha_nacimiento >= r.fecha_nacimiento:
            av.append(Aviso(r.fila, col, "progenitor_mas_joven",
                            f"{r.folio}: {rol} {folio} no nació antes que la cría; no se liga"))
            return None
        return p.folio

    for r in registros:
        tiene_destete = r.fecha_destete is not None and r.peso_destete is not None
        plan.animales.append(AnimalPlan(
            r=r,
            categoria=inferir_categoria(r.sexo, r.fecha_nacimiento, tiene_destete, hoy),
            estado_reproductivo=None,
            madre_folio=progenitor(r, "madre"),
            padre_folio=progenitor(r, "padre"),
        ))
    for a in plan.animales:
        a.estado_reproductivo = "vacia" if a.categoria == "vientre" else None

    # --- partos: crías con la misma madre (de la hoja) y fecha de nacimiento ---------
    grupos: dict[tuple[str, date], list[str]] = defaultdict(list)
    for a in plan.animales:
        r = a.r
        if (a.madre_folio and a.madre_folio.lower() in por_folio and r.fecha_nacimiento
                and r.fecha_nacimiento <= hoy):
            grupos[(a.madre_folio.lower(), r.fecha_nacimiento)].append(r.folio)
    ultimo_parto: dict[str, date] = {}
    for (madre, fecha), crias in sorted(grupos.items(), key=lambda kv: (kv[0][0], kv[0][1])):
        if len(crias) > 5:
            av.append(Aviso(None, "T", "parto_con_mas_de_5_crias", f"Madre {madre} {fecha}: {len(crias)} crías; sin parto"))
            continue
        previo = ultimo_parto.get(madre)
        if previo and (fecha - previo).days < intervalo_min_partos:
            av.append(Aviso(None, "D", "intervalo_entre_partos",
                            f"Madre {madre}: partos {previo} y {fecha} a menos de {intervalo_min_partos} días; "
                            f"las crías de {fecha} quedan sin parto"))
            continue
        ultimo_parto[madre] = fecha
        plan.partos.append(PartoPlan(por_folio[madre].folio, fecha, crias))

    peso_nac_ok = {f for p in plan.partos for f in p.crias}
    for a in plan.animales:
        if a.r.peso_nac is not None and a.r.folio not in peso_nac_ok:
            av.append(Aviso(a.r.fila, "H", "peso_nac_sin_parto",
                            f"{a.r.folio}: peso al nacimiento sin parto registrado; se ignora"))

    # --- pesajes y destetes -----------------------------------------------------
    for a in plan.animales:
        r = a.r
        for tipo, peso, dias, col in (("d120", r.peso_120, 120, "I"), ("d150", r.peso_150, 150, "J")):
            if peso is None:
                continue
            if r.fecha_nacimiento is None:
                av.append(Aviso(r.fila, col, "pesaje_sin_fecha_nac", f"{r.folio}: sin fecha de nacimiento no se sabe cuándo fue el pesaje de {dias} d"))
                continue
            fecha = r.fecha_nacimiento + timedelta(days=dias)
            if fecha > hoy:
                av.append(Aviso(r.fila, col, "pesaje_en_el_futuro", f"{r.folio}: el pesaje de {dias} d caería el {fecha} (futuro)"))
                continue
            plan.pesajes.append(PesajePlan(r.folio, tipo, fecha, peso))

        circ = r.circ_testicular
        if circ is not None and r.sexo != "M":
            av.append(Aviso(r.fila, "L", "circ_en_hembra", f"{r.folio}: circunferencia testicular en hembra; se ignora"))
            circ = None
        if r.peso_eval is not None:
            fecha = plan.fecha_corte
            if r.fecha_nacimiento and fecha < r.fecha_nacimiento:
                av.append(Aviso(r.fila, "K", "evaluacion_antes_de_nacer", f"{r.folio}: fecha de corte anterior al nacimiento"))
            else:
                plan.pesajes.append(PesajePlan(r.folio, "evaluacion", fecha, r.peso_eval, circ))
        elif circ is not None:
            av.append(Aviso(r.fila, "L", "circ_sin_peso_evaluacion", f"{r.folio}: circunferencia sin peso a la evaluación; se ignora"))

        if (r.fecha_destete is None) != (r.peso_destete is None):
            av.append(Aviso(r.fila, "E/M", "destete_incompleto", f"{r.folio}: el destete necesita fecha (E) y peso (M); se ignora"))
        elif r.fecha_destete is not None:
            if r.fecha_destete > hoy or (r.fecha_nacimiento and r.fecha_destete < r.fecha_nacimiento):
                av.append(Aviso(r.fila, "E", "fecha_destete_invalida", f"{r.folio}: fecha de destete fuera de rango; se ignora"))
            else:
                plan.destetes.append(DestetePlan(r.folio, r.fecha_destete, r.peso_destete, DESTINO_POR_SEXO[r.sexo]))
    return plan


# ----------------------------------------------------------------------------
# Carga a la BD (idempotente)
# ----------------------------------------------------------------------------
@dataclass
class Resultado:
    contadores: Counter = field(default_factory=Counter)
    fallos: list[str] = field(default_factory=list)


def _primera_linea(e: Exception) -> str:
    orig = getattr(e, "orig", e)
    return (str(orig).strip().splitlines() or [repr(e)])[0]


def cargar(plan: Plan, *, asociacion: str, rancho: str, email_tecnico: str,
           email_productor: str, pedir_password) -> Resultado:
    from sqlalchemy import text
    from sqlalchemy.exc import DBAPIError

    from app.db import engine
    from app.seguridad import hashear_password

    res = Resultado()
    cont = res.contadores

    def como(conn, usuario_id):
        conn.execute(text("SELECT set_config('app.usuario_id', :u, true)"), {"u": str(usuario_id)})

    def usuario(conn, nombre, email):
        uid = conn.execute(
            text("SELECT id FROM usuario WHERE lower(email) = lower(:e) AND eliminado_en IS NULL"),
            {"e": email}).scalar()
        if uid:
            return uid
        cont["usuarios_creados"] += 1
        return conn.execute(
            text("INSERT INTO usuario (nombre, email, password_hash) VALUES (:n, :e, :h) RETURNING id"),
            {"n": nombre, "e": email, "h": hashear_password(pedir_password())}).scalar_one()

    # ---- 1. Asociación, usuarios demo y rancho --------------------------------
    with engine.begin() as conn:
        aso_id = conn.execute(text("SELECT id FROM asociacion WHERE lower(nombre) = lower(:n)"),
                              {"n": asociacion}).scalar()
        if aso_id is None:
            aso_id = conn.execute(text("INSERT INTO asociacion (nombre) VALUES (:n) RETURNING id"),
                                  {"n": asociacion}).scalar_one()
            cont["asociacion_creada"] += 1
        tec_id = usuario(conn, "Técnico Demo", email_tecnico)
        prod_id = usuario(conn, "Productor Demo", email_productor)
        conn.execute(text("""INSERT INTO membresia_asociacion (usuario_id, asociacion_id, rol)
                             VALUES (:u, :a, 'tecnico') ON CONFLICT (usuario_id, asociacion_id) DO NOTHING"""),
                     {"u": tec_id, "a": aso_id})
        como(conn, tec_id)
        rancho_id = conn.execute(
            text("""SELECT id FROM rancho WHERE asociacion_id = :a AND lower(nombre) = lower(:n)
                      AND eliminado_en IS NULL"""), {"a": aso_id, "n": rancho}).scalar()
        if rancho_id is None:
            rancho_id = conn.execute(
                text("""INSERT INTO rancho (asociacion_id, propietario_id, nombre, domicilio)
                        VALUES (:a, :p, :n, 'Rancho de datos semilla') RETURNING id"""),
                {"a": aso_id, "p": prod_id, "n": rancho}).scalar_one()
            cont["rancho_creado"] += 1
        conn.execute(text("""INSERT INTO membresia_rancho (usuario_id, rancho_id, rol, puede_capturar,
                                                           puede_editar, puede_exportar, otorgado_por)
                             VALUES (:u, :r, 'productor', true, true, true, :o)
                             ON CONFLICT (usuario_id, rancho_id) WHERE eliminado_en IS NULL DO NOTHING"""),
                     {"u": prod_id, "r": rancho_id, "o": tec_id})
        conn.execute(text("INSERT INTO parametros_rancho (rancho_id) VALUES (:r) ON CONFLICT (rancho_id) DO NOTHING"),
                     {"r": rancho_id})
        razas = {n: i for i, n in conn.execute(text("SELECT id, lower(nombre) FROM raza"))}

    ids: dict[str, str] = {}  # folio (minúsculas) → animal.id

    # ---- 2. Animales (sin progenitores; se ligan en el paso 3) ------------------
    with engine.begin() as conn:
        como(conn, tec_id)

        def buscar(folio, externo):
            return conn.execute(
                text("""SELECT id FROM animal WHERE rancho_id = :r AND lower(folio) = lower(:f)
                          AND es_externo = :x AND eliminado_en IS NULL"""),
                {"r": rancho_id, "f": folio, "x": externo}).scalar()

        for folio, (sexo, nombre) in plan.externos.items():
            animal_id = buscar(folio, True)
            if animal_id is None:
                try:
                    with conn.begin_nested():
                        animal_id = conn.execute(
                            text("""INSERT INTO animal (rancho_id, folio, nombre, sexo, motivo_ingreso, categoria,
                                                        es_externo, observaciones)
                                    VALUES (:r, :f, :n, :s, 'referencia_externa', :c, true, :o) RETURNING id"""),
                            {"r": rancho_id, "f": folio, "n": nombre, "s": sexo,
                             "c": "vientre" if sexo == "H" else "semental", "o": MARCA}).scalar_one()
                    cont["progenitores_externos_creados"] += 1
                except DBAPIError as e:
                    res.fallos.append(f"Progenitor externo {folio}: {_primera_linea(e)}")
                    continue
            ids["ext:" + folio.lower()] = str(animal_id)

        for a in plan.animales:
            r = a.r
            existente = buscar(r.folio, False)
            if existente:
                ids[r.folio.lower()] = str(existente)
                cont["animales_ya_existian"] += 1
                continue
            raza_id = razas.get((r.raza or "").lower())
            try:
                with conn.begin_nested():
                    animal_id = conn.execute(
                        text("""INSERT INTO animal (rancho_id, folio, siniiga, adn, sexo, raza_id, color,
                                   fecha_nacimiento, motivo_ingreso, fecha_ingreso, categoria,
                                   estado_reproductivo, metodo_concepcion, observaciones)
                                VALUES (:rancho, :folio, :siniiga, :adn, :sexo, :raza, :color,
                                   :nac, 'registro_inicial', COALESCE(:nac, current_date), :cat,
                                   :estado, :conc, :obs) RETURNING id"""),
                        {"rancho": rancho_id, "folio": r.folio, "siniiga": r.siniiga, "adn": r.adn,
                         "sexo": r.sexo, "raza": raza_id, "color": r.color, "nac": r.fecha_nacimiento,
                         "cat": a.categoria, "estado": a.estado_reproductivo, "conc": r.concepcion,
                         "obs": f"{MARCA} (fila {r.fila})"}).scalar_one()
                ids[r.folio.lower()] = str(animal_id)
                cont["animales_creados"] += 1
                if r.raza and raza_id is None:
                    plan.avisos.append(Aviso(r.fila, "S", "raza_desconocida",
                                             f"{r.folio}: raza {r.raza!r} no está en el catálogo; queda sin raza"))
            except DBAPIError as e:
                res.fallos.append(f"Animal {r.folio} (fila {r.fila}): {_primera_linea(e)}")

        # ---- 3. Progenitores (solo donde aún no tienen) --------------------------
        def id_de(folio):
            return ids.get(folio.lower()) or ids.get("ext:" + folio.lower())

        for a in plan.animales:
            animal_id = ids.get(a.r.folio.lower())
            if not animal_id:
                continue
            for columna, folio in (("madre_id", a.madre_folio), ("padre_id", a.padre_folio)):
                padre_id = id_de(folio) if folio else None
                if not padre_id:
                    continue
                try:
                    with conn.begin_nested():
                        ligado = conn.execute(
                            text(f"UPDATE animal SET {columna} = :p WHERE id = :id AND {columna} IS NULL RETURNING id"),
                            {"p": padre_id, "id": animal_id}).first()
                    cont["progenitores_ligados"] += 1 if ligado else 0
                except DBAPIError as e:
                    res.fallos.append(f"{a.r.folio} {columna}: {_primera_linea(e)}")

    # ---- 4. Partos por alta extemporánea aprobada (uno por transacción) -------
    registro_de = {a.r.folio: a.r for a in plan.animales}
    for p in plan.partos:
        madre_id = ids.get(p.madre_folio.lower())
        crias = [ids.get(f.lower()) for f in p.crias]
        if not madre_id or not all(crias):
            res.fallos.append(f"Parto de {p.madre_folio} {p.fecha}: faltan animales creados")
            continue
        try:
            with engine.begin() as conn:
                como(conn, tec_id)
                estados = [conn.execute(text("SELECT parto_origen_id, madre_id FROM animal WHERE id = :a"),
                                        {"a": c}).one() for c in crias]
                if all(e[0] for e in estados):
                    cont["partos_ya_existian"] += 1
                    continue
                if any(e[0] for e in estados) or any(str(e[1]) != str(madre_id) for e in estados):
                    res.fallos.append(f"Parto de {p.madre_folio} {p.fecha}: crías en estado inconsistente; revisar a mano")
                    continue

                corr = conn.execute(
                    text("""INSERT INTO correccion (rancho_id, tipo, motivo, datos_propuestos, solicitada_por)
                            VALUES (:r, 'alta_extemporanea', :m, CAST(:d AS jsonb), :u) RETURNING id"""),
                    {"r": rancho_id, "m": f"{MARCA}: carga inicial de historial", "u": tec_id,
                     "d": '{"origen": "semilla"}'}).scalar_one()
                ruta = f"semilla/{rancho_id}/{corr}.jpg"
                conn.execute(  # evidencia de relleno: solo metadatos, no hay archivo en el bucket
                    text("""INSERT INTO foto_evidencia (rancho_id, correccion_id, ruta, sha256, mime, bytes)
                            VALUES (:r, :c, :ruta, :h, 'image/jpeg', 1)"""),
                    {"r": rancho_id, "c": corr, "ruta": ruta, "h": hashlib.sha256(ruta.encode()).hexdigest()})
                conn.execute(text("UPDATE correccion SET estado = 'aprobada' WHERE id = :c"), {"c": corr})
                conn.execute(text("SELECT fn_iniciar_correccion(:c)"), {"c": corr})
                parto_id = conn.execute(
                    text("""INSERT INTO parto (rancho_id, madre_id, fecha_parto, crias_nacidas, crias_vivas,
                                               capturado_en, observaciones)
                            VALUES (:r, :m, :f, :n, :n, now(), :o) RETURNING id"""),
                    {"r": rancho_id, "m": madre_id, "f": p.fecha, "n": len(crias), "o": MARCA}).scalar_one()
                for orden, (folio, cria_id) in enumerate(zip(p.crias, crias), start=1):
                    r = registro_de[folio]
                    conn.execute(
                        text("""UPDATE animal SET parto_origen_id = :p, tipo_parto_nacimiento = :t
                                 WHERE id = :a"""),
                        {"p": parto_id, "t": TIPO_PARTO[len(crias)], "a": cria_id})
                    conn.execute(
                        text("""INSERT INTO parto_cria (rancho_id, parto_id, orden, sexo, peso_nacimiento_kg,
                                                        nacio_vivo, cria_id)
                                VALUES (:r, :p, :o, :s, :w, true, :a)"""),
                        {"r": rancho_id, "p": parto_id, "o": orden, "s": r.sexo, "w": r.peso_nac, "a": cria_id})
                conn.execute(text("SELECT fn_finalizar_correccion(:c, :p)"), {"c": corr, "p": parto_id})
            cont["partos_creados"] += 1
        except DBAPIError as e:  # los constraint triggers diferidos fallan aquí, al COMMIT
            res.fallos.append(f"Parto de {p.madre_folio} {p.fecha}: {_primera_linea(e)}")

    # ---- 5. Pesajes y destetes --------------------------------------------------
    with engine.begin() as conn:
        como(conn, tec_id)

        def pesaje(animal_id, tipo, fecha, peso, circ=None):
            ya = conn.execute(text("SELECT id FROM pesaje WHERE animal_id = :a AND tipo = :t AND eliminado_en IS NULL"),
                              {"a": animal_id, "t": tipo}).scalar()
            if ya:
                return ya, False
            nuevo = conn.execute(
                text("""INSERT INTO pesaje (rancho_id, animal_id, fecha, tipo, peso_kg, circunferencia_testicular_cm)
                        VALUES (:r, :a, :f, :t, :p, :c) RETURNING id"""),
                {"r": rancho_id, "a": animal_id, "f": fecha, "t": tipo, "p": peso, "c": circ}).scalar_one()
            return nuevo, True

        for ps in plan.pesajes:
            animal_id = ids.get(ps.folio.lower())
            if not animal_id:
                continue
            try:
                with conn.begin_nested():
                    _, creado = pesaje(animal_id, ps.tipo, ps.fecha, ps.peso, ps.circ)
                cont["pesajes_creados" if creado else "pesajes_ya_existian"] += 1
            except DBAPIError as e:
                res.fallos.append(f"Pesaje {ps.tipo} de {ps.folio}: {_primera_linea(e)}")

        for d in plan.destetes:
            animal_id = ids.get(d.folio.lower())
            if not animal_id:
                continue
            try:
                with conn.begin_nested():
                    if conn.execute(text("SELECT 1 FROM destete WHERE cria_id = :c AND eliminado_en IS NULL"),
                                    {"c": animal_id}).first():
                        cont["destetes_ya_existian"] += 1
                        continue
                    pesaje_id, creado = pesaje(animal_id, "destete", d.fecha, d.peso)
                    if creado:
                        cont["pesajes_creados"] += 1
                    conn.execute(
                        text("""INSERT INTO destete (rancho_id, cria_id, madre_id, fecha, pesaje_id, destino)
                                VALUES (:r, :c, (SELECT madre_id FROM animal WHERE id = :c), :f, :p, :d)"""),
                        {"r": rancho_id, "c": animal_id, "f": d.fecha, "p": pesaje_id, "d": d.destino})
                cont["destetes_creados"] += 1
            except DBAPIError as e:
                res.fallos.append(f"Destete de {d.folio}: {_primera_linea(e)}")

        # Madres que quedaron en lactancia por el trigger del parto pero cuyas crías ya no son lactantes.
        cont["madres_a_mantenimiento"] += conn.execute(
            text("""UPDATE animal m SET estado_reproductivo = 'vacia'
                     WHERE m.rancho_id = :r AND m.estado_reproductivo = 'lactancia' AND m.eliminado_en IS NULL
                       AND NOT EXISTS (SELECT 1 FROM animal c WHERE c.madre_id = m.id AND c.eliminado_en IS NULL
                                          AND c.situacion = 'activo' AND c.categoria = 'cria_lactante')"""),
            {"r": rancho_id}).rowcount
    return res


# ----------------------------------------------------------------------------
# Línea de comandos
# ----------------------------------------------------------------------------
def _resumen_plan(plan: Plan) -> None:
    print("Plan de carga (sin tocar la BD):")
    print(f"  animales de la hoja ........ {len(plan.animales)}")
    print(f"  progenitores externos ...... {len(plan.externos)}")
    print(f"  partos (alta extemporánea) . {len(plan.partos)}")
    print(f"  pesajes .................... {len(plan.pesajes)}")
    print(f"  destetes ................... {len(plan.destetes)}")
    print(f"  fecha de corte usada ....... {plan.fecha_corte}")
    categorias = Counter(a.categoria for a in plan.animales)
    print("  categorías inferidas ....... " + ", ".join(f"{k}={v}" for k, v in sorted(categorias.items())))


def _resumen_avisos(avisos: list[Aviso], limite: int = 40) -> None:
    if not avisos:
        print("Sin avisos.")
        return
    por_codigo = Counter(a.codigo for a in avisos)
    print(f"Avisos ({len(avisos)}): " + ", ".join(f"{k}={v}" for k, v in por_codigo.most_common()))
    for a in avisos[:limite]:
        donde = f"fila {a.fila}" if a.fila else "general"
        print(f"  - [{a.codigo}] {donde}, col {a.columna or '-'}: {a.mensaje}")
    if len(avisos) > limite:
        print(f"  … y {len(avisos) - limite} más")


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description="Carga un rancho de prueba desde la Sábana (.xlsx).")
    ap.add_argument("xlsx", help="Ruta de SABANA OCT 2026 DORPER.xlsx")
    ap.add_argument("--hoja", help="Nombre de la hoja (por defecto, la activa)")
    ap.add_argument("--fila-encabezado", type=int, help="Fila del encabezado (por defecto, se busca 'Folio')")
    ap.add_argument("--rancho", default="Rancho Demo Dorper")
    ap.add_argument("--asociacion", default="Asociación Demo Arete")
    ap.add_argument("--email-tecnico", default="tecnico.demo@arete.invalid")
    ap.add_argument("--email-productor", default="productor.demo@arete.invalid")
    ap.add_argument("--fecha-corte", type=date.fromisoformat, help="AAAA-MM-DD; por defecto, la columna X")
    ap.add_argument("--solo-validar", action="store_true", help="Lee y planea, sin conectarse a la BD")
    ap.add_argument("--si", action="store_true", help="No pedir confirmación")
    args = ap.parse_args(argv)

    registros, avisos = leer_sabana(args.xlsx, args.hoja, args.fila_encabezado)
    plan = planear(registros, hoy=hoy_jalisco(), fecha_corte=args.fecha_corte)
    plan.avisos[:0] = avisos
    print(f"Leídas {len(registros)} filas de animales de {args.xlsx}")
    _resumen_plan(plan)

    if args.solo_validar:
        _resumen_avisos(plan.avisos)
        return 0

    from app.db import engine
    destino = f"{engine.url.host}/{engine.url.database}"
    print(f"\nDestino: {destino}")
    if not args.si and input("¿Es la rama DEV de Neon y quieres cargar aquí? (escribe 'si'): ").strip().lower() != "si":
        print("Cancelado.")
        return 1

    def pedir_password() -> str:
        return os.environ.get("ARETE_SEMILLA_PASSWORD") or getpass.getpass("Contraseña para las cuentas demo nuevas: ")

    res = cargar(plan, asociacion=args.asociacion, rancho=args.rancho, email_tecnico=args.email_tecnico,
                 email_productor=args.email_productor, pedir_password=pedir_password)
    print("\nResultado:")
    for k, v in sorted(res.contadores.items()):
        print(f"  {k}: {v}")
    _resumen_avisos(plan.avisos)
    if res.fallos:
        print(f"\nFALLOS ({len(res.fallos)}):")
        for f in res.fallos:
            print("  -", f)
        return 1
    print("\nListo. Reejecutar no duplica nada.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
