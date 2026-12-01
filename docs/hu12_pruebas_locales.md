# HU-12 — Mi equipo: integración y pruebas

Revisión del 28 de noviembre de 2026. [PR #18](https://github.com/eCastilloe/arete-app-ovinos/pull/18) · [Trello HU-12](https://trello.com/c/Z1j2bStT).

## Contexto y estado

Se aplicaron las correcciones de Emmanuel del 26/11 y el contrato desplegado de HU-11. Se incorporaron la rama actual de HU-20 (0e75107) y main (95d85f6), conservando el login, la renovación de sesión, las fichas reales y Leer arete. HU-19 ya está integrada. Este PR sigue basado en codex/HU-20-detalle hasta integrar #17; entonces corresponde cambiar su base a main.

El código de Mi equipo está conectado a la API en debug y release. El PR permanece en borrador: la consulta real y la denegación al encargado están probadas; falta el ciclo de escritura con una cuenta desechable y la demostración/revisión del equipo. No se considera HU-12 terminada.

## Qué se corrigió

- Lectura implícita para un encargado activo. Solo hay casillas Captura, Edición y Exportación; Captura comienza encendida al agregar.
- Revocar acceso pide confirmación y envía PATCH con activo=false. Se conserva la persona y su historial, y la lista muestra Acceso revocado.
- TeamApiService y RemoteTeamRepository usan GET/POST /ranchos/{rancho_id}/encargados y PATCH /ranchos/{rancho_id}/encargados/{usuario_id}.
- El alta envía nombre, email, password y los tres permisos. El cambio de permisos no envía activo, contraseña ni campos nulos; la revocación envía únicamente activo=false.
- Validación según API: nombre de 2–80 caracteres, correo válido hasta 120, contraseña de 8–128. Se normalizan espacios exteriores del nombre/correo y mayúsculas del correo. Un 409 con campo=email aparece junto al correo; los 422 de campos también se muestran en el formulario.
- Se retiraron version, expectedVersion y TeamConflictException del equipo. La versión de animales continúa intacta.
- Roles, rancho y permisos reales proceden de AuthSession y /auth/yo. Cada operación del equipo vuelve a validar el perfil. Se rechazan respuestas tardías si cambió la cuenta o el rancho.
- La demo usa isDemo, nunca compara el token con una cadena. Ver como y la persistencia ficticia solo existen en debug; la versión release usa la API.
- El formulario conserva datos no secretos al recrearse con la misma cuenta/rancho; descarta un borrador de otra cuenta. La contraseña nunca va al estado guardado, a los registros ni al archivo demo.
- Inicio conserva Leer arete, permite desplazamiento y muestra Mi equipo solo al productor. Las acciones compartidas de captura/exportación siguen la sesión; las pantallas de esas historias aún deben integrarse.

## Cómo está organizado

Kotlin define los modelos, validaciones y llamadas. Jetpack Compose dibuja la pantalla. TeamViewModel mantiene el formulario y transforma los resultados en mensajes. RemoteTeamRepository consulta el servidor a través de Retrofit y reutiliza el cliente autenticado y la renovación de HU-08. No se cambió el backend para adaptar la pantalla.

La selección actual de rancho sigue usando el primer rancho autorizado, igual que Inventario; el selector de rancho activo pertenece a HU-14.

## Verificación local

Configuración local ignorada por Git: SDK de Android, JDK incluido con Android Studio y API_BASE_URL de Render. Emulador Arete_API_26_-_2_GB, API 26, 2048 MB. Las compilaciones se dirigieron a una carpeta temporal para evitar bloqueos de archivos de OneDrive.

- Compilación debug, APK de pruebas y Kotlin release correctos.
- 144 pruebas unitarias aprobadas: 26 propias de equipo (14 demo/modelo y 12 de contrato HTTP/sesión), más la suite existente.
- Android Lint: 0 errores y 29 advertencias heredadas; retiradas las dos advertencias de TeamViewModel.
- Suite inicial de pantallas: 48 aprobadas y 13 casos opt-in omitidos. La repetición final de las clases afectadas terminó OK (24 tests): 13 de HU-12 y 11 de edición de fichas. Una repetición intermedia agotó la espera de Compose en un selector de fichas; se detuvo ese proceso y ambas clases pasaron completas con procesos nuevos. Cubre alta demo, persistencia de permisos, correo duplicado, longitud de contraseña, confirmación/revocación, descarte, teclado, texto al 150 %, contraseña no persistida y borradores aislados por cuenta.
- Backend tras incorporar main: 101 aprobadas y 93 omitidas por condiciones/BD; las omitidas NO cuentan como validaciones de Neon/RLS.

Las pruebas unitarias de RemoteTeamRepository pasan por Retrofit/OkHttp con respuestas controladas: verifican rutas y JSON reales, 409/422/403/404/500, cambios de sesión/rancho y la elección de demo. No son escrituras contra Render.

## Verificación real en Render

LiveTeamTest ejecutado en el emulador: 2 pruebas aprobadas.

1. Productor: inicia sesión, recibe el rancho desde /auth/yo, consulta encargados reales, abre Mi equipo y el formulario con tres permisos. Captura empieza marcada; no aparece Lectura ni Ver como. Regresa a Inicio y conserva Leer arete.
2. Encargado: inicia sesión, puede consultar Inventario, no ve Mi equipo ni Ver como. El repositorio rechaza la administración. Además un GET autenticado directo al endpoint de encargados devuelve HTTP 403, comprobando la prohibición del servidor y no solo la ocultación del botón.

Estas pruebas solo consultan datos del rancho; no crean usuarios ni cambian permisos compartidos. El 403 comprobado corresponde a administrar encargados, NO a capturar un pesaje después de revocar Captura.

Las capturas de esta ejecución se conservan únicamente en el equipo local y no forman parte del PR.

## Pruebas reproducibles

Desde android, con JAVA_HOME apuntando al JDK de Android Studio:

~~~powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:compileReleaseKotlin :app:lintDebug
.\gradlew.bat :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.arete.app.team.TeamScreenTest
~~~

LiveTeamTest es opt-in: requiere liveTeam=true, apiUrl, ranchId, producerEmail/producerPassword y workerEmail/workerPassword como argumentos de instrumentación. Los valores se suministran en ejecución; no se guardan en el repositorio. Sin esos argumentos se omite.

## Pendientes para cerrar la historia

- Con un encargado desechable acordado para las pruebas: crear desde la app y comprobar su login; cambiar permisos y comprobar persistencia tras recarga y en su sesión; revocar y comprobar denegación en la siguiente petición.
- Comprobar HTTP 403 de una operación real de captura con Captura retirada, y aislamiento frente a otro rancho autorizado de prueba. La denegación de GET encargados no sustituye estos casos.
- Conectar/probar los recorridos completos de parto, pesaje y exportación cuando sus pantallas se integren; el componente de botones ya cuenta con pruebas.
- Integrar #17, cambiar base a main, completar CI, aprobación y demostración a un Scrum Master. Mantener la tarjeta en Code Review hasta la entrega completa.

Emmanuel coordina las dependencias y el escenario compartido de prueba. Este trabajo no solicita revisores ni asigna tareas a otras personas.
