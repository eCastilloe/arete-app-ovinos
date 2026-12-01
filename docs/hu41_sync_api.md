# HU-41 · API de sincronización idempotente (push/pull)

Implementa RF-14 y RN-11: lo que la app captura sin señal llega al servidor **sin
duplicarse**. Esta historia agrega solo el API; la cola offline, Room y WorkManager
son de la HU-42 (Android). No hay migración: `operacion_sync`, `dispositivo` y
`seq_sync` ya existen en el esquema inicial.

La ruta sigue el backlog (`POST /sync/push` y `GET /sync/pull`), no el `POST /sync`
único del SRS.

## Endpoints

Ambos requieren `Authorization: Bearer <access_token>`.

| Ruta | Qué hace |
|---|---|
| `POST /sync/push` | Sube un lote de 1 a 100 operaciones. Responde **200** con el estado de cada una, aunque haya rechazos. |
| `GET /sync/pull?rancho_id=…&desde=N&dispositivo_id=…` | Baja las filas del rancho con `seq_sync > N`, en páginas de 500. |

### POST /sync/push

Cada operación se procesa **en el orden del lote**:

1. **Acceso.** Si el usuario no tiene acceso al rancho de la operación → `rechazada`,
   `SIN_ACCESO`, `"No encontrado"`. No se guarda nada ni se revela si el rancho existe.
2. **Idempotencia (CA-14.3).** Si el `op_id` ya se procesó, se devuelve el resultado
   guardado con `repetida: true` y no se vuelve a aplicar nada.
3. **Entidades aún no soportadas** (`baja`, `evento_reproductivo`, cuyas APIs HU-21 y
   HU-37 no están en `main`) → `rechazada`, `ENTIDAD_NO_SOPORTADA`. **No se guarda**:
   la app puede reintentar con el mismo `op_id` cuando existan.
4. **Aplicar** dentro de un *savepoint* con los mismos handlers que la API en línea
   (permisos, reglas de negocio y triggers OVxxx idénticos). Si falla, solo se deshace
   esa operación; las demás del lote siguen.
5. **Guardar** el resultado en `operacion_sync` (`aplicada`, `rechazada` o `conflicto`),
   salvo `ERROR_BD`, que es pasajero y no se guarda. Si otra petición con el mismo `op_id`
   lo guardó primero (reintento que llegó mientras la primera seguía corriendo), se
   responde lo que ella guardó con `repetida: true`.

El dispositivo se registra solo en su primer push. Si `dispositivo_id` ya pertenece a
otro usuario o está revocado, todo el lote responde **403** `"Este dispositivo no está
autorizado para sincronizar"`.

| Entidad | `crear` | `actualizar` | `eliminar` |
|---|---|---|---|
| `animal` | Alta (`puede_editar`), mismo cuerpo que `POST /ranchos/{id}/animales` | Edición con `version_base` (`puede_editar`), mismo cuerpo que `PATCH /animales/{id}` | `OPERACION_NO_PERMITIDA` |
| `parto` | Parto + crías + fotos en **una** operación (`puede_capturar`), mismo cuerpo que `POST /ranchos/{id}/partos` | `OV001` | `OV001` |
| `pesaje` | Mismo cuerpo que `POST /ranchos/{id}/pesajes` | `OPERACION_NO_PERMITIDA` | `OPERACION_NO_PERMITIDA` |
| `destete` | Mismo cuerpo que `POST /ranchos/{id}/destetes` | `OPERACION_NO_PERMITIDA` | `OPERACION_NO_PERMITIDA` |
| `baja`, `evento_reproductivo` | `ENTIDAD_NO_SOPORTADA` (no se guarda) | ídem | ídem |

En `crear`, el `id` del registro es **siempre** `entidad_id` (si el payload trae otro
`id`, se ignora). Si ese registro ya existe en el rancho (por ejemplo, se subió en
línea), la operación se marca `aplicada` con su versión actual, sin duplicar.

Ejemplo: un pesaje y un parto gemelar (1 cría viva, 1 muerta) con su foto.

```json
{
  "dispositivo_id": "6f1c2a9e-4b7d-4c1e-9a55-2d0b7e3f1a10",
  "modelo": "Moto G24",
  "version_app": "0.3.0",
  "operaciones": [
    {
      "op_id": "1b9f0d2c-7a41-4f7e-8d2a-0c5e6f7a8b91",
      "rancho_id": "a3d5e7f9-1b2c-4d3e-8f4a-5b6c7d8e9f01",
      "entidad": "pesaje",
      "entidad_id": "c0ffee00-1111-4222-8333-444455556666",
      "tipo": "crear",
      "capturado_en": "2026-11-28T07:42:10-06:00",
      "payload": {
        "animal_id": "d1e2f3a4-b5c6-4d7e-8f90-a1b2c3d4e5f6",
        "fecha": "2026-11-28",
        "tipo": "d120",
        "peso_kg": 28.5
      }
    },
    {
      "op_id": "2c8e1f3d-6b52-4e8f-9c3b-1d6f7a8b9c02",
      "rancho_id": "a3d5e7f9-1b2c-4d3e-8f4a-5b6c7d8e9f01",
      "entidad": "parto",
      "entidad_id": "e7a1b2c3-d4e5-4f60-8a7b-9c0d1e2f3a4b",
      "tipo": "crear",
      "capturado_en": "2026-11-28T06:15:00-06:00",
      "payload": {
        "madre_id": "f0e1d2c3-b4a5-4968-8776-655443322110",
        "fecha_parto": "2026-11-28",
        "metodo_concepcion": "MN",
        "asistido": false,
        "crias": [
          {"id": "0a1b2c3d-4e5f-4061-8728-394a5b6c7d8e", "sexo": "H",
           "nacio_vivo": true, "peso_nacimiento_kg": 3.4},
          {"sexo": "M", "nacio_vivo": false, "peso_nacimiento_kg": 2.1}
        ],
        "fotos": [
          {"id": "9e8d7c6b-5a49-4382-a716-05f4e3d2c1b0",
           "sha256": "3a7bd3e2360a3d29eea436fcfb7e44c735d117c42d1c1835420b6b9942dd4f1b",
           "mime": "image/jpeg", "tamano_bytes": 245000,
           "tomada_en": "2026-11-28T06:12:31-06:00"}
        ]
      }
    }
  ]
}
```

Respuesta (200):

```json
{
  "resultados": [
    {"op_id": "1b9f0d2c-7a41-4f7e-8d2a-0c5e6f7a8b91", "entidad": "pesaje",
     "entidad_id": "c0ffee00-1111-4222-8333-444455556666", "estado": "aplicada",
     "codigo": null, "detalle": null, "version": 1, "repetida": false},
    {"op_id": "2c8e1f3d-6b52-4e8f-9c3b-1d6f7a8b9c02", "entidad": "parto",
     "entidad_id": "e7a1b2c3-d4e5-4f60-8a7b-9c0d1e2f3a4b", "estado": "aplicada",
     "codigo": null, "detalle": null, "version": 1, "repetida": false}
  ]
}
```

Si el mismo lote se reenvía, la respuesta es igual pero con `"repetida": true`.
Los bytes de la foto se suben después con el `id` de la foto (HU-05).

### GET /sync/pull

- `rancho_id` (obligatorio), `desde` (≥ 0, por defecto 0), `dispositivo_id` (opcional:
  si es del usuario, se guarda `ultimo_seq_recibido`).
- Tablas: `parametros_rancho`, `corral`, `animal`, `evento_reproductivo`, `parto`,
  `parto_cria`, `foto_evidencia`, `pesaje`, `destete`, `baja`. Todas aparecen como
  llave aunque vayan vacías.
- Incluye las **eliminadas lógicas** (`eliminado_en` no nulo) para que la app también
  las quite.
- Filas ordenadas por `seq_sync`; cada fila trae todas sus columnas, incluidas
  `id`, `version` y `seq_sync`.
- Rancho ajeno o inexistente → **404**.

```json
{
  "rancho_id": "a3d5e7f9-1b2c-4d3e-8f4a-5b6c7d8e9f01",
  "desde": 18200,
  "hasta": 18342,
  "hay_mas": false,
  "tablas": {
    "parametros_rancho": [],
    "corral": [],
    "animal": [
      {"id": "0a1b2c3d-4e5f-4061-8728-394a5b6c7d8e", "rancho_id": "a3d5e7f9-…",
       "folio": "H-104-261128-1", "sexo": "H", "categoria": "cria_lactante",
       "situacion": "activo", "version": 1, "seq_sync": 18340, "eliminado_en": null, "…": "…"}
    ],
    "evento_reproductivo": [],
    "parto": [{"id": "e7a1b2c3-…", "version": 1, "seq_sync": 18338, "…": "…"}],
    "parto_cria": [{"…": "…"}, {"…": "…"}],
    "foto_evidencia": [{"id": "9e8d7c6b-…", "estado_subida": "pendiente", "…": "…"}],
    "pesaje": [{"id": "c0ffee00-…", "peso_kg": 28.5, "seq_sync": 18342, "…": "…"}],
    "destete": [],
    "baja": []
  }
}
```

## Estados y códigos

| `estado` | Significado | Qué hace la app |
|---|---|---|
| `aplicada` | Quedó guardada (o ya existía). `version` es la del servidor. | Marcarla como sincronizada. |
| `rechazada` | No se aplicó; `codigo` y `detalle` dicen por qué. | Mostrar `detalle` al productor; conservar los datos. |
| `conflicto` | Edición sobre una versión vieja. `version` es la actual del servidor. | Hacer pull y mostrar ambas versiones al productor. |

| `codigo` | Cuándo | ¿Se guarda en `operacion_sync`? |
|---|---|---|
| `SIN_ACCESO` | Rancho ajeno o inexistente (`detalle: "No encontrado"`) | No |
| `ENTIDAD_NO_SOPORTADA` | `baja` o `evento_reproductivo` (aún sin API) | No: reintentar después con el mismo `op_id` |
| `SIN_PERMISO` | Falta `puede_capturar` o `puede_editar` | Sí |
| `NO_ENCONTRADO` | El animal (a pesar, destetar o editar) no existe en ese rancho | Sí |
| `REGLA_NEGOCIO` | Regla del API (p. ej. pesaje de hito repetido, cría ya destetada) | Sí |
| `DATOS_INVALIDOS` | Payload inválido (peso fuera de rango, fecha futura…) o restricción de la BD | Sí |
| `DUPLICADO` | Valor único repetido (folio, chip SINIIGA…) | Sí |
| `CONFLICTO_VERSION` | `animal/actualizar` con `version_base` vieja (estado `conflicto`) | Sí |
| `OPERACION_NO_PERMITIDA` | `eliminar` (*"No se borran registros; usa Dar de baja"*) o editar un pesaje/destete | Sí |
| `OV001` | Editar o borrar un parto: está bloqueado | Sí |
| `OV002` | Parto de un mes cerrado fuera de la gracia (CA-14.4) | Sí |
| `OV003`–`OV010` | Otras reglas de los triggers (crías, foto, madre…) | Sí |
| `ERROR_BD` | Falla pasajera de la BD (deadlock, tiempo de espera de un candado…) | No: reintentar con el mismo `op_id` |

Un `op_id` guardado como `rechazada` o `conflicto` **no** se vuelve a aplicar: el
reintento devuelve el mismo resultado. Para corregir hay que generar una operación nueva.

## Reglas para la app (HU-42)

- **`op_id` estable**: se genera una vez al capturar y es el mismo en todos los reintentos.
- **`entidad_id` lo genera el celular** y es el `id` definitivo del registro.
- **`dispositivo_id` obligatorio**: un uuid por instalación, ligado al usuario que inició sesión.
- **`capturado_en` en ISO 8601 con zona** (`2026-11-28T06:15:00-06:00`); sin zona → 422.
  En el parto es la hora que usa el trigger para decidir la ventana del mes (OV002).
- **Máximo 100 operaciones por lote**, en orden de captura (el animal antes que su pesaje).
- **`actualizar` exige `version_base`** (la versión que la app leyó).
- **Pull con traslape**: `desde = último_seq − 200` para no perder filas cuyo `seq_sync`
  se asignó antes pero se confirmó después. Upsert por `id`, aceptando solo versiones
  mayores. Si `hay_mas` es true, pedir otra vez con `desde = hasta`.
- **`ENTIDAD_NO_SOPORTADA` y `ERROR_BD` se pueden reintentar** con el mismo `op_id`.
- Un error de validación del lote completo (lote vacío, más de 100, entidad desconocida,
  fecha sin zona) responde **422** y no se aplica ninguna operación.

## Supuestos

- **D-04 · Partos fuera de ventana.** Un parto de un mes cerrado que llega fuera de la
  gracia (`horas_gracia_sync`) se rechaza con `OV002`. La app **conserva los datos y la
  foto** y ofrece *"Solicitar alta a la Asociación"* (HU-29).
- **D-05 · Conflictos de edición.** Control optimista por `version` en lugar de
  "gana la última", igual que el `PATCH /animales/{id}` de HU-17. El servidor conserva
  su versión y la app muestra ambas al productor.

## Verificación

Desde `api/`:

```sh
python -m pytest tests/test_hu41_sync.py -q   # sin BD: 8 pruebas de esquema y rutas
set -a; source .env; set +a                     # rama dev de Neon, nunca producción
python -m pytest tests/test_hu41_sync.py -q   # 26 pruebas, 18 contra la BD
```

Las pruebas con BD cubren: reenvío sin duplicar (CA-14.3), reenvío simultáneo con
dos conexiones, `ERROR_BD` sin guardar y reintentable, parto agregado con crías y
foto, dos partos en el mismo lote, OV002 fuera de la gracia (CA-14.4), lote mixto,
conflicto de versión, OV001, entidad no soportada, aislamiento entre ranchos, permisos
del encargado, dispositivo ajeno, pull con eliminadas lógicas, pull paginado de 500 e
incremental.
