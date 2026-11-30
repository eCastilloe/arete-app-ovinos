"""HU-49: host de revisión local, sin autenticación/BD/API reales.

Desde api/: python -m uvicorn tests.hu49_preview:app --host 127.0.0.1 --port 8049
No montar ni desplegar desde app.main. Todas las rutas /preview son de prueba.
"""
from dataclasses import dataclass
from html import escape
from io import BytesIO
from pathlib import Path
import secrets
from typing import Literal
from urllib.parse import quote, urlencode
from zipfile import ZipFile, ZIP_DEFLATED

from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse, RedirectResponse, Response
from fastapi.staticfiles import StaticFiles
from fastapi.templating import Jinja2Templates
from jinja2 import ChoiceLoader, Environment, FileSystemLoader, select_autoescape

from app.panel.sabana import (
    ExportContext, ExportDocument, ExportRequest, OFFLINE_MESSAGE,
    SabanaError, SabanaPanel, UnavailableExportService, XLSX_MIME,
)


API_ROOT = Path(__file__).resolve().parents[1]
RANCHES = {"a": "Rancho de ejemplo A", "b": "Rancho de ejemplo B"}
SCENARIOS = {"normal": "Descarga de prueba", "offline": "Sin conexión", "denied": "Sin permiso", "unavailable": "Servicio pendiente"}
app = FastAPI(title="HU-49 · Revisión local con archivos de prueba")
app.mount("/panel/static", StaticFiles(directory=API_ROOT / "app" / "static" / "panel"), name="panel_static")
app.mount("/fonts", StaticFiles(directory=API_ROOT.parent / "android/app/src/main/res/font"), name="fonts")
templates = Jinja2Templates(env=Environment(
    loader=ChoiceLoader([
        FileSystemLoader(API_ROOT / "tests/fixtures/hu49"),
        FileSystemLoader(API_ROOT / "app/templates/panel"),
    ]), autoescape=select_autoescape(["html"]),
))


@dataclass
class PreviewSession:
    key: str
    csrf: str
    ranch: str
    scenario: str

    def context(self):
        return ExportContext(self.key, self.ranch, RANCHES[self.ranch], self.scenario != "denied")


# This fake session exists only in the separate localhost preview process.
sessions: dict[str, PreviewSession] = {}


def fixture_xlsx(context: ExportContext, request: ExportRequest) -> bytes:
    """Small valid workbook fixture; deliberately not the 24-column Sábana."""
    rows = (
        "ARCHIVO DE PRUEBA - SIN ANIMALES REALES",
        context.ranch_name,
        f"Nacimiento desde: {request.born_from or 'Todas las fechas'}",
        f"Nacimiento hasta: {request.born_to or 'Todas las fechas'}",
        f"Incluir bajas: {'Sí' if request.include_inactive else 'No'}",
        "No sustituye el generador de HU-47 ni una exportación real.",
    )
    sheet = ''.join(f'<row r="{i}"><c r="A{i}" t="inlineStr"><is><t>{escape(value)}</t></is></c></row>' for i, value in enumerate(rows, 1))
    parts = {
        "[Content_Types].xml": '<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>',
        "_rels/.rels": '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>',
        "xl/workbook.xml": '<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="PRUEBA" sheetId="1" r:id="rId1"/></sheets></workbook>',
        "xl/_rels/workbook.xml.rels": '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>',
        "xl/worksheets/sheet1.xml": f'<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>{sheet}</sheetData></worksheet>',
    }
    stream = BytesIO()
    with ZipFile(stream, "w", ZIP_DEFLATED) as archive:
        for name, text in parts.items():
            archive.writestr(name, text.encode("utf-8"))
    return stream.getvalue()


class FixtureExportService:
    async def generate(self, context, request):
        return ExportDocument(f"Sabana_DE_PRUEBA_{context.ranch_id}.xlsx", fixture_xlsx(context, request))


def preview_url(ranch, scenario):
    return "/preview/sabana?" + urlencode({"ranch": ranch, "scenario": scenario})


def headers():
    return {
        "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff",
        "Content-Security-Policy": "default-src 'self'; script-src 'self'; style-src 'self'; font-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'",
        "Referrer-Policy": "no-referrer",
    }


def render(request, session, *, error=None, values=None, status=200):
    context = session.context() if session else None
    return templates.TemplateResponse(
        request=request, name="sabana/form.html", status_code=status, headers=headers(), context={
            "export_context": context, "preview": True, "error": error,
            "offline": bool(session and session.scenario == "offline"),
            "csrf_token": session.csrf if session else "",
            "form_action": "/preview/download", "back_url": None,
            "values": values or {"born_from": "", "born_to": "", "include_inactive": False},
            "preview_ranches": [{"label": name, "url": preview_url(key, session.scenario), "active": key == session.ranch} for key, name in RANCHES.items()] if session else [],
            "preview_scenarios": [{"label": name, "url": preview_url(session.ranch, key), "active": key == session.scenario} for key, name in SCENARIOS.items()] if session else [],
        },
    )


@app.get("/")
async def index():
    return RedirectResponse("/preview/sabana")


@app.get("/preview/sabana")
async def preview(request: Request, ranch: Literal["a", "b"] = "a",
                  scenario: Literal["normal", "offline", "denied", "unavailable"] = "normal"):
    sid = request.cookies.get("hu49_preview")
    session = sessions.get(sid)
    if session is None:
        sid = secrets.token_urlsafe(24)
        session = PreviewSession(secrets.token_urlsafe(24), secrets.token_urlsafe(24), ranch, scenario)
        sessions[sid] = session
    session.ranch, session.scenario = ranch, scenario
    error = SabanaError(403, "No tienes permiso para exportar la Sábana de este rancho.") if scenario == "denied" else None
    response = render(request, session, error=error, status=403 if error else 200)
    response.set_cookie("hu49_preview", sid, httponly=True, samesite="strict")
    return response


@app.post("/preview/download")
async def download(request: Request):
    session = sessions.get(request.cookies.get("hu49_preview"))
    form = dict(await request.form())
    try:
        if session is None:
            raise SabanaError(401, "Tu sesión venció. Vuelve a iniciar sesión.")
        if not secrets.compare_digest(str(form.get("csrf_token", "")), session.csrf):
            raise SabanaError(403, "Vuelve a abrir el formulario antes de descargar.")
        if session.scenario == "offline":
            raise SabanaError(503, OFFLINE_MESSAGE)
        async def trusted_context():
            current = sessions.get(request.cookies.get("hu49_preview"))
            return current.context() if current else None
        service = UnavailableExportService() if session.scenario == "unavailable" else FixtureExportService()
        document = await SabanaPanel(trusted_context, service).generate(form)
        return Response(document.content, media_type=XLSX_MIME, headers={
            **headers(), "Content-Disposition": "attachment; filename*=UTF-8''" + quote(document.filename),
        })
    except SabanaError as error:
        if request.headers.get("accept") == "application/json":
            return JSONResponse({"message": error.message}, status_code=error.status, headers=headers())
        values = {"born_from": form.get("born_from", ""), "born_to": form.get("born_to", ""), "include_inactive": form.get("include_inactive") == "on"}
        return render(request, session, error=error, values=values, status=error.status)
