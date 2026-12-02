# Datos semilla desde la Sábana — Arete (HU-45)

**Script:** `api/scripts/semilla_sabana.py` · **Pruebas:** `api/tests/test_hu45_semilla.py` (sin BD) y `test_hu45_semilla_bd.py` (con BD)

Carga un rancho de prueba a partir de `SABANA OCT 2026 DORPER.xlsx` para probar y demostrar con datos realistas: animales, partos, pesajes y destetes.

## Cómo correrlo

Desde `api/`, con el `.env` de la **rama dev de Neon** (nunca producción):

```bash
pip install -r requirements-dev.txt                       # incluye openpyxl
python -m scripts.semilla_sabana "SABANA OCT 2026 DORPER.xlsx" --solo-validar   # lee y muestra el plan; no toca la BD
python -m scripts.semilla_sabana "SABANA OCT 2026 DORPER.xlsx"                  # carga (pide confirmar el destino)
```

Opciones útiles: `--hoja`, `--fila-encabezado N` (si no encuentra la fila que empieza con «Folio»), `--rancho`, `--asociacion`, `--fecha-corte AAAA-MM-DD`, `--si` (no pedir confirmación).
La contraseña de las cuentas demo nuevas se toma de `ARETE_SEMILLA_PASSWORD` o se pide por teclado; nunca va en el repo.

Crea (si no existen) una asociación demo, un **técnico** (`tecnico.demo@arete.invalid`), un **productor** (`productor.demo@arete.invalid`) y el rancho. Al terminar imprime contadores, los avisos de datos que no pudo usar y cualquier fallo. Sale con código 1 si hubo fallos.

## Se puede reejecutar sin duplicar

El **folio** es la llave natural: antes de cada inserción se revisa si ya existe (animal por folio, pesaje por animal y tipo, destete por cría, parto por sus crías). La segunda corrida reporta «ya existían» y no crea nada.

## Cómo entran los partos sin saltarse el candado

Los partos de la Sábana son históricos y la BD rechaza altas de meses cerrados (RN-03, `OV002`) y exige foto (`OV004`). En lugar de desactivar triggers, cada parto entra por el camino oficial de la Asociación (docs/03 §6): una corrección de tipo **alta extemporánea**, aprobada por el técnico demo, con una foto de evidencia **de relleno** (solo metadatos: no existe archivo en el bucket; la ruta empieza con `semilla/`). Así corren todos los triggers y la bitácora de auditoría registra la carga. Esas filas de `foto_evidencia` quedan como «pendiente» de subir: es normal en la rama dev.

## Qué columnas se mapean y cuáles no

| Col | Campo de la Sábana | ¿Se usa? | Destino / regla |
|---|---|---|---|
| A | Folio | Sí | `animal.folio` (llave natural). Sin folio o repetido → se omite la fila y se avisa |
| B | ADN | Sí | `animal.adn` |
| C | Chip SINIIGA | Sí | `animal.siniiga` si cumple `484` + 7 a 12 dígitos; si no, se ignora y se avisa |
| D | Fecha nacimiento | Sí | `animal.fecha_nacimiento` (acepta fecha de Excel o texto `dd/mm/aaaa`) |
| E | Fecha destete | Sí | `destete.fecha` y fecha del pesaje de destete. Necesita también la columna M |
| F | Edad meses | **No** | Se calcula en `v_sabana` |
| G | Edad días | **No** | Se calcula en `v_sabana` |
| H | Peso nacimiento | Sí | `parto_cria.peso_nacimiento_kg`, solo si la cría tiene parto (0 < peso < 15) |
| I | Peso 120 días | Sí | Pesaje `d120`, fechado al nacimiento + 120 días |
| J | Peso 150 días | Sí | Pesaje `d150`, fechado al nacimiento + 150 días |
| K | Peso evaluación | Sí | Pesaje `evaluacion`, fechado en la fecha de corte |
| L | Circ. testicular | Sí | En el pesaje `evaluacion`, solo machos y solo si hay peso en K |
| M | Peso destete | Sí | Pesaje `destete` (junto con E) |
| N | Tipo destete/parto | **No** | Su significado sigue por validar (D-06). `v_sabana` lo calcula como nacidas/destetadas |
| O | Padre (nombre) | Parcial | Solo como nombre de un padre que no está en la hoja |
| P | Folio padre | Sí | `animal.padre_id`. Si el folio no está en la hoja se crea una **referencia externa** |
| Q | Madre (nombre) | Parcial | Igual que O |
| R | Folio madre | Sí | `animal.madre_id` y agrupación de partos |
| S | Raza | Sí | `animal.raza_id` si está en el catálogo; si no, queda vacía y se avisa |
| T | Tipo de parto | **No** | Se recalcula del número de crías del parto (simple, gemelar…) |
| U | Concepción | Sí | `animal.metodo_concepcion` si es MN, IA o TE |
| V | Color | Sí | `animal.color` |
| W | Sexo | Sí | `Hembra/Macho` o `H/M`; cualquier otro valor → se omite el animal |
| X | Fecha de corte | Parcial | Solo se usa como fecha del pesaje de evaluación; no se guarda |

Progenitor con nombre pero sin folio: no se puede ligar y se avisa. Progenitor que no nació antes que la cría, con sexo equivocado o que es el mismo animal: no se liga y se avisa.

## Reglas que el script infiere (la Sábana no las trae)

Todas son **supuestos a validar** con el Dr. Uriel y el MVZ Álvaro; viven como constantes al inicio del script.

- **Categoría:** sin fecha de nacimiento → vientre/semental según el sexo. Con fecha: cría lactante si tiene menos de 90 días y no tiene destete; de ahí a 270 días (Edad1Emp del Excel del Mtro. Meléndez) cordera de recría o cordero de engorda; después, vientre o semental.
- **Estado reproductivo:** los vientres arrancan «vacía». Las madres con parto quedan en «lactancia» por el trigger, y al final pasan a «vacía» (Mantenimiento) si ya no tienen crías lactantes.
- **Destino del destete:** la Sábana no lo trae; se asume `recria_reemplazo` para hembras y `engorda` para machos.
- **Partos:** una cría pertenece a un parto si su madre está en la hoja y tiene fecha de nacimiento; las crías de la misma madre y fecha forman un parto (máximo 5). Si dos fechas de la misma madre están a menos de 120 días, la segunda no genera parto (regla `OV006`) y se avisa.
- **Fechas de pesaje:** la Sábana solo trae kilos, no fechas. Si la fecha calculada cae en el futuro o falta el nacimiento, ese pesaje se omite y se avisa.
- **Pesos:** se ignoran los valores ≤ 0 o > 200 kg (mismo criterio que la API, CA-08.3).

## Pendiente

- El script se escribió y probó con una hoja sintética construida desde el formato A–X del SRS (§3.4.1); **falta correrlo con el archivo real** y ajustar los avisos que aparezcan.
- Validar con el equipo los supuestos de arriba y la columna N (D-06).
