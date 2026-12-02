"""HU-45 · Datos semilla: lectura y plan de carga de la Sábana (no usan la BD)."""
from datetime import date, datetime

import pytest
from openpyxl import Workbook

from scripts.semilla_sabana import inferir_categoria, leer_sabana, planear

HOY = date(2026, 11, 19)
ENCABEZADOS = ["Folio", "ADN", "Chip SINIIGA", "Fecha nacimiento", "Fecha destete", "Edad meses", "Edad días",
               "Peso nacimiento", "Peso 120 días", "Peso 150 días", "Peso evaluación", "Circ. testicular",
               "Peso destete", "Tipo destete/parto", "Padre", "Folio padre", "Madre", "Folio madre", "Raza",
               "Tipo de parto", "Concepción", "Color", "Sexo", "Fecha de corte"]
LETRAS = "ABCDEFGHIJKLMNOPQRSTUVWX"


def fila(**c):
    """c: columnas por letra, p. ej. A='OV-1', W='Hembra'."""
    return [c.get(letra) for letra in LETRAS]


@pytest.fixture()
def sabana(tmp_path):
    corte = datetime(2026, 11, 18, 19, 0)
    filas = [
        fila(A="OV-001", C="4841234567", D=datetime(2022, 3, 1), S="Dorper", W="Hembra", X=corte),
        fila(A="SEM-01", D=datetime(2021, 5, 10), K=90, L=34, S="Dorper", W="Macho", X=corte),
        fila(A="OV-101", D=datetime(2026, 6, 1), E=datetime(2026, 8, 15), H=4.2, I=28.5, M=22.0,
             P="SEM-01", R="OV-001", U="MN", W="Hembra", X=corte),
        fila(A="OV-102", D=datetime(2026, 6, 1), E=datetime(2026, 8, 15), H=4.5, M=23.0,
             P="SEM-01", R="OV-001", W="Macho", X=corte),
        fila(A="OV-103", D=datetime(2026, 7, 15), R="OV-001", W="Hembra"),              # parto a 44 días del anterior
        fila(A="OV-201", D=datetime(2026, 10, 20), H=3.9, Q="Borrega comprada", R="EXT-77", W="Hembra"),
        fila(A="X-1", W="Cabra"),                                                        # sexo inválido
        fila(A="ov-001", W="Hembra"),                                                    # folio repetido
        fila(A="OV-301", C="123", D=datetime(2025, 1, 1), I=0, W="Hembra"),              # chip y peso inválidos
        fila(A="OV-302", D=datetime(2025, 2, 1), L=30, W="Hembra"),                      # circunferencia en hembra
        fila(A="OV-401", R="OV-401", W="Hembra"),                                        # su propia madre
        fila(A="OV-402", D=datetime(2026, 5, 1), E=datetime(2026, 7, 20), W="Macho"),    # destete sin peso
        fila(A="OV-403", D="15/03/2025", I="28,5", W="H"),                               # texto en vez de fecha/número
        fila(),                                                                          # fila vacía
        fila(B="ADN-sin-folio", W="Hembra"),                                             # sin folio
    ]
    wb = Workbook()
    ws = wb.active
    ws.append(["SABANA OCT 2026 DORPER"])
    ws.append([])
    ws.append(ENCABEZADOS)
    for f in filas:
        ws.append(f)
    ruta = tmp_path / "sabana.xlsx"
    wb.save(ruta)
    return str(ruta)


def codigos(avisos):
    return [a.codigo for a in avisos]


def test_lee_encabezado_aunque_haya_titulo_y_omite_filas_malas(sabana):
    registros, avisos = leer_sabana(sabana)
    folios = [r.folio for r in registros]
    assert folios[:3] == ["OV-001", "SEM-01", "OV-101"]
    assert "X-1" not in folios and folios.count("OV-001") == 1
    assert {"sexo_invalido", "folio_repetido", "sin_folio", "siniiga_invalido",
            "peso_fuera_de_rango"} <= set(codigos(avisos))


def test_acepta_fechas_y_numeros_escritos_como_texto(sabana):
    r = {x.folio: x for x in leer_sabana(sabana)[0]}["OV-403"]
    assert r.fecha_nacimiento == date(2025, 3, 15) and float(r.peso_120) == 28.5 and r.sexo == "H"


def test_plan_crea_un_parto_gemelar_y_respeta_el_intervalo_minimo(sabana):
    registros, _ = leer_sabana(sabana)
    plan = planear(registros, HOY)
    assert [(p.madre_folio, p.fecha, p.crias) for p in plan.partos] == [
        ("OV-001", date(2026, 6, 1), ["OV-101", "OV-102"])]
    assert "intervalo_entre_partos" in codigos(plan.avisos)  # OV-103 queda sin parto
    assert "peso_nac_sin_parto" in codigos(plan.avisos)       # OV-201 tiene peso pero no parto


def test_progenitores_externos_y_casos_raros(sabana):
    plan = planear(leer_sabana(sabana)[0], HOY)
    assert plan.externos == {"EXT-77": ("H", "Borrega comprada")}
    por = {a.r.folio: a for a in plan.animales}
    assert por["OV-201"].madre_folio == "EXT-77" and por["OV-101"].padre_folio == "SEM-01"
    assert por["OV-401"].madre_folio is None  # no puede ser su propia madre
    assert {"progenitor_es_el_mismo", "circ_en_hembra", "destete_incompleto"} <= set(codigos(plan.avisos))


def test_categorias_inferidas(sabana):
    por = {a.r.folio: a for a in planear(leer_sabana(sabana)[0], HOY).animales}
    assert (por["OV-001"].categoria, por["OV-001"].estado_reproductivo) == ("vientre", "vacia")
    assert por["SEM-01"].categoria == "semental" and por["SEM-01"].estado_reproductivo is None
    assert por["OV-101"].categoria == "cordera_recria"
    assert por["OV-102"].categoria == "cordero_engorda"
    assert por["OV-201"].categoria == "cria_lactante"


def test_pesajes_y_destetes_con_fechas_derivadas(sabana):
    plan = planear(leer_sabana(sabana)[0], HOY)
    assert plan.fecha_corte == date(2026, 11, 18)  # columna X
    pes = {(p.folio, p.tipo): p for p in plan.pesajes}
    assert pes[("OV-101", "d120")].fecha == date(2026, 9, 29) and float(pes[("OV-101", "d120")].peso) == 28.5
    ev = pes[("SEM-01", "evaluacion")]
    assert float(ev.peso) == 90 and float(ev.circ) == 34 and ev.fecha == plan.fecha_corte
    assert ("OV-301", "d120") not in pes  # peso 0 descartado
    assert {(d.folio, d.destino) for d in plan.destetes} == {("OV-101", "recria_reemplazo"), ("OV-102", "engorda")}


def test_inferir_categoria_en_los_limites():
    nac = lambda dias: date.fromordinal(HOY.toordinal() - dias)
    assert inferir_categoria("H", nac(89), False, HOY) == "cria_lactante"
    assert inferir_categoria("H", nac(90), False, HOY) == "cordera_recria"
    assert inferir_categoria("M", nac(60), True, HOY) == "cordero_engorda"
    assert inferir_categoria("M", nac(270), True, HOY) == "semental"
    assert inferir_categoria("H", None, False, HOY) == "vientre"


def test_sin_encabezado_pide_la_fila(tmp_path):
    wb = Workbook()
    wb.active.append(["algo", "otra cosa"])
    ruta = tmp_path / "raro.xlsx"
    wb.save(ruta)
    with pytest.raises(SystemExit):
        leer_sabana(str(ruta))
