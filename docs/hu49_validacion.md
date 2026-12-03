# HU-49 · Generar, guardar y compartir la Sábana

Estado vigente al **02/12/2026**. [Tarjeta de Trello](https://trello.com/c/4EemaGwQ). Referencias: RF-13 y CU-12 del SRS, HU-49 del backlog y pantallas 08/09 de los wireframes.

La integración del [PR #56](https://github.com/eCastilloe/arete-app-ovinos/pull/56) ya está en main: Android y panel consumen HU-48, GET /ranchos/{id}/sabana, que genera el Excel mediante HU-47. Android utiliza el rancho activo de HU-14 y el panel la sesión y el rancho activo de HU-16.

**Base final: main 1a275ab** (incluye HU-25, HU-30, HU-55 y HU-15). Se incorporó sin conflictos y se repitieron compilación, pruebas JVM, Python, JavaScript, instrumentadas HU-49 y exportación real. Las capturas manuales se tomaron antes, sobre e575daf; los archivos productivos de HU-49 no cambiaron al integrar main.

## Comportamiento y correcciones

El formulario filtra por fechas de nacimiento. Ambas fechas vacías significan todas; si se captura una, exige la otra y un intervalo válido. Incluir bajas agrega vendidos, muertos, desechos y transferidos. Android ofrece calendarios, limpiar fechas, Guardar y Compartir; el acceso respeta el permiso de exportación.

- **Android:** conserva el nombre Sabana_<rancho>_<fecha>.xlsx al compartir, sin prefijo UUID; cada exportación ocupa una carpeta aislada. Valida la descarga antes de indicar éxito. Guardar utiliza el selector del sistema; Compartir entrega un content:// con permiso temporal de lectura. Cambiar filtros, sesión o rancho invalida el archivo anterior.
- **Panel:** una sesión vencida devuelve al login en HTML; en JavaScript responde 401 JSON y navega al destino fijo /panel/login. Elimina las cookies de sesión, rancho y CSRF. Un CSRF inválido muestra «Solicitud inválida. Recarga la página.» sin solicitar otra exportación.
- **Contexto:** antes de entregar el archivo, JavaScript consulta GET /panel/sabana/contexto con las cookies actuales. La respuesta contiene solo el hash de contexto, sin JWT y con Cache-Control: no-store. Si cambió la sesión o el rancho, descarta el archivo. No se modificaron las reglas de HU-16, HU-47 ni HU-48.

## Evidencia y revalidación final

| Comprobación | Resultado |
|---|---|
| Suite Python | **456 aprobadas, 255 omitidas**. Las omitidas requieren BD y no acreditan validación local de RLS. El CI del equipo utiliza Postgres 17. |
| JavaScript del panel | **10 aprobadas**: sesión, CSRF, contexto y descarte de descargas. |
| Pruebas JVM | **321 aprobadas**. |
| APK debug y androidTest; compilación Kotlin release | Aprobadas: assembleDebug, assembleDebugAndroidTest y compileReleaseKotlin. |
| Lint | **0 errores, 32 advertencias** en archivos ajenos a esta corrección; ninguna corresponde a Sábana. |
| Emulador API 26 / 2 GB | **15 pruebas deterministas aprobadas** y una prueba real omitida en esa ejecución. Después, la prueba real se activó y **aprobó** por separado. |
| Exportación real mediante la API | Revalidación final: **6 781 bytes**, **24 columnas y 69 animales** (6 780 bytes en la ejecución inicial). |
| Guardar manualmente en Android | Downloads: **6 779 bytes**, ZIP válido, **24 columnas y 69 filas de datos**. Es otra exportación; no se afirma identidad de bytes entre ambos archivos. |
| Compartir manualmente en Android | Abrió el selector con Gmail/Drive y se canceló **sin enviar**. También se revisaron calendario, limpiar fechas y volver a Inicio usando la sesión real. |
| Panel local: sesión vencida | Rutas, plantilla y JS reales con sesión/API simuladas: 401 llevó al login. |
| Panel local: CSRF y contexto | CSRF mostró el mensaje correcto; el cambio simulado de contexto impidió descargar. |
| Panel local: recorrido normal | Mostró «Archivo preparado». **No se confirmó un archivo en disco del navegador.** |

Capturas: [archivo real en Android](evidencia/hu49-20261202/android-archivo-real.png), [selector Compartir](evidencia/hu49-20261202/android-compartir.png), [error CSRF](evidencia/hu49-20261202/panel-csrf.jpg) y [contexto cambiado](evidencia/hu49-20261202/panel-contexto-cambiado.jpg). Los libros exportados con datos reales permanecen fuera del repositorio.

Pruebas dirigidas del panel: api/tests/test_hu49_panel_sabana.py y api/tests/test_sabana_panel.py. Pruebas del script real: api/tests/hu49/form.test.mjs. El host visual local está fuera del repositorio; utiliza sesiones, datos y exportaciones ficticias. No se despliega ni acredita permisos reales.

## Criterios y pendientes

- [x] **App:** genera un Excel real, permite guardarlo y ofrece compartirlo mediante el selector del sistema. Compartir se canceló sin enviar a terceros.
- [x] **Sin conexión:** las pruebas deterministas cubren «La Sábana se genera en línea; inténtalo cuando tengas internet» y el bloqueo de generación.
- [ ] **Panel con rancho activo:** controles y escenarios locales verificados; falta la descarga integrada con cuenta Asociación/Técnico y dos ranchos reales autorizados.

**HU-49 permanece en Code Review: 2 de 3 criterios acreditados.** Faltan esa validación real del panel, la demostración, revisión/aprobación y despliegue. La exportación de 69 animales no sustituye toda la validación de HU-47/HU-48 ni acredita aislamiento RLS entre ranchos.

Sin JavaScript, la descarga comprueba la sesión y el rancho de la petición original, pero no un cambio posterior de cookie en otra pestaña. Con JavaScript queda la carrera residual entre la última comprobación y la entrega. Un archivo descartado puede tener ya su entrada en exportacion_sabana: HU-48 registra cada generación; no conviene repetirla innecesariamente durante las pruebas.

## Repetir las comprobaciones

```text
# Desde api/, con requirements-dev.txt instalado:
python -m pytest -q
node --test tests/hu49/form.test.mjs
# Desde android/, con SDK y JAVA_HOME configurados:
gradlew.bat testDebugUnitTest assembleDebug assembleDebugAndroidTest compileReleaseKotlin lintDebug
# APK y androidTest instaladas en el emulador:
adb shell am instrument -w -e package com.arete.app.sabana com.arete.app.test/androidx.test.runner.AndroidJUnitRunner
```

La prueba real se omite por defecto. Para ejecutarla, seleccionar la clase `com.arete.app.sabana.LiveSabanaTest` y proporcionar por argumentos `liveSabana=true`, `liveSabanaUi=true`, `apiUrl` igual a la API HTTPS configurada, `ranchId` del Rancho Demo autorizado y `productorEmail`/`productorPassword` fuera del código. Los argumentos opcionales `from`, `to` e `includeInactive` se comprueban en el repositorio; el recorrido UI usa calendarios y genera sin filtros. La sesión se cierra al terminar salvo petición explícita `keepSession=true`. No incorporar credenciales, tokens ni libros del rancho al repositorio.
