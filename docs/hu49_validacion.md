# HU-49 · Formulario para generar, guardar y compartir la Sábana

> **Actualización 01/12/2026 · integración con HU-48 y HU-14.** Esta guía describe la entrega original (#39). Desde la rama `feature/HU-49-sabana-integrada`:
> - **Android:** `RemoteSabanaRepository` descarga `GET /ranchos/{id}/sabana` (HU-48) del **rancho activo** (`ActiveRanchRepository`, HU-14); ya no existe `PendingSabanaRepository` ni se toma el primer rancho de la sesión. Las fechas se eligen con calendario (`DatePickerDialog`), no se escriben. El botón está en Inicio dentro de `RanchActions` (permiso de exportación). `ConnectivityMonitor` ya no exige red "validada".
> - **Panel:** `GET/POST /panel/sabana` monta este formulario con la sesión, el CSRF (`csrf`, cookie `arete_panel_csrf`) y el rancho activo de HU-16; `SabanaPanel` usa `ApiExportService`, que llama a HU-48. Enlace "Generar Sábana" en Ranchos.
> - Las secciones "Alcance y límite" y "Pendientes" de abajo quedan como historial de la primera entrega.

Avance parcial desde `main` (`95d85f6`), en `feature/HU-49-exportacion-sabana`.
Tarjeta: https://trello.com/c/4EemaGwQ.
Referencias: RF-13 y CU-12 de `02_SRS.md`, HU-49 de `04_product_backlog.md` y pantallas 08/09 de `05_wireframes_ui.md`.

## Alcance y límite de esta entrega

Se preparan el formulario Android y el formulario del panel, sus validaciones y el flujo local de entrega de archivos. El filtro corresponde a **fechas de nacimiento**, no a la fecha de exportación. Ambas fechas vacías significan todas; si se indica una, se exige la otra, fechas válidas y orden inicial ≤ final. La opción de bajas incluye vendidos, muertos, desecho y transferidos.

**Todavía no genera una Sábana real.** El OpenAPI de Render y `main`, revisados el 29/11/2026, no publican el contrato de HU-48. No se inventaron método HTTP, ruta, parámetros ni respuesta. El servicio de producción informa «La generación de la Sábana aún no está disponible. Inténtalo más tarde.» y no devuelve un éxito ficticio.

Los archivos `DE_PRUEBA.xlsx` son libros mínimos, identificados dentro del archivo y en la pantalla, sin animales reales. Solo comprueban que se puede entregar un archivo. **No son el Excel oficial de 24 columnas de HU-47**, no prueban cálculos ni fechas de corte y no acreditan CA-13.1 a CA-13.5. No se modifican animales, BD, permisos ni Render.

## Android: Kotlin y Jetpack Compose

El recorrido es `SabanaScreen → SabanaViewModel → SabanaRepository`. `AppContainer` conecta las piezas y `AppRoutes.SABANA` conserva una única ruta.

- `SabanaScreen`: formulario, cabecera del rancho, aviso demo, carga, errores, reintento y acciones explícitas Guardar/Compartir. Contenido desplazable, tamaños de texto del tema, botones ≥56 dp y barra inferior fuera de la navegación del sistema.
- `SabanaViewModel`: valida fechas, evita solicitudes repetidas y descarta resultados tardíos si cambian filtros, sesión, rancho o conectividad durante la generación. Cambiar filtros elimina el archivo anterior. La renovación normal de tokens no cambia la identidad del contexto.
- `ConnectivityMonitor`: observa la red validada de Android. Sin conexión muestra exactamente «La Sábana se genera en línea; inténtalo cuando tengas internet» e impide generar. Un archivo ya preparado puede guardarse o compartirse sin generar otro.
- `PendingSabanaRepository`: conserva la separación con el futuro adaptador de HU-48; hoy informa que el servicio no está disponible. La fábrica de `release` usa siempre este servicio pendiente. La fábrica de `debug` produce el archivo de prueba únicamente con una sesión demo explícita.
- `SabanaFileStore`: comprueba sesión/rancho/permiso antes de entregar el archivo. Guardar usa el selector de documentos del sistema. Compartir usa un `content://` con permiso temporal de lectura, sin permiso de escritura ni acceso general al almacenamiento. El `FileProvider` propio expone solo `cache/sabana-exports/`.
- `SabanaDestination`: abre Guardar o Compartir solo tras una acción del usuario. Una solicitud de guardado en su ViewModel sobrevive a la recreación de Activity; si se pierde el proceso, informa que hay que regenerar. Abrir el selector de aplicaciones **no significa que el archivo se haya enviado**.

El acceso provisional está en **Inicio → Generar Sábana** y se oculta sin `canExport`. El permiso se toma del primer rancho autorizado de la sesión, igual que la base actual de Inventario. HU-14 debe aportar el rancho activo y HU-51 el acceso desde indicadores. Estos controles del cliente no sustituyen la autorización y el aislamiento en el servidor de HU-48.

## Panel: Python, Jinja, HTML, CSS y JavaScript

`api/app/panel/sabana.py` define `SabanaPanel`, el contexto confiable, la petición de filtros y la interfaz `ExportService`. El servicio predeterminado responde que la generación no está disponible.

El host debe proporcionar el contexto autenticado de la sesión en cada consulta. El componente comprueba permiso y contexto antes y después de generar, y rechaza formularios de una sesión/rancho anterior. El campo oculto `context_key` detecta formularios desactualizados; **no autoriza ranchos y no sustituye CSRF**.

`templates/panel/sabana/form.html` y `static/panel/sabana/` contienen la presentación reusable. El JavaScript añade validación, estados de conexión/carga y descarga; el POST también valida fechas, permiso y contexto. Las fechas y textos enviados por el cliente no determinan por sí solos el rancho autorizado.

El host separado `api/tests/hu49_preview.py` sirve ejemplos en localhost, con ranchos A/B, permisos y conexión simulados, cookie de prueba y verificación CSRF. Entrega el archivo en memoria. **No está montado en `app.main`, no usa cuentas reales ni constituye el panel desplegado.** Las rutas `/preview/...` son de prueba y no son un contrato de producción.

## Comandos reproducibles

Desde `android/`, con SDK configurado en `local.properties` ignorado por Git:

```powershell
$env:JAVA_HOME='C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat testDebugUnitTest assembleDebug assembleDebugAndroidTest compileReleaseKotlin lintDebug --console=plain
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w com.arete.app.test/androidx.test.runner.AndroidJUnitRunner
```

Usar el emulador API 26 / 2 GB. Para limitar el runner a HU-49, añadir `-e package com.arete.app.sabana` antes del componente. Si el instalador de Gradle falla aunque aparezca `BUILD SUCCESSFUL`, no contar la suite como ejecutada: comprobar el resultado del runner directo tras instalar con `-r`.

Desde `api/`, con las dependencias existentes de `requirements-dev.txt`:

```powershell
python -m pytest tests/test_sabana_panel.py -q
python -m pytest -q
python -m uvicorn tests.hu49_preview:app --host 127.0.0.1 --port 8049
```

Abrir `http://127.0.0.1:8049/preview/sabana`. Usar los controles de prueba para cambiar A/B, Sin conexión, Sin permiso y Servicio pendiente. No desplegar este host ni usar sus sesiones de ejemplo en producción.

## Resultados verificados el 29/11/2026

| Comprobación | Resultado |
|---|---|
| Gradle: unitarias, APK debug/pruebas y Kotlin release | Correcto; recompilación final tras el ajuste del teclado con código de salida 0 |
| Pruebas JVM | 123 aprobadas, incluidas 22 nuevas de HU-49 |
| Lint debug | 0 errores; 29 advertencias preexistentes |
| Runner instrumentado API 26 / 2 GB | Suite general previa al ajuste del teclado: `OK (49 tests)`. Repetición final de HU-49: `OK (12 tests)` en 13.294 s, tras iniciar el emulador en frío conservando los datos |
| Pytest | 122 aprobadas y 93 omitidas; incluye 29 nuevas del panel |
| Revisión del panel local en navegador | Fechas invertidas, sin conexión, permiso denegado y servicio pendiente comprobados; sin errores ni advertencias en el registro del navegador |
| Descarga local del panel | Archivos de prueba A y B descargados e inspeccionados como ZIP/OOXML. El segundo contiene Rancho B, fechas «Todas» y bajas «No» |
| Android manual: formulario y generación demo | Recorrido Inventario → Inicio → Generar Sábana; fechas 2026-11-01 a 2026-11-30 e incluir bajas; archivo de prueba generado |
| Android manual: Guardar | Selector del sistema → Downloads; confirmación e inspección de los bytes guardados como ZIP: aviso DE PRUEBA, nacimiento 2026-11-01 a 2026-11-30 y bajas `true` |
| Android manual: Compartir | Selector de aplicaciones abrió con Gmail/Drive; se canceló sin enviar el archivo |
| Android manual: sin conexión | API 26 en modo avión: aviso exacto y Generar deshabilitado; conexión restaurada al estado original al terminar |
| Android manual: Done/Listo | Gboard en API 26: después de escribir `2026-11-30` en Hasta con teclado físico, Listo cerró el teclado y ningún campo conservó el foco |

Las pruebas instrumentadas de HU-49 cubren contenido, textos grandes, permiso, conexión, navegación, conservación del archivo tras recrear la Activity, escritura real de bytes y URI compartida de solo lectura. La suite general incluye pruebas optativas que se omiten cuando no se activan; su total no debe presentarse como 49 consultas reales a la API. Las pruebas de BD que necesitan configuración externa siguen omitidas.

La inspección de los archivos de prueba comprueba la entrega y su identificación como ejemplos; no sustituye abrir la Sábana oficial en Excel ni valida las 24 columnas de HU-47. Cambiar entre A y B en el host de prueba tampoco acredita el aislamiento entre ranchos reales del servidor.

### Revisión manual Android y ajuste del teclado

En el emulador se entró en modo demo, se abrió Inventario y después Inicio → Generar Sábana. Se capturó el intervalo de nacimiento del 1 al 30 de noviembre de 2026 y se activó incluir bajas. Tras generar el ejemplo se probó Guardar en Downloads y se observó la confirmación. La inspección de los bytes guardados como ZIP confirmó el aviso DE PRUEBA, ambas fechas y bajas `true`. Compartir abrió el selector con Gmail/Drive y se canceló: no se envió ningún archivo a terceros.

También se activó modo avión en API 26. Se confirmó el mensaje exacto «La Sábana se genera en línea; inténtalo cuando tengas internet» y que Generar quedara deshabilitado. Al terminar se restauró la conexión al estado original.

La acción Done/Listo dirige el foco a un elemento no editable del `Scaffold`, mediante `FocusRequester` y `focusable()`, y solicita ocultar el teclado. Así se evita que el modo de teclado físico vuelva a enfocar el primer campo. La compilación final, las 123 pruebas JVM, lint y la repetición de las 12 pruebas instrumentadas de HU-49 aprobaron. También se comprobó manualmente con Gboard en API 26: se enfocó Hasta, se escribió `2026-11-30` con el teclado físico y, con el teclado en pantalla abierto, se pulsó Listo. El teclado se cerró y ningún campo conservó el foco. La captura local `android-listo-corregido.png` registra el resultado.

Para reproducir las pruebas en una carpeta sincronizada por OneDrive, los bloqueos `AccessDenied` de lint o de archivos KSP pueden requerir dirigir `buildDir` y la caché del proyecto a carpetas temporales con un script de inicio local de Gradle. Esa fue la configuración de verificación local; el script y las evidencias están fuera del repositorio y no se modificó la configuración de compilación del proyecto.

## Pendientes para terminar HU-49

1. **HU-47/Marcos:** generador real de las 24 columnas, reglas de valores vacíos, edad y corte, y archivo oficial de comparación.
2. **HU-48/Marcos:** método/ruta, parámetros de nacimiento y bajas, entrega binaria o URL, MIME, nombre, errores y autorización por rancho. Con ese contrato se implementa el adaptador remoto; el servidor registra la exportación y vuelve a comprobar permisos.
3. **HU-16:** integrar el formulario en el panel autenticado, inyectar sesión/rancho confiables, CSRF y manejo de sesión vencida, conservar `Cache-Control: no-store` y montar sus rutas definitivas.
4. **HU-14:** conectar el rancho activo Android y repetir generación/entrega al cambiar de rancho. Evitar seleccionar otro rancho automáticamente para obtener permiso.
5. **HU-51:** ubicar el acceso en indicadores conforme al wireframe; Inicio es el acceso provisional de esta entrega.
6. Probar con productor, encargado autorizado/no autorizado y dos ranchos reales de prueba: filtros, bajas, contenido y nombre del archivo, revocación y descarga/compartición desde la app y el panel integrado.
7. Completar demostración, revisión/aprobación, integración y despliegue de las piezas correspondientes. La tarjeta permanece En Progreso; HU-23 sigue pendiente del equipo.

El aviso offline puede acreditarse con las pruebas locales. Los criterios de generar/compartir la Sábana real y respetar el rancho activo en el panel integrado quedan pendientes: no deben marcarse completos por descargar el archivo de ejemplo.
