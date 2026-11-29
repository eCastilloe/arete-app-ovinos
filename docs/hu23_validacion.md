# HU-23 · Familia de un animal

Implementación Android en Kotlin y Jetpack Compose, desde `main` (`95d85f6`).
Tarjeta: https://trello.com/c/ajmQ5qwt.

## Alcance

- Una pantalla de familia: madre, semental y crías agrupadas por el ID del parto.
- Cada familiar del rancho abre la ruta existente `AppRoutes.animalDetail(id)`.
- Se conservan las bajas (vendido, muerto, desecho, transferido).
- Un progenitor externo o desconocido se presenta como texto sin enlace, incluso si una referencia externa tiene ID.
- Una cría nacida sin vida, sin ficha, se muestra sin enlace. No se inventa un animal para ella.
- El parentesco registrado sin parto verificable aparece bajo «Crías sin parto vinculado»; no se inventan fechas ni grupos.
- No se crean ni modifican animales, partos, permisos o tablas.

**Dependencia de HU-20 / PR #17:** la ficha completa sigue fuera de `main`. Este PR añade «Ver familia» a la ficha provisional existente y conserva su ruta, sin copiar la implementación pendiente de HU-20. Tras integrar HU-20 hay que conservar el callback `onGenealogy` y repetir el recorrido desde Inventario y las fichas completas. No se presenta la ficha provisional como una ficha final.

## Cómo está organizado

`GenealogyScreen → GenealogyViewModel → GenealogyRepository → Retrofit`.

- `Genealogy.kt`: datos que necesita la pantalla, separados de los JSON de red.
- `GenealogyApiService` y `GenealogyDtos`: consultas y campos ya existentes en HU-24.
- `RemoteGenealogyRepository`: combina HU-17 y HU-24, recorre las páginas y comprueba identidad/rancho antes de publicar una familia completa.
- `SessionGenealogyRepository`: descarta la respuesta si cambió el login o el rancho durante la consulta.
- `GenealogyViewModel`: carga, error, reintento e invalidación al cambiar sesión/rancho; una renovación de tokens normal no invalida la vista.
- `GenealogyScreen`: textos en español, botones de al menos 56 dp, texto de al menos 16 sp, estados vacíos y errores.
- Factories `debug/release`: solo una sesión demo en debug puede usar los ejemplos. Release siempre usa el repositorio remoto.

## Contratos reales

Confirmados en el código de `main` y en el OpenAPI público de Render el 29/11/2026:

1. `GET /animales/{id}`: animal y referencias `madre_id`, `padre_id`, flags y folios de progenitores.
2. `GET /ranchos/{id}/animales?pagina=N&tamano=1000&situacion=todas`: página con `rancho_id`, `pagina`, `total`, `items`. No requiere permiso de edición para leer.
3. `GET /ranchos/{id}/partos?pagina=N&tamano=50`: array, sin `total` ni filtro de madre. Se recorre hasta una página corta y se filtra localmente.
4. `GET /partos/{id}`: rancho, madre, fecha y crías. Se cruza `cria_id` con los animales para conocer la situación actual.

No se agregó un endpoint de genealogía. El servidor sigue siendo responsable de autorización y RLS; las comprobaciones del cliente son una protección adicional.

Como Inventario en `main`, esta versión usa el **primer rancho autorizado**. La selección activa de HU-14 sigue pendiente de integración. El acceso multi-rancho no se da por terminado.

Para un semental se agrupan únicamente crías cuyo `padre_id` lo identifica. La API no permite atribuirle una nacida sin vida sin ficha; esas crías sí aparecen al consultar a la madre. Para historiales grandes, el recorrido de partos puede necesitar muchas consultas; un endpoint agregado futuro requeriría un contrato acordado con el equipo.

## Pruebas reproducibles

Desde `android/`, PowerShell:

```powershell
$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat testDebugUnitTest assembleDebug assembleDebugAndroidTest compileReleaseKotlin lintDebug --console=plain
```

`local.properties` debe contener la ruta al SDK y la URL de la API, con `/` final. Está ignorado por Git. No guardar credenciales ahí ni en archivos versionados.

Las 31 pruebas unitarias nuevas cubren tres partos, bajas, externos con ID, desconocidos, paginación de animales/partos, identidad/rancho, respuesta incompleta, errores, cancelación y cambios de sesión. Las pruebas de Compose comprueban enlaces, texto sin acción, grupos, vacíos, errores, letra al 150 %, tamaños y navegación de ida/vuelta.

Si `connectedDebugAndroidTest` no puede reinstalar la APK por `INSTALL_FAILED_ALREADY_EXISTS`, no interpretar `BUILD SUCCESSFUL` como una suite ejecutada. Instalar las APK con `adb install -r` (conservar datos) y lanzar el runner:

```powershell
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w com.arete.app.test/androidx.test.runner.AndroidJUnitRunner
```

Prueba real opcional: `LiveGenealogyTest`, activada con `liveGenealogy=true`, `apiUrl`, `ranchId`, `producerEmail`, `producerPassword`, `workerEmail`, `workerPassword`. Las credenciales se suministran solo en ejecución; no deben publicarse en comandos compartidos, capturas ni logs. Por defecto consulta `AIR-2253`; `animalFolio` permite elegir otro animal del rancho de prueba. Solo realiza login y GET; genera informes sin secretos `files/hu23-live-producer.txt` y `files/hu23-live-worker.txt` en el emulador.

## Recorrido de ejemplo en API 26 / 2 GB

1. En debug, entrar en modo demo → Inicio → Leer arete. El lector simulado ya existente abre la ficha provisional del ID de ejemplo.
2. Tocar «Ver familia»: hembra 79, datos de ejemplo, madre desconocida y semental externo sin enlace.
3. Desplazarse por tres partos: aparecen C-101 activa, C-102 muerta, C-103 vendida, C-104 activa y una nacida sin vida sin ficha.
4. Abrir C-101 → «Ver familia»: Madre 79 y Semental 312 tienen enlace.
5. Abrir cada progenitor y volver: se conserva el recorrido y se usa la misma ruta de ficha.
6. Comprobar vacío, errores, letra grande y que «Volver a la ficha» no quede bajo la barra de navegación Android.

Los ejemplos son ficticios y no se escriben en Rancho Demo. La consulta real de un animal sin partos no sustituye el caso de aceptación de tres partos.

## Resultados y pendientes

- Compilación debug, APK de pruebas y Kotlin release correctas.
- 132 pruebas unitarias aprobadas, incluidas 31 nuevas de HU-23.
- Lint: 0 errores y 29 advertencias existentes; ninguna apunta a archivos de genealogía.
- Suite instrumentada ejecutada directamente: `OK (46 tests)`, sin fallos; incluye pruebas optativas omitidas cuando no se activan. Las 7 propias de pantalla/navegación HU-23 se ejecutaron y aprobaron (6 de contenido y 1 del grafo real).
- `LiveGenealogyTest`: `OK (2 tests)` contra Render, productor y encargado de Rancho Demo. Ambos leen AIR-2253; el encargado tiene `puede_editar=false`. Se verificaron progenitores desconocidos sin enlace y una cría sin parto asociado. Ese animal tiene **0 partos**, por lo que esta consulta real no prueba el caso de tres partos con bajas.
- Revisión visual manual en el emulador: madre 79 con progenitores desconocido/externo sin botones, grupos de partos con C-102 muerta y C-103 vendida, apertura de C-101 y enlaces a madre 79/semental 312. La ficha de destino sigue siendo la provisional de `main`. Evidencias guardadas fuera del repositorio, sin credenciales.
- El runner de Gradle inicialmente informó `BUILD SUCCESSFUL` aunque su instalador falló por APK ya existente. Se sustituyó por instalación `-r` y runner directo; solo este último se cuenta como prueba instrumentada.

Para cerrar la historia: integrar la ficha HU-20, repetir la navegación desde el inventario completo, comprobar tres partos con bajas en datos de prueba del equipo, verificar aislamiento real con dos ranchos, demostrar al Scrum Master, obtener aprobación e integrar el PR. La HU-32 permanece pendiente del equipo.
