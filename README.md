# Arete

App para que pequeños y medianos productores ovinos lleven su rancho: inventario y ficha de cada animal, partos con candado anti-fraude, pesajes y destete, alertas, captura sin señal y exportación de la Sábana (.xlsx).

Proyecto final integrador UAG · Entrega: 3 de diciembre de 2026.

| Carpeta | Contenido |
|---|---|
| `android/` | App Android (Kotlin + Jetpack Compose, MVVM, Room, Retrofit) |
| `api/` | Backend FastAPI + panel web (Render + Neon + Supabase Storage) |
| `docs/` | Acta, SRS, modelo de datos, backlog y guía de UI. **Léelos antes de programar.** |

---

## Correr la app Android en local

### Requisitos
- Android Studio (versión estable reciente). Trae el JDK, Kotlin y Gradle; no instales nada aparte.
- Para correr Gradle desde PowerShell (`.\gradlew.bat`), apunta `JAVA_HOME` al JDK que trae Android Studio: `$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"`. Para dejarlo fijo: `[Environment]::SetEnvironmentVariable("JAVA_HOME", "C:\Program Files\Android\Android Studio\jbr", "User")` y abre una terminal nueva. Desde Android Studio no hace falta.
- En **SDK Manager**: Android 8.0 (API 26) instalado.
- Un emulador **API 26 con 2 GB de RAM** (así se prueba según la Definition of Done). Usa un perfil genérico como "Medium Phone": el Pixel 4 no ofrece API 26.

### Pasos
1. Clona el repo y en Android Studio abre **la carpeta `android/`** (no la raíz del repo).
2. En `android/local.properties` agrega la dirección de la API:
   ```properties
   API_BASE_URL=http://10.0.2.2:8000/
   ```
   - `10.0.2.2` es el `localhost` de tu computadora visto desde el emulador.
   - Para usar la API en la nube, poner la URL de Render. **Siempre termina en `/`.**
3. Esperar el **Gradle Sync** y correr la app con **▶️ Run** en el emulador API 26.
4. Mientras la API no esté lista, entrar con **"Entrar en modo demo"** (solo aparece en modo desarrollo). Para probar el formulario completo, usar el simulador local de HU-08 que se describe abajo.

### Probar HU-08 con una cuenta ficticia

El simulador sirve únicamente para probar el login en desarrollo. No es la API de FastAPI, no usa la BD del equipo y no valida roles ni permisos reales. Solo escucha en `127.0.0.1` y sus credenciales no sirven en Render.

1. Desde la raíz del repositorio, con Node.js instalado, ejecutar:

   ```powershell
   node android/tools/login-test-server.mjs
   ```

2. Mantener ese proceso abierto. En `android/local.properties`, junto a `sdk.dir`, usar `API_BASE_URL=http://10.0.2.2:8000/`. El emulador usa esa dirección para llegar a la computadora.
3. Ejecutar la configuración **app** en el emulador **Arete API 26 / 2 GB** de Android Studio. Los archivos se pueden editar en VS Code; es el mismo proyecto.
4. Escribir `prueba@arete.local` y una contraseña incorrecta. Al tocar **Entrar**, debe aparecer **Usuario o contraseña incorrectos** y conservarse el correo.
5. Cambiar la contraseña a `AretePrueba123!` y tocar **Entrar**. Debe abrirse Inventario con el aviso de usuario sin rancho: el simulador devuelve `ranchos: []` y no ofrece datos reales de animales.
6. Quitar Arete de Recientes y abrirla otra vez: debe conservar la sesión. **Cerrar sesión** debe regresar al formulario.
7. Probar campos vacíos, **Mostrar contraseña** y el botón de aceptar del teclado; el formulario se puede desplazar si el teclado ocupa espacio.

Los tokens del simulador duran 30 segundos (acceso) y 10 minutos (renovación). Para probar un vencimiento más rápido, detener el servidor con Ctrl+C y, antes de iniciarlo de nuevo, establecer `$env:LOGIN_TEST_REFRESH_SECONDS = '20'`. Iniciar una sesión nueva y esperar 20 segundos: la app debe regresar al login. Para volver a la duración normal, quitar esa variable del proceso de PowerShell con `Remove-Item Env:LOGIN_TEST_REFRESH_SECONDS` y reiniciar el simulador.

La configuración de red local solo se incluye en **debug** y permite HTTP únicamente hacia `10.0.2.2`, `127.0.0.1` y `localhost`. La app distribuible requiere HTTPS.

**Pruebas automáticas:** desde `android/`, ejecutar `./gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest`. Las pruebas de interfaz y DataStore están en `app/src/androidTest`. Con el emulador ya arrancado, ejecutar `./gradlew.bat :app:connectedDebugAndroidTest`.

La configuración `installation.installOptions` incluye `-r` para repetir las pruebas conservando datos. Si el ejecutor de Android informa `INSTALL_FAILED_ALREADY_EXISTS`, no contar ese intento como aprobado aunque Gradle termine con `BUILD SUCCESSFUL`. Se puede instalar y ejecutar el mismo paquete de pruebas directamente:

```powershell
$adbArete = "$env:LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"
& $adbArete -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
& $adbArete -s emulator-5554 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
& $adbArete -s emulator-5554 shell am instrument -w -r com.arete.app.test/androidx.test.runner.AndroidJUnitRunner
```

Verificar primero el identificador del emulador con `adb devices` y cambiar `emulator-5554` si corresponde. El resultado válido debe indicar `OK` y ningún fallo. Las pruebas contra Render son optativas y necesitan argumentos locales; una prueba omitida no cuenta como ejecutada.

**Integración con Render (26 nov):** productor y encargado entran a Inventario. HU-08 consulta `/auth/yo` después del login y al restaurar la sesión, y guarda los ranchos, roles y permisos en DataStore. Inventario utiliza esos ranchos autorizados. Se probaron ambas cuentas, reapertura y renovación con acceso de un minuto. El PR #14 tiene base `main`, que ya incluye HU-18; la administración de permisos corresponde a HU-12. No es necesario esperar 30 días ni rotar `JWT_SECRET` para cerrar el criterio de sesión. Consulta [la guía, evidencia y límites](docs/hu08_integracion_real.md).

---

## Correr la API en local

> Pendiente de HU-02 / HU-03 (Felipe). Pasos previstos:

1. Python 3.12+ y un entorno virtual: `python -m venv .venv`
2. `pip install -r api/requirements.txt`
3. Copia `api/.env.example` a `api/.env` y llena los valores (pídelos al equipo; **nunca** subas `.env`).
4. `alembic upgrade head`
5. `uvicorn app.main:app --reload`
6. Revisa `http://localhost:8000/salud` y la documentación en `http://localhost:8000/docs`.

---

## Arquitectura de la app Android

Patrón **MVVM**. Cada capa tiene un solo trabajo:

```
Screen (Compose)  →  ViewModel  →  Repository  →  Room (local) / Retrofit (API)
   lo que se ve      el estado      de dónde salen    los datos
```

```
com.arete.app/
├── data/
│   ├── local/        Room (AppDatabase, dao/, entity/) y TokenStorage (DataStore)
│   ├── remote/       ApiService (Retrofit), AuthInterceptor, dto/
│   └── repository/   Repositorios
├── di/               AppContainer: crea cada objeto una sola vez
├── reader/           LectorArete (NFC / QR / simulado)
└── ui/
    ├── theme/        Colores, fuentes y tamaños de Arete
    ├── components/   Componentes base (AreteButton, SexChip…)
    ├── navigation/   AppRoutes y AreteNavHost
    └── screens/      Una carpeta por pantalla: Screen + ViewModel
```

Reglas clave:
- **Las pantallas no llaman a Retrofit ni a Room.** Siempre pasan por un ViewModel y un Repository.
- **Sin Hilt:** las dependencias se crean en `di/AppContainer.kt` y cada ViewModel tiene su `Factory`.
- **Sesión:** DataStore guarda ambos tokens y su caducidad, sin contraseña. El `AuthInterceptor` renueva el acceso vencido antes de enviar una petición y agrega `Authorization: Bearer <token>`. Ante un **401**, intenta renovar y repite una vez; si la renovación o el reintento devuelve 401, cierra la sesión y vuelve al login. Un fallo temporal de conexión o del servidor conserva la sesión mientras el refresh siga vigente. Al vencer el refresh, la app vuelve al login incluso si no hace peticiones. Al regresar al primer plano se comprueba la sesión mediante `/auth/yo`. La demo no envía credenciales a la API.
- **Nunca** escribas URLs, contraseñas ni tokens en el código.

---

## Guía: cómo crear una pantalla nueva

Ejemplo completo para copiar: `ui/screens/home/` (`HomeScreen.kt` + `HomeViewModel.kt`) y `data/repository/SyncRepository.kt`.

Supongamos que vas a crear la pantalla de **inventario**.

### 1. El Repository (si necesitas datos nuevos)
En `data/repository/InventoryRepository.kt`. Recibe por constructor lo que necesita (un DAO, `ApiService`) y expone los datos como `Flow` o funciones `suspend`.

```kotlin
class InventoryRepository(private val animalDao: AnimalDao) {
    val animals: Flow<List<AnimalEntity>> = animalDao.observeActive()
}
```

### 2. Registrarlo en `AppContainer`
Al **final** de la clase (Kotlin crea las propiedades de arriba hacia abajo):

```kotlin
val inventoryRepository = InventoryRepository(database.animalDao())
```

### 3. El ViewModel
En `ui/screens/inventory/InventoryViewModel.kt`. Convierte los datos en `StateFlow` y lleva su `Factory`:

```kotlin
class InventoryViewModel(repository: InventoryRepository) : ViewModel() {

    val animals: StateFlow<List<AnimalEntity>> = repository.animals.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as AreteApplication
                InventoryViewModel(app.container.inventoryRepository)
            }
        }
    }
}
```

### 4. La pantalla
En `ui/screens/inventory/InventoryScreen.kt`:

```kotlin
@Composable
fun InventoryScreen(
    viewModel: InventoryViewModel = viewModel(factory = InventoryViewModel.Factory)
) {
    val animals by viewModel.animals.collectAsState()
    Scaffold { innerPadding ->
        // Usa MaterialTheme.typography y los componentes de ui/components
    }
}
```

### 5. Agregarla al mapa
- En `ui/navigation/AppRoutes.kt`: `const val INVENTORY = "inventory"`
- En `ui/navigation/AreteNavHost.kt`, dentro de `NavHost { }`:
  ```kotlin
  composable(AppRoutes.INVENTORY) { InventoryScreen() }
  ```

### 6. Si agregaste una tabla de Room
- Crea la `Entity` en `data/local/entity/` con `@PrimaryKey val id: String` (UUID generado en el celular).
- Crea su DAO en `data/local/dao/`.
- Agrégala a `entities = [...]` en `AppDatabase` y **sube `version`** en 1.

### Cargar datos semilla (rama dev)

Para probar con un rancho realista a partir de la Sábana: ver `docs/06_datos_semilla.md`.

```bash
pip install -r api/requirements-dev.txt
cd api
python -m scripts.semilla_sabana "SABANA OCT 2026 DORPER.xlsx" --solo-validar   # no toca la BD
python -m scripts.semilla_sabana "SABANA OCT 2026 DORPER.xlsx"                  # carga; se puede reejecutar sin duplicar
```

### Checklist de UI (Definition of Done)
- Usa `AreteButton` (acción principal, una por pantalla, abajo) y `AreteSecondaryButton`: ya miden ≥56 dp.
- Usa los estilos de `MaterialTheme.typography`: ninguno baja de 16 sp. No pongas `fontSize` a mano.
- Usa los colores de `ui/theme/Color.kt`, nunca hex sueltos. Rosa = hembra y azul = macho, siempre con `SexChip` (icono + palabra).
- Textos en español del productor, sin MAYÚSCULAS forzadas. Nombres de variables y funciones en inglés.
- Pruébala en el emulador API 26 / 2 GB.

---

## Leer un arete (LectorArete)

Toda lectura de aretes pasa por la interfaz `reader/LectorArete`. Tu pantalla **nunca** crea un lector concreto (`SimulatedLectorArete`, NFC, QR): lo recibe tu ViewModel desde `AppContainer`. Así, cuando llegue la lectura NFC/QR (HU-54), se cambia una sola línea en `AppContainer` y tu pantalla sigue igual.

Hoy el lector es **simulado**: espera 0.6 s y siempre devuelve el animal de prueba `00000000-0000-4000-8000-000000000001`, así funciona en el emulador.

**1. Recibe el lector en tu ViewModel** (el tipo es la interfaz, no la implementación):
```kotlin
class InventoryViewModel(
    private val inventoryRepository: InventoryRepository,
    lectorArete: LectorArete
) : ViewModel() { ... }

// En su Factory:
InventoryViewModel(app.container.inventoryRepository, app.container.lectorArete)
```

**2. Usa `TagReader` para leer y publicar el estado** (`Idle`, `Reading`, `Found`, `Error`). No copies la lógica; ya está probada en `TagReaderTest`:
```kotlin
private val tagReader = TagReader(lectorArete, viewModelScope)
val readerState: StateFlow<ReaderState> = tagReader.state

fun readTag() { tagReader.readTag() }
fun onAnimalOpened() { tagReader.onAnimalOpened() }
```

**3. En la pantalla, navega cuando llegue `Found`** y avisa al ViewModel para no navegar dos veces:
```kotlin
LaunchedEffect(readerState) {
    val state = readerState
    if (state is ReaderState.Found) {
        onAnimalRead(state.animalId)
        viewModel.onAnimalOpened()
    }
}
```

**4. Abre la ficha con la ruta compartida:** `navController.navigate(AppRoutes.animalDetail(animalId))`. La ruta es `animal/{animalId}`. La ficha actual (`ui/screens/animal/AnimalDetailScreen.kt`) es provisional; la HU-19 la reemplaza **conservando esa ruta**.

Revisión de PRs (CA-N03.4): si una pantalla escribe `SimulatedLectorArete()` o importa una clase de NFC/QR, el PR no se aprueba.

---

## Flujo de trabajo

1. Crea tu rama desde `main`: `feature/HU-XX-descripcion-corta`
2. Commits con el prefijo de la historia: `HU-XX: mensaje`
3. Sube tu rama (`git push`) seguido; es tu respaldo.
4. Abre un Pull Request hacia `main` y llena el checklist de la plantilla (Definition of Done).
5. Se fusiona solo con **1 aprobación** (Felipe o Emmanuel). Nadie sube directo a `main`.
6. Mueve la tarjeta a "Hecho" en Trello con el enlace al PR.

Tablero: https://trello.com/b/KVDt8V4n/aplicacion-ovina

## Cómo hacer un endpoint nuevo (patrón HU-10)
1. Recibe la conexión con `conn = Depends(get_db_usuario)` (de `app/deps.py`).
2. Antes de leer o escribir, llama `validar_rancho(conn, rancho_id, "puede_capturar")`
   (o "puede_editar" / "puede_exportar"; sin permiso = solo lectura).
3. Nunca confíes en el `rancho_id` que manda el cliente.
4. No existe o es de otro rancho → 404. Falta permiso → 403.
5. Los errores OV001–OV010 se traducen solos a 403/409/422 en español.
Ejemplo: `app/routers/animales.py`.

## Pruebas
**Android:** desde `android/`: `.\gradlew.bat testDebugUnitTest` (necesita `JAVA_HOME`, ver Requisitos). Cada prueba unitaria va en `app/src/test/java/` dentro de la carpeta de su paquete (por ejemplo `com/arete/app/reader/`).

**Backend:** desde `api/`: `pytest`. Las que usan BD se saltan si no hay una real.
Para correrlas contra la rama `dev`: `set -a; source .env; set +a` y luego `pytest`.
En `.env`, pon las URLs entre comillas simples (las de Neon traen `&`).

## Respaldos de la base de datos

Cada domingo a las 3:17 a. m. (hora de Ciudad de México), GitHub Actions saca un `pg_dump` de Neon `production`, lo cifra con AES-256 y lo guarda como artefacto por 90 días (Actions → Respaldo semanal de la BD). También se puede correr a mano con "Run workflow".


Para restaurar:
1. Descarga el artefacto y descomprímelo.
2. `gpg --decrypt --output arete.dump arete_FECHA.dump.gpg` (pide la contraseña de respaldos; la tienen Emmanuel y Felipe).
3. Restaura en una rama nueva de Neon, nunca encima de production:
   `pg_restore --no-owner --dbname "<URL de la rama nueva>" arete.dump`

## Ensayo de demo y cierre (HU-58)

- `api/scripts/ensayo_demo.py`: recorre parto con foto → panel de la Asociación → Sábana **contra Render** (rechaza localhost). Por defecto solo lee; `--registrar-parto` crea un parto real.
- `api/scripts/respaldo_vispera.sh`: dispara el respaldo de HU-06 y descarga el `.dump.gpg` en `respaldos/` (ignorado por git).
- Guion de la demo, revisión de facturación $0 y plan B: [docs/hu58_demo_y_cierre.md](docs/hu58_demo_y_cierre.md).
