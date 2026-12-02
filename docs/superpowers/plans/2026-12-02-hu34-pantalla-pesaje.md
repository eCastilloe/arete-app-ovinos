# HU-34 · Pantalla de registrar pesaje — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** que desde la ficha se registre un pesaje en ≤ 3 toques más el número, con tipo sugerido
por la edad, aviso de edad fuera de rango antes de enviar y guardado sin señal.

**Architecture:** pantalla propia (`animal/{id}/pesaje`) con ViewModel y un repositorio "en línea
primero". El repositorio hace `POST /ranchos/{id}/pesajes` y, sin red, encola `pesaje`/`crear` en
`OfflineQueue` (HU-42) con el mismo cuerpo. Las reglas (sugerencia, aviso, validación) son funciones
puras en `data/model/Weighing.kt`.

**Tech Stack:** Kotlin, Jetpack Compose, Retrofit + Gson, Room (cola), JUnit4 + MockWebServer +
kotlinx-coroutines-test, Compose UI test.

**Spec:** `docs/superpowers/specs/2026-12-02-hu34-pantalla-pesaje-design.md`

## Global Constraints

- Gradle desde `android/`, con
  `export JAVA_HOME=~/android-tools/jdk ANDROID_HOME=~/android-tools/sdk` y `bash ./gradlew …`
  (el wrapper no tiene bit de ejecución).
- Textos de la app en español del productor.
- Aviso exacto: **"Edad fuera de rango (±10 días)"**. Tolerancia: 10 días.
- Tipos y códigos de la API: `d120` "120 días", `d150` "150 días", `evaluacion` "Evaluación",
  `control` "Control". No se ofrece `destete`.
- Peso: > 0 y ≤ 200 kg, máximo 2 decimales. Circunferencia: > 0 y < 60 cm, máximo 1 decimal,
  solo machos. Fecha: no futura y no anterior al nacimiento.
- El permiso para pesar es `puede_capturar` (`canCapture`), no `canEdit`.
- Zona: `America/Mexico_City`. Fecha en pantalla `dd/MM/uuuu` (`BirthDateFormat`); a la API en
  ISO (`yyyy-MM-dd`).
- Botones con `AreteButton`/`AreteSecondaryButton` (≥ 56 dp, CA-N04.1).
- Nada de modo demo: en demo el botón no aparece y el repositorio rechaza la carga.
- Sin commits automáticos: al final se le dan los comandos a Felipe (preferencia del usuario).

## Review Focus

1. Teclado en español que escribe "28,5": se acepta igual que "28.5" (prueba en Task 1).
2. Cambiar la fecha a días anteriores: el aviso se calcula con la edad a la fecha del formulario,
   no con la de hoy (prueba en Task 1 y Task 4).
3. Animal sin fecha de nacimiento: se sugiere Control y ningún hito muestra aviso (prueba en Task 1).
4. Doble toque en Guardar o pantalla rotada: un solo envío, siempre con el mismo id (prueba en Task 4).
5. Ficha abierta sin señal: el historial de pesos falla pero la pantalla carga; los hitos quedan
   habilitados y decide el servidor (prueba en Task 3).

---

### Task 1: Reglas del pesaje

**Files:**
- Create: `android/app/src/main/java/com/arete/app/data/model/Weighing.kt`
- Test: `android/app/src/test/java/com/arete/app/animal/WeighingRulesTest.kt`

**Interfaces:**
- Produces:
  - `enum class WeighingType(val code: String, val label: String, val targetAgeDays: Int?)`,
    con `D120("d120","120 días",120)`, `D150("d150","150 días",150)`,
    `EVALUATION("evaluacion","Evaluación",null)` y `CONTROL("control","Control",null)`.
  - `const val AGE_TOLERANCE_DAYS = 10` y `const val AGE_WARNING = "Edad fuera de rango (±10 días)"`.
  - `fun ageInDays(birthDate: LocalDate?, on: LocalDate): Long?`: null si no hay fecha o si es
    posterior a `on`.
  - `fun suggestWeighingType(ageDays: Long?, registered: Set<WeighingType>): WeighingType`.
  - `fun ageWarning(type: WeighingType, ageDays: Long?): String?`: `AGE_WARNING` o null.
  - `fun registeredMilestones(history: WeightHistory?): Set<WeighingType>`: tipos `d120`, `d150`
    y `evaluacion` presentes en `history.points`; vacío si no hay historial.
  - `fun parseDecimal(text: String): BigDecimal?`: acepta coma o punto y espacios alrededor.
  - `enum class WeighingField { WEIGHT, DATE, CIRCUMFERENCE }`.
  - `data class WeighingForm(val type: WeighingType = WeighingType.CONTROL, val weightKg: String = "", val date: String = "", val circumferenceCm: String = "")`.
  - `fun validateWeighing(form: WeighingForm, animal: AnimalRecord, today: LocalDate): Map<WeighingField, String>`:
    la circunferencia solo se valida si el animal es macho y el campo no está vacío.

- [ ] **Step 1: Escribir las pruebas que fallan**

```kotlin
@Test fun suggestsMilestoneOnlyWithinTenDaysAndNotRegistered() {
    assertEquals(WeighingType.CONTROL, suggestWeighingType(109, emptySet()))
    assertEquals(WeighingType.D120, suggestWeighingType(110, emptySet()))
    assertEquals(WeighingType.D120, suggestWeighingType(130, emptySet()))
    assertEquals(WeighingType.CONTROL, suggestWeighingType(131, emptySet()))
    assertEquals(WeighingType.D150, suggestWeighingType(140, emptySet()))
    assertEquals(WeighingType.D150, suggestWeighingType(160, emptySet()))
    assertEquals(WeighingType.CONTROL, suggestWeighingType(120, setOf(WeighingType.D120)))
    assertEquals(WeighingType.CONTROL, suggestWeighingType(null, emptySet()))
}
@Test fun warnsFor120DaysAt105DaysOld() {           // CA-08.2
    assertEquals("Edad fuera de rango (±10 días)", ageWarning(WeighingType.D120, 105))
    assertNull(ageWarning(WeighingType.D120, 110)); assertNull(ageWarning(WeighingType.D150, 160))
    assertEquals(AGE_WARNING, ageWarning(WeighingType.D150, 161))
    assertNull(ageWarning(WeighingType.CONTROL, 5)); assertNull(ageWarning(WeighingType.EVALUATION, 900))
    assertNull(ageWarning(WeighingType.D120, null))  // sin fecha de nacimiento no hay aviso (igual que la API)
}
@Test fun ageIsCountedOnTheFormDate() {
    val born = LocalDate.of(2026, 8, 1)
    assertEquals(105L, ageInDays(born, LocalDate.of(2026, 11, 14)))
    assertNull(ageInDays(born, LocalDate.of(2026, 7, 31))); assertNull(ageInDays(null, born))
}
@Test fun acceptsCommaOrDotAndValidatesLimits() {
    // male = AnimalRecord("a", "r", AnimalForm(sex = AnimalSex.MALE, birthDate = "01/08/2026"))
    // today = 2026-12-02
    assertEquals(BigDecimal("28.5"), parseDecimal(" 28,5 "))
    assertTrue(validateWeighing(form("28,5"), male, today).isEmpty())
    listOf("", "0", "-1", "200.01", "28.555", "abc").forEach { assertTrue(it, WeighingField.WEIGHT in validateWeighing(form(it), male, today)) }
    assertTrue(validateWeighing(form("200"), male, today).isEmpty())
    listOf("03/12/2026", "31/07/2026", "31/02/2026").forEach { assertTrue(it, WeighingField.DATE in validateWeighing(form("20", date = it), male, today)) }
    listOf("0", "60", "25.55").forEach { assertTrue(it, WeighingField.CIRCUMFERENCE in validateWeighing(form("20", circ = it), male, today)) }
    assertTrue(validateWeighing(form("20", circ = "25,5"), male, today).isEmpty())
    assertTrue(validateWeighing(form("20", circ = "99"), female, today).isEmpty())  // en hembras no aplica
}
@Test fun registeredMilestonesComeFromHistory() {
    // history con puntos "nacimiento", "d120", "control", "evaluacion"
    assertEquals(setOf(WeighingType.D120, WeighingType.EVALUATION), registeredMilestones(history))
    assertEquals(emptySet<WeighingType>(), registeredMilestones(null))
}
```

- [ ] **Step 2: Correrlas y verificar que fallan**

Run: `bash ./gradlew testDebugUnitTest --tests 'com.arete.app.animal.WeighingRulesTest'`
Expected: falla de compilación (`WeighingType` no existe).

- [ ] **Step 3: Implementar `Weighing.kt` con las firmas de arriba**

`suggestWeighingType`: el primer hito de `[D120, D150]` con
`|edad − targetAgeDays| ≤ 10` que no esté en `registered`; si no hay ninguno, `CONTROL`.
Mensajes de error:
- peso: "Escribe un peso mayor a 0 y hasta 200 kg, con máximo 2 decimales.";
- fecha inválida: "Escribe la fecha como dd/mm/aaaa.";
- fecha futura: "La fecha no puede estar en el futuro.";
- antes del nacimiento: "La fecha es anterior al nacimiento del animal.";
- circunferencia: "Escribe una circunferencia mayor a 0 y menor a 60 cm, con máximo 1 decimal."

- [ ] **Step 4: Correr las pruebas y verificar que pasan**

Run: el mismo comando. Expected: `BUILD SUCCESSFUL`, 5 pruebas aprobadas.

---

### Task 2: Permiso de captura y botón "Pesar" en la ficha

**Files:**
- Modify: `android/app/src/main/java/com/arete/app/data/model/AnimalDetail.kt` (campo `canCapture`,
  igual que #61)
- Modify: `android/app/src/main/java/com/arete/app/data/repository/RemoteAnimalDetailRepository.kt`
  (`toAnimalDetail(...)`: `canCapture = ranch.canCapture`)
- Modify: `android/app/src/main/java/com/arete/app/data/repository/AnimalDetailRepository.kt`
  (`LocalAnimalDetailRepository`: `canCapture = context.canEdit`, igual que #61)
- Modify: `android/app/src/main/java/com/arete/app/ui/screens/animal/AnimalDetailScreen.kt`
- Test: `android/app/src/test/java/com/arete/app/animal/RemoteAnimalDetailTest.kt`
- Test: `android/app/src/androidTest/java/com/arete/app/animal/AnimalDetailScreenTest.kt`

**Interfaces:**
- Produces:
  - `AnimalDetail.canCapture: Boolean = false`, después de `pendingSync`.
  - `AnimalDetailScreen(..., onWeigh: ((String) -> Unit)? = null, notice: String? = null, viewModel)`
    y `AnimalDetailContent(..., onWeigh: ((String) -> Unit)? = null, notice: String? = null)`,
    ambos parámetros al final.
  - Tags: `detail-weigh` (botón) y `detail-notice` (aviso).

- [ ] **Step 1: Pruebas que fallan**

- JVM `RemoteAnimalDetailTest`: con `RanchAccessDto(..., puede_capturar = true, puede_editar = false, …)`,
  `toAnimalDetail(...)` da `canCapture == true` y `canEdit == false`.
- Compose `AnimalDetailScreenTest`:
  - `weighButtonNeedsCaptureAndActiveOwnAnimal`: aparece `detail-weigh` con `canCapture = true`
    y animal activo (no demo).
  - No aparece en ninguno de estos casos: `canCapture = false`, `isDemo = true`,
    `situation = SOLD`, `isExternal = true` o `onWeigh = null`.
  - Al tocarlo se llama `onWeigh(animal.id)`.
  - `notice = "Pesaje guardado"` se muestra en `detail-notice`.

- [ ] **Step 2: Verificar que fallan**

Run: `bash ./gradlew testDebugUnitTest --tests 'com.arete.app.animal.RemoteAnimalDetailTest' compileDebugAndroidTestKotlin`
Expected: falla de compilación (`canCapture`, `onWeigh` no existen).

- [ ] **Step 3: Implementar**

- `AreteButton("Pesar", …)` va justo debajo de la tarjeta rosa/azul (antes de "Categoría"), para
  que se vea sin desplazarse.
- Condición: `onWeigh != null && detail.canCapture && !detail.isDemo &&
  animal.situation == ACTIVE && !animal.isDeleted && !animal.isExternal`.
- `notice` va arriba, junto al aviso de "Pendiente de enviar", con el mismo estilo.

- [ ] **Step 4: Verificar que pasan**

Run: el mismo comando. Expected: `BUILD SUCCESSFUL`.

---

### Task 3: Repositorio del pesaje (API + cola sin señal)

**Files:**
- Create: `android/app/src/main/java/com/arete/app/data/remote/WeighingApiService.kt`
- Create: `android/app/src/main/java/com/arete/app/data/repository/WeighingRepository.kt`
- Test: `android/app/src/test/java/com/arete/app/animal/WeighingRepositoryTest.kt`

**Interfaces:**
- Consumes: Task 1 (`WeighingForm`, `validateWeighing`, `parseDecimal`, `registeredMilestones`);
  Task 2 (`AnimalDetail.canCapture`); `AnimalDetailRepository.loadDetail`,
  `AnimalWeightsRepository.loadWeights`, `OfflineQueue.enqueue`,
  `OfflineAnimalEditorRepository.isNetworkFailure`.
- Produces:
  - `interface WeighingApiService { @POST("ranchos/{ranchId}/pesajes") suspend fun create(@Path("ranchId") ranchId: String, @Body body: JsonObject): Response<WeighingResponseDto> }`
  - `data class WeighingResponseDto(@SerializedName("id") val id: String, @SerializedName("animal_id") val animalId: String, @SerializedName("tipo") val type: String, @SerializedName("advertencias") val warnings: List<String>?)`
  - `data class WeighingContext(val animal: AnimalRecord, val ranchName: String, val sessionId: String, val history: WeightHistory?)`
  - `enum class WeighingResult { SENT, SAVED_OFFLINE }`
  - `class WeighingException(val explanation: String, val reloadRequired: Boolean = false) : Exception(explanation)`
  - `interface WeighingRepository { suspend fun load(animalId: String): WeighingContext; suspend fun save(context: WeighingContext, id: String, form: WeighingForm): WeighingResult }`
  - `class RemoteWeighingRepository(detail: AnimalDetailRepository, weights: AnimalWeightsRepository, api: WeighingApiService, queue: OfflineQueue, session: suspend () -> AuthSession?, today: () -> LocalDate = { LocalDate.now(ZoneId.of("America/Mexico_City")) }, beforeWrite: suspend () -> Unit = {}) : WeighingRepository`
  - `fun weighingBody(id: String, animalId: String, form: WeighingForm, sex: AnimalSex): JsonObject`,
    el mismo cuerpo en línea y en la cola: `id`, `animal_id`, `fecha` ISO, `tipo`, `peso_kg` como
    número y `circunferencia_testicular_cm` (número, solo si es macho y hay valor).

- [ ] **Step 1: Pruebas que fallan (MockWebServer + `MemoryDao`/`userSessions` de `SyncTestSupport`)**

- `loadNeedsRealSessionAndCapturePermission`:
  - sesión demo, o `canCapture = false`, o animal no activo → `WeighingException` con `reloadRequired = true`;
  - con permiso → contexto con historial.
- `loadWorksWithoutSignalWhenHistoryFails` (Review Focus 5): `weights` lanza `IOException` →
  `history == null`, sin excepción.
- `postsTheSameBodyTheApiExpects`:
  - path `/ranchos/ranch/pesajes`, método POST;
  - cuerpo `{"id":…,"animal_id":"animal","fecha":"2026-12-02","tipo":"d120","peso_kg":28.5}`;
  - con respuesta 201 → `SENT`.
- `maleSendsCircumferenceFemaleNever`.
- `withoutSignalQueuesSameIdAndBody`:
  - con `server.shutdown()` antes de guardar → `SAVED_OFFLINE`;
  - en `dao`: `entityName == "pesaje"`, `operationType == "crear"`, `entityId == id` y un
    `payload` igual al cuerpo en línea.
- `serverErrorsBecomeSpanishMessages`:
  - 409 `{"detail":"Este animal ya tiene un pesaje de ese tipo"}` →
    "Este animal ya tiene un pesaje de ese tipo." (`reloadRequired = false`);
  - 409 otro detalle → "El animal ya no está disponible. Actualiza la ficha." (`true`);
  - 403 → "Ya no tienes permiso para registrar pesajes." (`true`);
  - 401 → "Tu sesión terminó. Vuelve a entrar." (`true`);
  - 422 → "El servidor rechazó los datos. Revisa el peso, la fecha y la circunferencia; conservamos lo escrito." (`false`);
  - 500 → "No pudimos confirmar el resultado. Actualiza la ficha antes de volver a pesar." (`true`).
- `invalidFormNeverReachesServer`: peso "0" → `WeighingException`, `server.requestCount == 0`.

- [ ] **Step 2: Verificar que fallan**

Run: `bash ./gradlew testDebugUnitTest --tests 'com.arete.app.animal.WeighingRepositoryTest'`
Expected: falla de compilación.

- [ ] **Step 3: Implementar**

`save`:
1. Revisa que la sesión siga siendo `context.sessionId` y valida con `validateWeighing`.
2. Corre `beforeWrite()`; si falla → "El rancho cambió. Vuelve a abrir la ficha." (`true`).
3. Hace el POST. Si falla con `isNetworkFailure`, encola con `queue.enqueue(animal.ranchId,
   "pesaje", id, "crear", body)` y regresa `SAVED_OFFLINE`; otro fallo de red se propaga.
4. Con 201, comprueba que `id` y `animalId` coincidan, y si no →
   "La respuesta no confirma este pesaje. Actualiza la ficha." (`true`).

- [ ] **Step 4: Verificar que pasan** — mismo comando, `BUILD SUCCESSFUL`.

---

### Task 4: ViewModel de la pantalla de pesaje

**Files:**
- Create: `android/app/src/main/java/com/arete/app/ui/screens/animal/AnimalWeighingViewModel.kt`
- Test: `android/app/src/test/java/com/arete/app/animal/AnimalWeighingViewModelTest.kt`

**Interfaces:**
- Consumes: Task 1 y Task 3.
- Produces:
  - `data class WeighingState(val loading: Boolean = true, val context: WeighingContext? = null, val form: WeighingForm = WeighingForm(), val suggested: WeighingType? = null, val registered: Set<WeighingType> = emptySet(), val errors: Map<WeighingField, String> = emptyMap(), val error: String? = null, val warning: String? = null, val saving: Boolean = false, val result: WeighingResult? = null, val reloadRequired: Boolean = false)`
  - `class AnimalWeighingViewModel(repository: WeighingRepository, savedState: SavedStateHandle, today: () -> LocalDate = …)`,
    con `state: StateFlow<WeighingState>`, `load()`, `change(form: WeighingForm)`, `save()`,
    `confirmWarning()`, `dismissWarning()` y `companion val Factory`.
  - SavedStateHandle: `animalId` (argumento de la ruta) y `weighingId` (UUID que se genera una
    vez). El formulario se guarda en `type`, `weight`, `date` y `circumference`.

- [ ] **Step 1: Pruebas que fallan (`StandardTestDispatcher` + `Dispatchers.setMain`, como `GenealogyViewModelTest`)**

- `loadPreselectsSuggestedTypeAndToday`: animal nacido hace 118 días sin d120 → `form.type == D120`,
  `suggested == D120`, `form.date == "02/12/2026"`.
- `registeredMilestonesAreExposed`: historial con d120 → `registered == setOf(D120)` y sugiere `CONTROL`.
- `outOfRangeMilestoneWarnsBeforeSending` (CA-08.2):
  - 120 días con 105 días de edad → `save()` deja `warning == AGE_WARNING` sin llamar al repositorio;
  - `confirmWarning()` → una llamada y `result == SENT`.
- `dismissWarningKeepsFormAndSendsNothing`.
- `warningUsesFormDate` (Review Focus 2): animal de 125 días hoy con fecha 10 días antes →
  sin aviso con D120; con fecha 20 días antes → aviso.
- `doubleSaveSendsOnceWithSameId` (Review Focus 4):
  - dos `save()` seguidos → una llamada;
  - un ViewModel nuevo con el mismo `SavedStateHandle` reutiliza `weighingId`.
- `errorKeepsWhatWasTyped`: el repositorio lanza `WeighingException("x")` → `error == "x"`, el
  formulario sin cambios y `saving == false`.
- `invalidFormShowsFieldErrors`: peso "" → `errors` con `WEIGHT` y ninguna llamada.

- [ ] **Step 2: Verificar que fallan**

Run: `bash ./gradlew testDebugUnitTest --tests 'com.arete.app.animal.AnimalWeighingViewModelTest'`
Expected: falla de compilación.

- [ ] **Step 3: Implementar**

Igual que `AnimalDischargeViewModel`:
- con `saving` o `result`, `change`/`save` no hacen nada;
- un error genérico da "No pudimos guardar el pesaje. Conservamos lo escrito; intenta de nuevo.";
- la sugerencia se calcula una sola vez al cargar, con la fecha de hoy.

- [ ] **Step 4: Verificar que pasan** — mismo comando, `BUILD SUCCESSFUL`.

---

### Task 5: Pantalla, navegación y conexión en AppContainer

**Files:**
- Create: `android/app/src/main/java/com/arete/app/ui/screens/animal/AnimalWeighingScreen.kt`
- Modify: `android/app/src/main/java/com/arete/app/ui/navigation/AppRoutes.kt`
- Modify: `android/app/src/main/java/com/arete/app/ui/navigation/AreteNavHost.kt`
- Modify: `android/app/src/main/java/com/arete/app/di/AppContainer.kt`
- Test: `android/app/src/androidTest/java/com/arete/app/animal/AnimalWeighingScreenTest.kt`

**Interfaces:**
- Consumes: Task 2 (`onWeigh`, `notice`) y Task 4.
- Produces:
  - `AppRoutes.ANIMAL_WEIGHING = "animal/{$ARG_ANIMAL_ID}/pesaje"` y `fun animalWeighing(animalId: String): String`.
  - `@Composable fun AnimalWeighingScreen(onBack: () -> Unit, onSaved: (WeighingResult) -> Unit, model: AnimalWeighingViewModel = viewModel(factory = AnimalWeighingViewModel.Factory))`.
  - `@Composable internal fun AnimalWeighingContent(state: WeighingState, onChange: (WeighingForm) -> Unit, onSave: () -> Unit, onConfirmWarning: () -> Unit, onDismissWarning: () -> Unit, onReload: () -> Unit, onBack: () -> Unit)`.
  - Tags:
    - tipos: `weighing-type-d120`, `weighing-type-d150`, `weighing-type-evaluacion`, `weighing-type-control`;
    - campos: `weighing-kg`, `weighing-date`, `weighing-circumference`;
    - acciones: `weighing-save`, `weighing-warning`, `weighing-warning-confirm`, `weighing-warning-change`;
    - estado: `weighing-error`.
  - `AppContainer.weighingRepository: WeighingRepository` (getter, un `activeRanch.scope()` por visita).

- [ ] **Step 1: Pruebas de Compose que fallan**

- `weighsInTwoTapsPlusNumber` (CA-N04.2):
  - con el estado cargado, el campo `weighing-kg` tiene foco;
  - `performTextInput("28.5")` y un toque en `weighing-save`, que dice "Guardar 28.5 kg";
  - `onSave` se llama una vez.
- `warningOffersConfirmAndChange`: `warning = AGE_WARNING` → se ve el texto; "Guardar de todos
  modos" llama `onConfirmWarning` y "Cambiar tipo" llama `onDismissWarning`.
- `circumferenceOnlyForMales`.
- `suggestedTypeIsLabelled`: el sugerido muestra "Sugerido por la edad".
- `registeredMilestoneIsDisabled`: d120 en `registered` → `weighing-type-d120` no se puede tocar
  y dice "Ya registrado".

- [ ] **Step 2: Verificar que fallan**

Run: `bash ./gradlew compileDebugAndroidTestKotlin`
Expected: falla de compilación.

- [ ] **Step 3: Implementar**

- **Pantalla:**
  - cabecera con los colores de la ficha (`FemaleBackground`/`MaleBackground`), "Arete X",
    "♀ Hembra"/"♂ Macho" y la edad;
  - tipos en `AreteSecondaryButton`/`AreteButton` (el elegido es el primario);
  - kg con `KeyboardType.Decimal`, `FocusRequester` al cargar y tipografía grande;
  - fecha;
  - circunferencia solo si es macho;
  - "Pesos anteriores": reutilizar `WeightsSection` de la ficha, que pasa de `private` a `internal`;
  - botón "Guardar {kg} kg" (o "Guardar" si el campo está vacío);
  - aviso como `AlertDialog`;
  - `BackHandler` bloqueado mientras guarda.
- **Navegación:** ficha `onWeigh = { navController.navigate(AppRoutes.animalWeighing(it)) }`. Al
  guardar, en `previousBackStackEntry.savedStateHandle` va `detailRefresh` y `weighingNotice`:
  - `SENT` → "Pesaje guardado.";
  - `SAVED_OFFLINE` → "Pesaje guardado en el celular; se enviará cuando haya señal.".

  Después `popBackStack()`. La ficha lee `weighingNotice` con `getStateFlow` y lo pasa como `notice`.
- **AppContainer:** extraer `private fun detailRepository(scope: RanchScope)` del getter actual
  `animalDetailRepository`, sin cambiar su comportamiento, y armar
  `RemoteWeighingRepository(detailRepository(scope), scopedWeights(scope, …), createService(authenticatedClient, WeighingApiService::class.java), offlineQueue, tokenStorage::getSession, beforeWrite = { scope.check() })`.

- [ ] **Step 4: Verificar que compila y pasan las JVM**

Run: `bash ./gradlew testDebugUnitTest compileDebugAndroidTestKotlin assembleRelease`
Expected: `BUILD SUCCESSFUL`. Las pruebas de Compose se corren en emulador (paso manual del PR).

---

### Task 6: Verificación final y entrega

- [ ] **Step 1:** `bash ./gradlew testDebugUnitTest compileDebugAndroidTestKotlin assembleRelease`:
  todo verde. Anotar el total de pruebas aprobadas.
- [ ] **Step 2:** revisar el diff completo contra el spec (cada criterio de HU-34 con su prueba).
- [ ] **Step 3:** darle a Felipe los comandos `git add`/`git commit`/`git push` y el texto del PR
  (plantilla de `docs/guia_pull_request_arete.md`), sin atribución a Claude.
