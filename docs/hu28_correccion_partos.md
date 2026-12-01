# HU-28 · Corrección auditada de partos (API)

Implementa RF-07 (b), RN-05 y RN-06: la Asociación/Técnico corrige un parto bloqueado
con motivo y foto de evidencia, sin sobrescribir el original. Esta historia agrega la
API; las pantallas del panel son de HU-30 y la consulta del historial es HU-31.

## Flujo en dos pasos

| Paso | Ruta | Qué hace |
|---|---|---|
| 1 | `POST /partos/{parto_id}/correcciones` | Crea la corrección `solicitada` con motivo, cambios propuestos y metadatos de la(s) foto(s). La BD congela `datos_antes`. |
| 2 | `POST /fotos/firma` + `POST /fotos/{id}/confirmar` | (HU-05, `entidad = "correccion"`) el panel sube los bytes; se verifica el SHA-256. |
| 3 | `POST /correcciones/{id}/aplicar` | En **una transacción**: `aprobada` → `fn_iniciar_correccion` → cambios → `fn_finalizar_correccion`. |
| — | `POST /correcciones/{id}/rechazar` | Cierra la corrección con comentario; el parto no cambia. |
| — | `GET /correcciones/{id}` | Estado, `datos_antes`, `datos_propuestos`, `datos_despues` y fotos. |

Son dos pasos porque se modifica un registro bloqueado: solo se aplica si **todas** las
fotos de la corrección están `subida` (en HU-29 el parto es nuevo y la foto puede quedar
pendiente).

## Cuerpo de la solicitud

```json
{
  "motivo": "Error de dedo: eran dos crías, no tres",
  "fecha_parto": "2026-11-20",
  "madre_id": "…",
  "crias": [
    {"orden": 1, "sexo": "H", "nacio_vivo": true, "peso_nacimiento_kg": 3.4},
    {"orden": 2, "sexo": "M", "nacio_vivo": true, "peso_nacimiento_kg": 3.8}
  ],
  "fotos": [{"id": "…", "sha256": "…", "mime": "image/jpeg", "tamano_bytes": 245000}]
}
```

- `fecha_parto`, `madre_id` y `crias` son opcionales; lo que no viene se queda igual.
  Al menos uno debe cambiar algo (si no, 422).
- `crias` es la lista **completa** como debe quedar (1 a 5). Con `orden` se corrige una
  cría existente; sin `orden` se agrega una nueva. Las que no aparecen quedan **anuladas**
  (`eliminado_en` en `parto_cria` y en su ficha), nunca borradas (CA-07.1).
- Cría registrada viva que nació muerta: su ficha se anula. Cría registrada muerta que
  nació viva: se le crea ficha.
- Motivo ≥ 10 caracteres y al menos una foto son obligatorios (CA-07.2).

## Reglas y errores

| Situación | Respuesta |
|---|---|
| Productor, Encargado o Veterinario | 403 (CA-07.4) |
| Parto o corrección de otro rancho / inexistente | 404 |
| Sin motivo, sin foto, sin cambios, cría inexistente, madre inválida, < 120 días entre partos | 422 |
| Ya hay una corrección abierta para ese parto | 409 `CORRECCION_EN_CURSO` (trae `correccion_id`) |
| Aplicar con fotos sin subir | 409 `FOTO_PENDIENTE` |
| Aplicar o rechazar una corrección ya cerrada | 409 `CORRECCION_CERRADA` |
| El parto cambió desde la solicitud | 409 `PARTO_CAMBIO` |
| Parto anulado | 409 `PARTO_ANULADO` |

El parto queda con `estado = "corregido"`; la corrección `aplicada` es inmutable (OV007) y
la bitácora (HU-31, `GET /partos/{id}/bitacora`) muestra el antes y el después.
Si cambia la madre, el parto se desliga del empadre de la hembra anterior.

**Fuera de alcance:** no se recalcula el estado reproductivo de la madre ni los eventos
reproductivos al corregir; la ficha nueva de una cría agregada nace como `cria_lactante`.

## Verificación

Desde `api/`:

```sh
python -m pytest tests/test_hu28_correcciones.py -q
python -m pytest -q
```

11 pruebas corren sin BD (esquema, reglas de crías y OpenAPI). Las 7 marcadas `@bd`
necesitan la rama **dev** de Neon (crean registros; nunca contra producción). En ellas la
foto se marca `subida` directo en la BD; la subida real a Supabase se prueba con HU-05.
