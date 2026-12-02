# HU-55 · Pruebas automatizadas de reglas de negocio

Demuestra **CA-N03.3** (cada regla RN-03 a RN-06 y RN-09 tiene al menos una prueba en verde) y **CA-N06.2** (un parto a las 23:30 del último día del mes, hora de Jalisco, se evalúa con `America/Mexico_City` y no con UTC).

La matriz vive en `api/tests/test_hu55_reglas_negocio.py` (`MATRIZ`). Si alguien renombra o borra una de las pruebas listadas, `test_cada_regla_tiene_pruebas_que_existen` falla y lo avisa.

## Matriz regla → pruebas

| Regla | Dónde se hace cumplir | Pruebas |
|---|---|---|
| **RN-03** · parto solo en el mes en curso | Trigger `fn_validar_alta_parto` (OV002) y esquema `PartoCrear` (fecha futura) | `test_hu24_partos::test_parto_de_mes_cerrado_da_409` · `test_hu29_alta_extemporanea::test_el_productor_sigue_sin_poder_registrar_mes_cerrado` · `test_hu41_sync::test_parto_de_mes_cerrado_fuera_de_gracia_se_rechaza_con_ov002` · `test_hu55…::test_23_30_del_ultimo_dia_del_mes_sigue_siendo_ese_mes` · `test_hu55…::test_el_trigger_usa_la_zona_del_rancho_y_no_utc` |
| **RN-04** · parto guardado bloqueado para Productor y Encargado | Sin rutas PUT/DELETE; OV001 en la ficha de la cría | `test_hu24_partos::test_parto_guardado_no_se_edita_ni_se_borra` · `test_hu28_correcciones::test_el_productor_sigue_sin_poder_editar_el_parto` · `test_hu17_animales::test_nacimiento_bloqueado_de_cria_da_403_con_mensaje` |
| **RN-05** · solo la Asociación corrige o da altas fuera de ventana, con foto y motivo | `fn_es_autoridad`, esquemas de corrección y alta extemporánea | `test_hu28_correcciones::test_productor_y_encargado_reciben_403` · `…::test_sin_foto_se_rechaza` · `…::test_sin_motivo_o_motivo_corto_se_rechaza` · `test_hu29_alta_extemporanea::test_tecnico_da_de_alta_parto_de_mes_cerrado` · `…::test_productor_recibe_403` |
| **RN-06** · una corrección nunca sobrescribe el original | `correccion.datos_antes/datos_despues`, `bitacora_auditoria`, anulación lógica | `test_hu28_correcciones::test_parto_de_3_crias_se_corrige_a_2_y_la_tercera_queda_anulada` · `test_hu31_bitacora::test_returns_original_final_reason_actor_and_photo_without_modifying_snapshots` |
| **RN-09** · fecha probable de parto = monta + 150 (148–152) | Trigger de `evento_reproductivo` (`fpp_desde`, `fpp_hasta`) | `test_hu37_reproduccion::test_ia_calcula_ventana_148_a_152` · `…::test_monta_en_grupo_varias_hembras` |

## CA-N06.2 · 23:30 del último día del mes

- **API (sin BD, corre en CI):** con el reloj congelado en el 30 nov 2026 a las 23:30 de Jalisco (en UTC ya es 1 dic), `hoy_jalisco()` da 30 nov; un parto del 30 se acepta y uno del 1 dic se rechaza por fecha futura.
- **Trigger de la BD:** el reloj de Postgres no se puede congelar, así que se prueba que RN-03 usa la zona del rancho. Dos ranchos en UTC+14 y UTC−12 (26 h de diferencia: sus fechas siempre son distintas) dan resultados opuestos para la misma fecha. Sin fila de parámetros, la zona es `America/Mexico_City`.

## Cómo demostrarlo

Desde `api/`, con el `.env` de la rama dev:

```bash
set -a && . ./.env && set +a
python -m pytest tests/test_hu55_reglas_negocio.py -v                 # matriz + CA-N06.2
python -m pytest tests/test_hu55_reglas_negocio.py \
  $(python -c "from tests.test_hu55_reglas_negocio import MATRIZ; print(' '.join(sorted({'tests/'+r.replace('::','.py::',1) for v in MATRIZ.values() for r in v})))") -v
```

Resultado del 01/12/2026 contra la rama dev: **24 aprobadas, 0 omitidas** (todas las pruebas de la matriz y las de HU-55).
