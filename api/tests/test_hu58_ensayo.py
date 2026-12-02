"""HU-58 · Pruebas del ensayo de demo (scripts/ensayo_demo.py).

No usan BD ni red: un servidor falso con httpx.MockTransport imita la API de Render,
el bucket de Supabase y el panel (cookies + CSRF). Verifican que el ensayo:
- se niega a correr contra localhost o la red local (CA-N05.1);
- espera a que Render despierte (CA-N05.3);
- recorre parto con foto → panel → Sábana y solo dice "completo" si los tres pasan;
- no escribe nada sin --registrar-parto y nunca imprime la contraseña.
"""
import hashlib
import importlib.util
import json
import sys
from datetime import datetime
from pathlib import Path
from types import SimpleNamespace
from urllib.parse import parse_qs

import httpx
import pytest

RUTA = Path(__file__).resolve().parents[1] / "scripts" / "ensayo_demo.py"
spec = importlib.util.spec_from_file_location("ensayo_demo", RUTA)
ensayo_demo = importlib.util.module_from_spec(spec)
sys.modules["ensayo_demo"] = ensayo_demo   # dataclasses busca el módulo aquí
spec.loader.exec_module(ensayo_demo)

BASE = "https://arete-api.onrender.com"
RANCHO = "11111111-1111-4111-8111-111111111111"
MADRE = "22222222-2222-4222-8222-222222222222"
PARTO = "33333333-3333-4333-8333-333333333333"
JPEG = b"\xff\xd8\xff\xe0" + b"0" * 2000
CREDENCIALES = {"email": "productor@demo.mx", "password": "Secreto-Productor-1",
                "panel_email": "tecnico@demo.mx", "panel_password": "Secreto-Tecnico-1"}


class ServidorFalso:
    """Imita Render + Supabase. `fallos_salud` simula el arranque en frío."""

    def __init__(self, fallos_salud=0, con_sabana=False, bd="ok"):
        self.fallos_salud = fallos_salud
        self.con_sabana = con_sabana
        self.bd = bd
        self.peticiones: list[tuple[str, str]] = []
        self.parto_recibido = None
        self.bytes_subidos = None
        self.partos_en_panel: list[str] = []

    def __call__(self, request: httpx.Request) -> httpx.Response:
        metodo, ruta = request.method, request.url.path
        self.peticiones.append((metodo, ruta))
        if request.url.host == "bucket.supabase.co":
            self.bytes_subidos = request.content
            return httpx.Response(200)
        if ruta == "/salud":
            if self.fallos_salud:
                self.fallos_salud -= 1
                return httpx.Response(502)
            return httpx.Response(200, json={"estado": "ok", "bd": self.bd})
        if ruta == "/auth/login":
            ok = json.loads(request.content)["password"] == CREDENCIALES["password"]
            return (httpx.Response(200, json={"access_token": "tok", "refresh_token": "r",
                                              "expira_en": 3600})
                    if ok else httpx.Response(401, json={"detail": "Usuario o contraseña incorrectos"}))
        if ruta.startswith("/panel"):
            return self._panel(request, metodo, ruta)
        if request.headers.get("authorization") != "Bearer tok":
            return httpx.Response(401)
        if ruta == "/auth/yo":
            return httpx.Response(200, json={"usuario_id": "u", "ranchos": [
                {"rancho_id": RANCHO, "nombre": "Rancho Demo", "puede_capturar": True}]})
        if ruta == f"/ranchos/{RANCHO}/animales":
            return httpx.Response(200, json={"total": 30, "items": [
                {"id": MADRE, "folio": "D-014", "sexo": "H"}]})
        if ruta == f"/ranchos/{RANCHO}/partos" and metodo == "POST":
            self.parto_recibido = json.loads(request.content)
            self.partos_en_panel.append("D-014")
            return httpx.Response(201, json={"id": PARTO})
        if ruta == "/fotos/firma":
            return httpx.Response(200, json={
                "url_subida": "https://bucket.supabase.co/subir?token=x",
                "encabezados": {"content-type": "image/jpeg"}})
        if ruta.endswith("/confirmar"):
            ok = (self.bytes_subidos is not None and hashlib.sha256(self.bytes_subidos).hexdigest()
                  == self.parto_recibido["fotos"][0]["sha256"])
            return httpx.Response(200, json={"estado_subida": "subida" if ok else "fallida"})
        if ruta == "/openapi.json":
            paths = {"/salud": {"get": {}}}
            if self.con_sabana:
                paths["/ranchos/{rancho_id}/sabana"] = {"get": {}}
            return httpx.Response(200, json={"paths": paths})
        if ruta == f"/ranchos/{RANCHO}/sabana":
            return httpx.Response(200, content=b"PK\x03\x04xlsx", headers={
                "content-disposition": "attachment; filename=Sabana_Rancho_Demo_2026-12-02.xlsx"})
        return httpx.Response(404)

    def _panel(self, request, metodo, ruta):
        cookies = request.headers.get("cookie", "")
        if ruta == "/panel/login" and metodo == "GET":
            return httpx.Response(200, text="<form>",
                                  headers={"set-cookie": "arete_panel_csrf=c1; Path=/panel; Secure"})
        form = parse_qs(request.content.decode()) if metodo == "POST" else {}
        if metodo == "POST" and f"arete_panel_csrf={form.get('csrf', [''])[0]}" not in cookies:
            return httpx.Response(403)
        if ruta == "/panel/login":
            if form["password"][0] != CREDENCIALES["panel_password"]:
                return httpx.Response(401)
            return httpx.Response(303, headers=[
                ("location", "/panel/ranchos"),
                ("set-cookie", "arete_panel_token=t; Path=/panel; Secure"),
                ("set-cookie", "arete_panel_csrf=c2; Path=/panel; Secure")])
        if ruta == "/panel/rancho-activo":
            if "arete_panel_token=t" not in cookies or form["rancho_id"][0] != RANCHO:
                return httpx.Response(404)
            return httpx.Response(303, headers={"location": form["volver"][0]})
        if ruta == "/panel/partos" and "arete_panel_token=t" in cookies:
            return httpx.Response(200, text="<table>" + "".join(self.partos_en_panel) + "</table>")
        return httpx.Response(303, headers={"location": "/panel/login"})


def _args(tmp_path, **cambios):
    foto = tmp_path / "crias.jpg"
    foto.write_bytes(JPEG)
    base = dict(url=BASE, rancho=None, madre_folio="D-014", registrar_parto=True,
                foto=str(foto), espera=60, reporte=None)
    base.update(cambios)
    return SimpleNamespace(**base)


def _correr(tmp_path, servidor, credenciales=CREDENCIALES, **cambios):
    esperas = []
    resultado = ensayo_demo.ensayar(_args(tmp_path, **cambios), credenciales,
                                    transport=httpx.MockTransport(servidor), dormir=esperas.append)
    return resultado, {p.nombre: p for p in resultado.pasos}, esperas


# ---------- URL de la nube (CA-N05.1) ----------

@pytest.mark.parametrize("url", [
    "http://arete-api.onrender.com", "https://localhost:8000", "https://127.0.0.1",
    "https://10.0.2.2:8000", "https://192.168.1.20", "https://mi-pc.local", "arete-api.onrender.com"])
def test_rechaza_urls_que_no_son_la_nube(url):
    with pytest.raises(ensayo_demo.ErrorPaso):
        ensayo_demo.validar_url_nube(url)


def test_acepta_render_y_quita_la_ruta():
    assert ensayo_demo.validar_url_nube(" https://arete-api.onrender.com/docs ") == BASE


def test_url_local_corta_el_ensayo_sin_hacer_peticiones(tmp_path):
    servidor = ServidorFalso()
    resultado, pasos, _ = _correr(tmp_path, servidor, url="http://localhost:8000")
    assert pasos["URL de la nube"].estado == "falla"
    assert servidor.peticiones == []
    assert resultado.codigo_salida() == 1


# ---------- Despertar Render (CA-N05.3) ----------

def test_espera_a_que_render_despierte(tmp_path):
    _, pasos, esperas = _correr(tmp_path, ServidorFalso(fallos_salud=3))
    assert pasos["Despertar Render"].estado == "ok"
    assert "intento 4" in pasos["Despertar Render"].detalle
    assert esperas == [10, 10, 10]


def test_falla_si_la_bd_no_responde_en_el_limite(tmp_path):
    _, pasos, esperas = _correr(tmp_path, ServidorFalso(bd="sin conexión"), espera=30)
    assert pasos["Despertar Render"].estado == "falla"
    assert "bd=sin conexión" in pasos["Despertar Render"].detalle
    assert len(esperas) == 3
    assert "Login del productor" not in pasos


# ---------- Flujo completo ----------

def test_flujo_completo_parto_panel_y_sabana(tmp_path):
    servidor = ServidorFalso(con_sabana=True)
    resultado, pasos, _ = _correr(tmp_path, servidor)

    assert {n: p.estado for n, p in pasos.items()} == {
        "URL de la nube": "ok", "Despertar Render": "ok", "Login del productor": "ok",
        "Inventario": "ok", "Parto con foto": "ok", "Panel de la Asociación": "ok", "Sábana": "ok"}
    assert resultado.flujo_demo_completo()
    assert resultado.codigo_salida() == 0
    # La foto que llegó al bucket es la misma cuyo hash se comprometió con el parto (RN-02).
    assert servidor.bytes_subidos == JPEG
    foto = servidor.parto_recibido["fotos"][0]
    assert foto["sha256"] == hashlib.sha256(JPEG).hexdigest() and foto["tamano_bytes"] == len(JPEG)
    assert servidor.parto_recibido["madre_id"] == MADRE
    assert "D-014" in pasos["Panel de la Asociación"].detalle
    assert "Sabana_Rancho_Demo" in pasos["Sábana"].detalle


def test_sin_endpoint_de_sabana_queda_pendiente(tmp_path):
    resultado, pasos, _ = _correr(tmp_path, ServidorFalso(con_sabana=False))
    assert pasos["Sábana"].estado == "pendiente"
    assert "HU-48" in pasos["Sábana"].detalle
    assert not resultado.flujo_demo_completo()
    assert resultado.codigo_salida() == 2


def test_solo_lectura_no_escribe_nada(tmp_path):
    servidor = ServidorFalso(con_sabana=True)
    resultado, pasos, _ = _correr(tmp_path, servidor, registrar_parto=False, madre_folio=None)
    assert pasos["Parto con foto"].estado == "omitido"
    assert not [p for p in servidor.peticiones if p[0] == "POST" and not p[1].startswith(("/auth", "/panel"))]
    assert "30 animales" in pasos["Inventario"].detalle
    assert not resultado.flujo_demo_completo()


def test_sin_credenciales_de_asociacion_el_panel_queda_pendiente(tmp_path):
    credenciales = {**CREDENCIALES, "panel_email": "", "panel_password": ""}
    resultado, pasos, _ = _correr(tmp_path, ServidorFalso(con_sabana=True), credenciales)
    assert pasos["Panel de la Asociación"].estado == "pendiente"
    assert resultado.codigo_salida() == 2


def test_login_incorrecto_detiene_el_ensayo(tmp_path):
    credenciales = {**CREDENCIALES, "password": "otra"}
    resultado, pasos, _ = _correr(tmp_path, ServidorFalso(), credenciales)
    assert pasos["Login del productor"].estado == "falla"
    assert "401" in pasos["Login del productor"].detalle
    assert "Parto con foto" not in pasos
    assert resultado.codigo_salida() == 1


def test_madre_inexistente_falla_sin_registrar_parto(tmp_path):
    servidor = ServidorFalso()
    _, pasos, _ = _correr(tmp_path, servidor, madre_folio="X-999")
    assert pasos["Inventario"].estado == "falla"
    assert pasos["Parto con foto"].estado == "falla"
    assert servidor.parto_recibido is None


def test_rancho_sin_permiso_de_captura():
    with pytest.raises(ensayo_demo.ErrorPaso, match="permiso de captura"):
        ensayo_demo.elegir_rancho({"ranchos": [{"rancho_id": RANCHO, "nombre": "R",
                                                "puede_capturar": False}]}, None)


# ---------- Foto y cuerpo del parto ----------

def test_foto_debe_ser_jpeg_o_webp(tmp_path):
    png = tmp_path / "x.png"
    png.write_bytes(b"\x89PNG\r\n\x1a\n" + b"0" * 10)
    with pytest.raises(ensayo_demo.ErrorPaso, match="JPEG o WebP"):
        ensayo_demo.leer_foto(png)
    webp = tmp_path / "x.webp"
    webp.write_bytes(b"RIFF\x00\x00\x00\x00WEBPVP8 ")
    assert ensayo_demo.leer_foto(webp)[1] == "image/webp"


def test_foto_mayor_a_5_mb_se_rechaza(tmp_path):
    grande = tmp_path / "g.jpg"
    grande.write_bytes(b"\xff\xd8\xff" + b"0" * ensayo_demo.LIMITE_FOTO)
    with pytest.raises(ensayo_demo.ErrorPaso, match="5 MB"):
        ensayo_demo.leer_foto(grande)


def test_fecha_del_parto_en_hora_de_jalisco():
    # 23:30 del 30 nov en Jalisco ya es 1 dic en UTC: el parto debe quedar en noviembre (CA-N06.2).
    noche = datetime(2026, 11, 30, 23, 30, tzinfo=ensayo_demo.MEXICO)
    cuerpo = ensayo_demo.armar_parto(MADRE, JPEG, "image/jpeg", ahora=noche)
    assert cuerpo["fecha_parto"] == "2026-11-30"
    assert len(cuerpo["crias"]) == 1 and len(cuerpo["fotos"]) == 1


def test_el_cuerpo_cumple_el_esquema_real_de_la_api():
    from app.schemas.parto import PartoCrear
    noche = datetime(2026, 11, 30, 23, 30, tzinfo=ensayo_demo.MEXICO)
    PartoCrear.model_validate(ensayo_demo.armar_parto(MADRE, JPEG, "image/jpeg", ahora=noche))


# ---------- Reporte y CLI ----------

def test_reporte_no_incluye_contrasenas(tmp_path):
    resultado, _, _ = _correr(tmp_path, ServidorFalso(con_sabana=True))
    reporte = resultado.reporte_md()
    assert "| 5 | Parto con foto | ok |" in reporte
    assert "CA-N05.1):** sí" in reporte
    for secreto in ("Secreto-Productor-1", "Secreto-Tecnico-1"):
        assert secreto not in reporte


def test_registrar_parto_exige_madre_y_foto():
    with pytest.raises(SystemExit):
        ensayo_demo._argumentos(["--url", BASE, "--registrar-parto"])
