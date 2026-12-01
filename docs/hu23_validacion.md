# HU-23 · Familia de un animal

Implementación Android en Kotlin y Jetpack Compose, integrada con `main` actual (ficha HU-20, rancho activo HU-14, bajas HU-22).
Tarjeta: https://trello.com/c/ajmQ5qwt.

## Alcance

- Una pantalla de familia: madre, semental y crías agrupadas por el ID del parto.
- Cada familiar del rancho abre la ruta existente `AppRoutes.animalDetail(id)`.
- Se conservan las bajas (vendido, muerto, desecho, transferido).
- Un progenitor externo o desconocido se presenta como texto sin enlace, incluso si una referencia externa tiene ID.
- Una cría nacida sin vida, sin ficha, se muestra sin enlace. No se inventa un animal para ella.
- El parentesco registrado sin parto verificable aparece bajo «Crías sin parto vinculado»; no se inventan fechas ni grupos.
- No se crean ni modifican animales, partos, permisos o tablas.

**Integración con HU-20:** «Ver familia» está en la ficha completa (`AnimalDetailScreen`, callback `onGenealogy`, etiqueta `detail-genealogy`). Se muestra también sin permiso de edición, porque la familia es solo de consulta. Al abrir un familiar, su ficha ofrece «Volver a la familia».

## Cómo está organizado

`GenealogyScreen → GenealogyViewModel → GenealogyRepository → Retrofit`.

- `Genealogy.kt`: datos que necesita la pantalla, separados de los JSON de red.
- `GenealogyApiService` y `GenealogyDtos`: consultas y campos ya existentes en HU-24.
- `RemoteGenealogyRepository`: combina HU-17 y HU-24, recorre las páginas y comprueba identidad/rancho antes de publicar una familia completa.
- `SessionGenealogyRepository`: descarta la respuesta si cambió el login, el rancho activo o su visita (`ranchRevision`) durante la consulta.
- `AppContainer.genealogyRepository`: un getter por pantalla, ligado a `activeRanch.scope()` igual que la ficha.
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

La consulta usa el **rancho activo** de HU-14 (`RanchScope`). Si el usuario cambia de rancho mientras carga, la respuesta se descarta y se informa como acceso perdido. Falta verificar el aislamiento real en el servidor con dos ranchos.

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

1. En debug, entrar en modo demo → Inicio → Leer arete. El lector simulado abre la ficha completa de H-4.
2. Tocar «Ver familia»: hembra H-4, datos de ejemplo, madre desconocida y semental externo sin enlace.
3. Desplazarse por tres partos: aparecen C-1 activa, BAJA-02 muerto, BAJA-01 vendida, C-2 activo y una nacida sin vida sin ficha.
4. Abrir C-1 (su ficha ofrece «Volver a la familia») → «Ver familia»: Madre H-4 y Semental 312 tienen enlace.
5. Abrir cada progenitor y volver: se conserva el recorrido y se usa la misma ruta de ficha.

Los familiares de ejemplo son los mismos animales del inventario demo, por eso cada uno abre su ficha.
6. Comprobar vacío, errores, letra grande y que «Volver a la ficha» no quede bajo la barra de navegación Android.

Los ejemplos son ficticios y no se escriben en Rancho Demo. La consulta real de un animal sin partos no sustituye el caso de aceptación de tres partos.

## Resultados y pendientes

- Compilación debug, APK de pruebas y Kotlin release correctas.
- 132 pruebas unitarias aprobadas, incluidas 31 nuevas de HU-23.
- Lint: 0 errores y 29 advertencias existentes; ninguna apunta a archivos de genealogía.
- Suite instrumentada ejecutada directamente: `OK (46 tests)`, sin fallos; incluye pruebas optativas omitidas cuando no se activan. Las 7 propias de pantalla/navegación HU-23 se ejecutaron y aprobaron (6 de contenido y 1 del grafo real).
- `LiveGenealogyTest`: `OK (2 tests)` contra Render, productor y encargado de Rancho Demo. Ambos leen AIR-2253; el encargado tiene `puede_editar=false`. Se verificaron progenitores desconocidos sin enlace y una cría sin parto asociado. Ese animal tiene **0 partos**, por lo que esta consulta real no prueba el caso de tres partos con bajas.
- Revisión visual manual en el emulador (29/11/2026, antes de integrar HU-20): agrupación de partos, bajas, progenitores desconocido/externo sin botones y navegación de ida y vuelta. Evidencias guardadas fuera del repositorio, sin credenciales.
- Tras integrar `main`: la prueba de navegación se adaptó a la ficha completa y los ejemplos al inventario demo; se agregaron pruebas de rancho activo distinto del primero y de cambio de rancho durante la carga. **Hay que volver a correr** la suite unitaria, la instrumentada y lint en el emulador.
- El runner de Gradle inicialmente informó `BUILD SUCCESSFUL` aunque su instalador falló por APK ya existente. Se sustituyó por instalación `-r` y runner directo; solo este último se cuenta como prueba instrumentada.

- Tras integrar `main`, la suite unitaria, la compilación, lint y la suite instrumentada pasaron en verde (01/12/2026).

## Servidor: tres partos con bajas y aislamiento entre dos ranchos

`api/tests/test_hu23_genealogia.py` corre contra la rama dev de Neon (pruebas `@bd`; en CI sin BD se omiten). Crea sus propios datos y repite en Python las reglas de `RemoteGenealogyRepository` sobre los mismos endpoints que usa la app.

```sh
cd api && set -a && . ./.env && set +a && pytest tests/test_hu23_genealogia.py -q
```

Resultado del 01/12/2026: **9 pruebas aprobadas**.

- **Tres partos con bajas:** hembra con tres partos (dos de meses cerrados dados de alta por el técnico, HU-29, y uno del mes en curso), cría vendida, cría muerta, una nacida sin vida sin ficha y una cría con madre registrada sin parto. Los partos salen del más reciente al más antiguo y las bajas conservan madre y semental. El semental ve sus crías por parto, sin nacidos sin vida. El encargado sin permiso de edición obtiene la misma familia.
- **Dos ranchos del mismo productor:** los listados del rancho A no traen animales ni partos del B. Un animal del B consultado con el A activo llega con `rancho_id` del B y se rechaza; con el B activo solo aparece su parto. El encargado del A recibe 403/404 en todo lo del B, un usuario sin ranchos no lee nada y un parto no puede usar un semental de otro rancho.

Sigue sin probarse en el emulador con datos reales del servidor: `LiveGenealogyTest` usa un animal sin partos. La verificación de servidor anterior cubre ese hueco a nivel de API.

Para cerrar la historia: demostrar al Scrum Master, obtener aprobación e integrar el PR. La HU-32 permanece pendiente del equipo.
