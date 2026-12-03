# HU-56 · Pulido de UX para campo — auditoría

Auditoría estática del código de la app (sin compilar ni medir en dispositivo).

## Botones ≥56 dp (CA-N04.1)
- `AreteButton` y `AreteSecondaryButton` usan `MinTouchHeight = 56.dp`.
- Se revisaron todos los `Button`, `OutlinedButton`, `TextButton`, `clickable`, casillas y radios de `ui/`: todos tienen `heightIn(min = 56.dp)` o `MinTouchHeight`, o están dentro de una fila de ese alto (casillas y radios van en filas `toggleable`/`selectable` de ≥56 dp).
- Sin cambios necesarios.

## Texto ≥16 sp (CA-N04.1)
- `ui/theme/Type.kt`: el estilo más chico (`bodySmall`, `labelMedium`, `labelSmall`) es de 16 sp. No hay `fontSize` sueltos fuera del tema.
- Sin cambios necesarios.

## Glosario ganadero
- "Padre" en el editor de animal → **"Semental"** (el glosario acordado dice "no padre"); el paso "Origen y padres" → "Origen, madre y semental".
- El resto de textos ya usa empadre, semental, destete, parto, cría, hembra/macho.

## Indicador de carga y reintento (CA-N05.3)
- Inventario, ficha, editor, genealogía, parto, equipo y Sábana muestran carga y botón "Reintentar" / "Intentar de nuevo".
- El cliente HTTP espera hasta 60 s (conexión y lectura), suficiente para que Render despierte.

## Pendiente de medir en dispositivo (no se puede desde el código)
- Arranque en frío: inventario usable en ≤3 s en gama baja (CA-N01.1). Medir en un Android de gama baja con la app recién abierta y datos en caché.
- Verificar visualmente que ningún texto se corte con la fuente del sistema al 130 %.
