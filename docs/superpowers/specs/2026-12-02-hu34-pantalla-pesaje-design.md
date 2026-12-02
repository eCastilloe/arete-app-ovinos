# HU-34 · Pantalla de registrar pesaje — diseño

**Fecha:** 2 dic 2026 · **Rama:** `feature/HU-34-pantalla-pesaje` (desde `origin/main`)
**Origen:** backlog HU-34 · RF-08, RF-15, RNF-04, CU-06 · wireframe 05 "Pesar"

## Para qué

El encargado pesa en la báscula a un animal que ya identificó (ficha abierta) y necesita
capturarlo rápido: **≤ 3 toques más el número** (CA-N04.2). La pantalla sugiere el tipo de
pesaje por la edad, advierte antes de guardar un hito fuera de edad y pide circunferencia
testicular solo en machos.

## Objetivos

- Botón **"Pesar"** en la ficha → pantalla de pesaje → guardar → regresa a la ficha recargada
  (último peso y GDP de HU-36 al día).
- Tipo sugerido por la edad (regla A, abajo), cambiable con un toque.
- CA-08.2: con "120 días" o "150 días" y edad fuera de ±10 días, advertencia
  **"Edad fuera de rango (±10 días)"** antes de enviar, con opción de guardar de todos modos.
- En machos, campo opcional "Circunferencia testicular (cm)".
- Guardado en línea primero y, sin señal, en la cola del celular (HU-42).

## Fuera de alcance

- Peso al destete y confirmar destete: HU-35 (`POST /destetes`). El tipo "destete" no se ofrece.
- Editar o borrar pesajes (la API no lo permite).
- Condición corporal (la API la acepta, pero no está en la HU ni en el wireframe).
- Modo demo: el botón no aparece (sin acciones simuladas, como en `RanchActions`).

## Lo que no puede pasar

- Que el aviso de edad salga **después** de guardar: la API guarda y luego responde la
  advertencia, así que la app la calcula antes de enviar.
- Que un reintento duplique el pesaje: el id se genera una vez por visita (SavedStateHandle) y es
  el mismo en línea y en la cola.

## Enfoques considerados

1. **Pantalla propia con su ViewModel y repositorio "en línea primero + cola"**, igual que la baja
   (HU-22) y el editor (HU-42). **Elegido:** sigue el wireframe 05 (pantalla aparte), se prueba
   por separado y reutiliza patrones que el equipo ya conoce.
2. Hoja inferior dentro de la ficha: un toque menos de navegación, pero hace crecer el ViewModel
   de la ficha y se aparta del wireframe.
3. Solo en línea, sin cola: más simple, pero en el corral muchas veces no hay señal.

## Decisiones

**Regla de sugerencia (A, elegida por Felipe):** con la edad a la fecha del pesaje,
- 110–130 días y sin pesaje "120 días" registrado → **120 días**;
- 140–160 días y sin pesaje "150 días" registrado → **150 días**;
- cualquier otro caso (incluida edad desconocida) → **Control**.
"Evaluación" nunca se sugiere, porque no tiene una edad definida.

**Toques:** ficha → "Pesar" (1) → el tipo ya viene elegido y el teclado numérico se abre en el
campo de kg → escribir el número → "Guardar 28.5 kg" (2). Con advertencia de edad, "Guardar de
todos modos" (3).

**Pantalla:**
- Cabecera rosa/azul con arete, sexo (texto + símbolo, CA-N04.3) y edad.
- Tipos en botones grandes (120 días, 150 días, Evaluación, Control), con "Sugerido por la edad"
  junto al sugerido.
- Los hitos ya registrados salen deshabilitados con "Ya registrado", cuando se conoce el
  historial. Sin historial (sin señal), los decide el servidor (409 → mensaje).
- Campo de kg grande, tipo báscula.
- Fecha precargada con hoy, editable (no futura ni anterior al nacimiento).
- Circunferencia (cm), solo en machos.
- Pesos anteriores con GDP (reusa la sección de HU-36).
- El botón principal dice "Guardar N kg".
- Botones ≥ 56 dp y texto ≥ 16 sp (CA-N04.1), como el resto de la app.

**Validación local (igual que la API):** peso > 0 y ≤ 200 kg con máximo 2 decimales;
circunferencia > 0 y < 60 cm con 1 decimal; fecha válida.

**Permiso:** "Pesar" requiere `puede_capturar`, no `puede_editar`. Se agrega `canCapture` a
`AnimalDetail` igual que en #61, para que el conflicto con ese PR sea trivial. El botón solo
aparece en animales activos, propios y no borrados.

**Guardado:**
- `POST /ranchos/{id}/pesajes` con el id generado en el celular.
- Si falla por falta de red (misma regla que `OfflineAnimalEditorRepository.isNetworkFailure`),
  se encola `pesaje`/`crear` con el mismo cuerpo y se avisa: "Se guardó en el celular y se
  enviará cuando haya señal".
- Respuestas de error, cada una con su mensaje en español:
  - 401: la sesión terminó;
  - 403: sin permiso de captura;
  - 404 o 409 de animal: el animal no está disponible;
  - 409 de hito: "Este animal ya tiene un pesaje de ese tipo";
  - 422: dato rechazado.
- Antes de escribir se revisa que el rancho activo siga siendo el mismo (`scope.check()`), como
  en la baja.

## Pruebas

- **JVM:**
  - regla de sugerencia (bordes 109/110/130/131, hito ya registrado, sin fecha de nacimiento);
  - validación;
  - advertencia de edad (CA-08.2: 120 días con 105 días de edad);
  - ViewModel (advertir → confirmar → guardar; error conserva lo escrito);
  - repositorio con MockWebServer (201, 409, 422, sin red → cola con el mismo id y cuerpo).
- **Compose (androidTest):** flujo de ≤ 3 toques + número; campo de circunferencia solo en macho;
  diálogo de advertencia.

## Lo que queda a criterio de quien implementa

- Nombres de clases y archivos, siguiendo `animal/` (`AnimalWeighingScreen`, `…ViewModel`,
  `WeighingRepository`).
- Si los pesos anteriores muestran todo el historial o los últimos 3.
- Un tiempo de espera agotado se trata como falta de red, igual que en el editor (HU-42).
