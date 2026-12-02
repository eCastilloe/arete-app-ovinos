"""HU-58 · Ensayo de la demo end-to-end contra la nube (CA-N05.1, RNF-05).

Recorre el flujo de la demo del 3 de diciembre contra la API desplegada en Render:

  1. URL de la nube (HTTPS, nunca localhost ni red local)
  2. Despertar Render: /salud con reintentos hasta que la BD responda (CA-N05.3)
  3. Login del productor (/auth/login + /auth/yo) y rancho con permiso de captura
  4. Inventario: buscar la madre por folio
  5. Parto con foto: POST /ranchos/{id}/partos → /fotos/firma → PUT al bucket → /fotos/{id}/confirmar
  6. Panel de la Asociación: login con CSRF, rancho activo y lista de partos
  7. Sábana: el endpoint de exportación (HU-48) devuelve un .xlsx

Por defecto NO escribe nada: el paso 5 solo corre con --registrar-parto, porque un parto
queda bloqueado y no se puede borrar (RN-02). Ensaya con una madre distinta de la que se
usará en vivo: dos partos de la misma hembra con menos de 120 días se rechazan.

Las contraseñas se leen de variables de entorno o se piden con getpass; nunca van en la
línea de comandos ni en el reporte.

Uso (desde api/):
    export ARETE_URL='https://<servicio>.onrender.com'
    export ARETE_EMAIL='productor@…'            # cuenta del productor (app)
    export ARETE_PANEL_EMAIL='tecnico@…'        # cuenta de la Asociación (panel)
    python scripts/ensayo_demo.py --madre-folio D-014 --registrar-parto \
        --foto ~/demo/crias.jpg --reporte ../docs/evidence/hu58/ensayo.md

Código de salida: 0 todo listo · 1 algún paso falló · 2 hay pasos pendientes.
"""
from __future__ import annotations

import argparse
import getpass
import hashlib
import ipaddress
import os
import sys
import time
import uuid
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path
from typing import Callable
from urllib.parse import urlsplit
from zoneinfo import ZoneInfo

import httpx

MEXICO = ZoneInfo("America/Mexico_City")
LIMITE_FOTO = 5_242_880                       # igual que FotoCrear.tamano_bytes
HOSTS_LOCALES = {"localhost", "10.0.2.2", "host.docker.internal"}
ESPERA_DESPERTAR = 150                        # Render free tarda ~1 min en despertar
CSRF_PANEL = "arete_panel_csrf"


# ---------- Resultado de cada paso ----------

@dataclass
class Paso:
    nombre: str
    estado: str                               # ok | falla | pendiente | omitido
    detalle: str = ""
    segundos: float = 0.0


@dataclass
class Ensayo:
    url: str
    pasos: list[Paso] = field(default_factory=list)
    inicio: datetime = field(default_factory=lambda: datetime.now(MEXICO))

    def agregar(self, paso: Paso) -> Paso:
        self.pasos.append(paso)
        marca = {"ok": "✔", "falla": "✘", "pendiente": "…", "omitido": "–"}[paso.estado]
        print(f"{marca} {paso.nombre}: {paso.detalle} ({paso.segundos:.1f} s)", flush=True)
        return paso

    def codigo_salida(self) -> int:
        estados = {p.estado for p in self.pasos}
        if "falla" in estados:
            return 1
        return 2 if "pendiente" in estados else 0

    def flujo_demo_completo(self) -> bool:
        """CA-N05.1: parto con foto → panel → Sábana, los tres en la nube."""
        clave = {p.nombre: p.estado for p in self.pasos}
        return all(clave.get(n) == "ok" for n in ("Parto con foto", "Panel de la Asociación", "Sábana"))

    def reporte_md(self) -> str:
        filas = "\n".join(f"| {i} | {p.nombre} | {p.estado} | {p.detalle} | {p.segundos:.1f} |"
                          for i, p in enumerate(self.pasos, 1))
        return (f"# Ensayo de demo · {self.inicio:%Y-%m-%d %H:%M} (hora de Ciudad de México)\n\n"
                f"API: `{self.url}`\n\n"
                "| # | Paso | Estado | Detalle | Segundos |\n|---|---|---|---|---|\n"
                f"{filas}\n\n"
                f"**Flujo de la demo completo en la nube (CA-N05.1):** "
                f"{'sí' if self.flujo_demo_completo() else 'no'}\n")


def medir(funcion: Callable[[], tuple[str, str]], nombre: str, ensayo: Ensayo) -> Paso:
    """Ejecuta un paso; cualquier excepción se reporta como falla sin cortar el reporte."""
    t0 = time.monotonic()
    try:
        estado, detalle = funcion()
    except httpx.HTTPError as exc:
        estado, detalle = "falla", f"sin conexión: {type(exc).__name__}"
    except ErrorPaso as exc:
        estado, detalle = "falla", str(exc)
    return ensayo.agregar(Paso(nombre, estado, detalle, time.monotonic() - t0))


class ErrorPaso(Exception):
    pass


def _esperar(r: httpx.Response, codigo: int, que: str) -> httpx.Response:
    if r.status_code != codigo:
        detalle = ""
        try:
            cuerpo = r.json()
            detalle = cuerpo.get("detalle") or cuerpo.get("detail") or ""
        except ValueError:
            pass
        raise ErrorPaso(f"{que}: HTTP {r.status_code} {detalle}".strip())
    return r


# ---------- Paso 1: la URL es de la nube ----------

def validar_url_nube(url: str) -> str:
    """Normaliza la URL y rechaza todo lo que no sea HTTPS público (CA-N05.1)."""
    partes = urlsplit(url.strip())
    host = (partes.hostname or "").lower()
    if partes.scheme != "https" or not host:
        raise ErrorPaso("la URL debe empezar con https:// (la demo corre en la nube)")
    if host in HOSTS_LOCALES or host.endswith(".local") or host.endswith(".localhost"):
        raise ErrorPaso(f"{host} es local; usa la URL de Render")
    try:
        ip = ipaddress.ip_address(host)
    except ValueError:
        ip = None
    if ip is not None and (ip.is_private or ip.is_loopback or ip.is_link_local):
        raise ErrorPaso(f"{host} es una IP de red local; usa la URL de Render")
    return f"https://{partes.netloc}"


# ---------- Paso 2: despertar Render ----------

def despertar(cliente: httpx.Client, limite_s: float = ESPERA_DESPERTAR,
              dormir: Callable[[float], None] = time.sleep) -> tuple[str, str]:
    intentos, esperado = 0, 0.0
    ultimo = "sin respuesta"
    while True:
        intentos += 1
        try:
            r = cliente.get("/salud", timeout=30)
            if r.status_code == 200 and r.json().get("bd") == "ok":
                return "ok", f"API y BD responden (intento {intentos})"
            ultimo = f"HTTP {r.status_code}, bd={r.json().get('bd') if r.status_code == 200 else '?'}"
        except (httpx.HTTPError, ValueError) as exc:
            ultimo = type(exc).__name__
        if esperado >= limite_s:
            raise ErrorPaso(f"no despertó en {limite_s:.0f} s ({ultimo})")
        dormir(10)
        esperado += 10


# ---------- Pasos 3 y 4: login e inventario ----------

def login_api(cliente: httpx.Client, email: str, password: str) -> dict:
    r = _esperar(cliente.post("/auth/login", json={"email": email, "password": password}),
                 200, "login")
    token = r.json()["access_token"]
    cliente.headers["Authorization"] = f"Bearer {token}"
    return _esperar(cliente.get("/auth/yo"), 200, "/auth/yo").json()


def elegir_rancho(yo: dict, rancho: str | None) -> dict:
    candidatos = [r for r in yo.get("ranchos", []) if r.get("puede_capturar")]
    if rancho:
        buscado = rancho.strip().lower()
        candidatos = [r for r in candidatos
                      if str(r["rancho_id"]) == buscado or r["nombre"].strip().lower() == buscado]
    if not candidatos:
        raise ErrorPaso("la cuenta no tiene un rancho con permiso de captura"
                        + (f" llamado '{rancho}'" if rancho else ""))
    return candidatos[0]


def buscar_madre(cliente: httpx.Client, rancho_id: str, folio: str) -> dict:
    r = _esperar(cliente.get(f"/ranchos/{rancho_id}/animales", params={"buscar": folio}),
                 200, "inventario")
    for animal in r.json().get("items", []):
        if str(animal.get("folio", "")).lower() == folio.lower():
            if animal.get("sexo") != "H":
                raise ErrorPaso(f"el folio {folio} no es una hembra")
            return animal
    raise ErrorPaso(f"no se encontró la madre con folio {folio} en el rancho")


# ---------- Paso 5: parto con foto ----------

def leer_foto(ruta: Path) -> tuple[bytes, str]:
    datos = ruta.read_bytes()
    if not 0 < len(datos) <= LIMITE_FOTO:
        raise ErrorPaso(f"la foto debe pesar entre 1 byte y 5 MB (pesa {len(datos)} bytes)")
    if datos[:3] == b"\xff\xd8\xff":
        return datos, "image/jpeg"
    if datos[:4] == b"RIFF" and datos[8:12] == b"WEBP":
        return datos, "image/webp"
    raise ErrorPaso("la foto debe ser JPEG o WebP (como la comprime la app)")


def armar_parto(madre_id: str, foto: bytes, mime: str, ahora: datetime | None = None) -> dict:
    ahora = ahora or datetime.now(MEXICO)
    return {
        "id": str(uuid.uuid4()),
        "madre_id": madre_id,
        "fecha_parto": ahora.date().isoformat(),       # RN-03 se evalúa en hora de Jalisco
        "capturado_en": ahora.isoformat(),
        "observaciones": "Ensayo de demo HU-58",
        "crias": [{"sexo": "H", "nacio_vivo": True, "peso_nacimiento_kg": 3.6, "color": "blanco"}],
        "fotos": [{"id": str(uuid.uuid4()), "sha256": hashlib.sha256(foto).hexdigest(),
                   "mime": mime, "tamano_bytes": len(foto), "tomada_en": ahora.isoformat()}],
    }


def registrar_parto_con_foto(cliente: httpx.Client, rancho_id: str, madre: dict,
                             foto: bytes, mime: str,
                             transport: httpx.BaseTransport | None = None) -> dict:
    cuerpo = armar_parto(str(madre["id"]), foto, mime)
    parto = _esperar(cliente.post(f"/ranchos/{rancho_id}/partos", json=cuerpo),
                     201, "registrar parto").json()
    foto_meta = cuerpo["fotos"][0]
    firma = _esperar(cliente.post("/fotos/firma", json={
        "foto_id": foto_meta["id"], "entidad": "parto", "entidad_id": parto["id"],
        "sha256": foto_meta["sha256"], "mime": mime, "tamano_bytes": len(foto)}),
        200, "firmar foto").json()
    # Los bytes van directo al bucket (docs/03 §7.2): sin el Bearer de la API.
    with httpx.Client(timeout=60, transport=transport) as bucket:
        subida = bucket.put(firma["url_subida"], content=foto, headers=firma.get("encabezados", {}))
    if subida.status_code not in (200, 201):
        raise ErrorPaso(f"subida al bucket: HTTP {subida.status_code}")
    estado = _esperar(cliente.post(f"/fotos/{foto_meta['id']}/confirmar"),
                      200, "confirmar foto").json()
    if estado.get("estado_subida") != "subida":
        raise ErrorPaso(f"la foto quedó '{estado.get('estado_subida')}'")
    return parto


# ---------- Paso 6: panel de la Asociación ----------

def revisar_panel(base: str, email: str, password: str, rancho_id: str,
                  folio_esperado: str | None, transport: httpx.BaseTransport | None = None) -> str:
    """Mismo recorrido que un técnico en el navegador: cookies, CSRF y rancho activo."""
    with httpx.Client(base_url=base, timeout=60, follow_redirects=False,
                      transport=transport) as web:
        _esperar(web.get("/panel/login"), 200, "abrir login del panel")
        r = web.post("/panel/login", data={"csrf": web.cookies.get(CSRF_PANEL, ""),
                                           "email": email, "password": password})
        if r.status_code != 303:
            raise ErrorPaso(f"login del panel: HTTP {r.status_code} (¿cuenta de la Asociación?)")
        r = web.post("/panel/rancho-activo", data={
            "csrf": web.cookies.get(CSRF_PANEL, ""), "rancho_id": rancho_id,
            "volver": "/panel/partos"})
        if r.status_code != 303:
            raise ErrorPaso(f"elegir rancho activo: HTTP {r.status_code}")
        pagina = _esperar(web.get("/panel/partos"), 200, "lista de partos del panel")
        if folio_esperado and folio_esperado not in pagina.text:
            raise ErrorPaso(f"el parto de {folio_esperado} no aparece en el panel")
        return "login, rancho activo y lista de partos" + (
            f" con el parto de {folio_esperado}" if folio_esperado else "")


# ---------- Paso 7: Sábana ----------

def ruta_sabana(openapi: dict) -> str | None:
    """Busca la exportación en /openapi.json: así el ensayo no adivina la ruta de HU-48."""
    for ruta, metodos in openapi.get("paths", {}).items():
        if "sabana" in ruta.lower() and "get" in metodos:
            return ruta
    return None


def exportar_sabana(cliente: httpx.Client, rancho_id: str) -> tuple[str, str]:
    openapi = _esperar(cliente.get("/openapi.json"), 200, "openapi").json()
    ruta = ruta_sabana(openapi)
    if ruta is None:
        return "pendiente", "la API desplegada no tiene endpoint de Sábana (HU-48)"
    r = _esperar(cliente.get(ruta.replace("{rancho_id}", rancho_id), timeout=120),
                 200, "exportar Sábana")
    if not r.content.startswith(b"PK"):
        raise ErrorPaso("la respuesta no es un .xlsx")
    nombre = r.headers.get("content-disposition", "")
    return "ok", f"{len(r.content):,} bytes {nombre}".strip()


# ---------- Orquestación ----------

def ensayar(args, credenciales: dict, transport: httpx.BaseTransport | None = None,
            dormir: Callable[[float], None] = time.sleep) -> Ensayo:
    ensayo = Ensayo(url=args.url)
    base = None

    def _url():
        nonlocal base
        base = validar_url_nube(args.url)
        ensayo.url = base
        return "ok", base
    if medir(_url, "URL de la nube", ensayo).estado != "ok":
        return ensayo

    with httpx.Client(base_url=base, timeout=60, transport=transport) as api:
        if medir(lambda: despertar(api, args.espera, dormir), "Despertar Render", ensayo).estado != "ok":
            return ensayo

        ctx: dict = {}

        def _login():
            yo = login_api(api, credenciales["email"], credenciales["password"])
            ctx["rancho"] = elegir_rancho(yo, args.rancho)
            return "ok", f"rancho '{ctx['rancho']['nombre']}' con permiso de captura"
        if medir(_login, "Login del productor", ensayo).estado != "ok":
            return ensayo
        rancho_id = str(ctx["rancho"]["rancho_id"])

        def _inventario():
            if not args.madre_folio:
                total = _esperar(api.get(f"/ranchos/{rancho_id}/animales", params={"tamano": 1}),
                                 200, "inventario").json()["total"]
                return "ok", f"{total} animales en el rancho"
            ctx["madre"] = buscar_madre(api, rancho_id, args.madre_folio)
            return "ok", f"madre {args.madre_folio} encontrada"
        medir(_inventario, "Inventario", ensayo)

        def _parto():
            if not args.registrar_parto:
                return "omitido", "modo solo lectura (usa --registrar-parto en el ensayo final)"
            if "madre" not in ctx:
                raise ErrorPaso("falta --madre-folio válido")
            foto, mime = leer_foto(Path(args.foto).expanduser())
            parto = registrar_parto_con_foto(api, rancho_id, ctx["madre"], foto, mime, transport)
            ctx["parto"] = parto
            return "ok", f"parto {parto['id']} bloqueado, foto subida y verificada"
        medir(_parto, "Parto con foto", ensayo)

        def _panel():
            if not credenciales.get("panel_email"):
                return "pendiente", "faltan las credenciales de la Asociación (ARETE_PANEL_EMAIL)"
            folio = args.madre_folio if "parto" in ctx else None
            return "ok", revisar_panel(base, credenciales["panel_email"],
                                       credenciales["panel_password"], rancho_id, folio, transport)
        medir(_panel, "Panel de la Asociación", ensayo)

        medir(lambda: exportar_sabana(api, rancho_id), "Sábana", ensayo)
    return ensayo


def _argumentos(argv=None):
    p = argparse.ArgumentParser(description="Ensayo end-to-end de la demo de Arete contra la nube")
    p.add_argument("--url", default=os.environ.get("ARETE_URL", ""),
                   help="URL de la API en Render (o variable ARETE_URL)")
    p.add_argument("--rancho", help="Nombre o id del rancho de la demo (por defecto el primero con captura)")
    p.add_argument("--madre-folio", help="Folio de la hembra para el parto de ensayo")
    p.add_argument("--registrar-parto", action="store_true",
                   help="Registra un parto REAL (queda bloqueado; no se puede borrar)")
    p.add_argument("--foto", help="JPEG o WebP de las crías con la madre (≤5 MB)")
    p.add_argument("--espera", type=float, default=ESPERA_DESPERTAR,
                   help="Segundos máximos para que Render despierte")
    p.add_argument("--reporte", help="Guarda el resultado en Markdown (evidencia del PR)")
    args = p.parse_args(argv)
    if args.registrar_parto and not (args.madre_folio and args.foto):
        p.error("--registrar-parto necesita --madre-folio y --foto")
    return args


def _credenciales() -> dict:
    email = os.environ.get("ARETE_EMAIL") or input("Correo del productor: ")
    password = os.environ.get("ARETE_PASSWORD") or getpass.getpass("Contraseña del productor: ")
    panel_email = os.environ.get("ARETE_PANEL_EMAIL", "")
    panel_password = os.environ.get("ARETE_PANEL_PASSWORD", "")
    if panel_email and not panel_password:
        panel_password = getpass.getpass("Contraseña de la Asociación: ")
    return {"email": email, "password": password,
            "panel_email": panel_email, "panel_password": panel_password}


def main(argv=None) -> int:
    args = _argumentos(argv)
    ensayo = ensayar(args, _credenciales())
    if args.reporte:
        destino = Path(args.reporte)
        destino.parent.mkdir(parents=True, exist_ok=True)
        destino.write_text(ensayo.reporte_md(), encoding="utf-8")
        print(f"Reporte: {destino}")
    print("Flujo de la demo completo en la nube:", "sí" if ensayo.flujo_demo_completo() else "no")
    return ensayo.codigo_salida()


if __name__ == "__main__":
    sys.exit(main())
