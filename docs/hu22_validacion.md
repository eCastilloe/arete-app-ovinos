# HU-22 · Pantalla Dar de baja

Evidencia de la prueba real sobre animales ficticios: [confirmación](evidence/hu22/confirmacion-real.png), [ficha y peso conservados](evidence/hu22/ficha-peso-conservado.png) e [inventario de bajas](evidence/hu22/bajas-real.png). Las imágenes no contienen credenciales.

Actualizado el 1 de diciembre de 2026 con las pruebas del 30 de noviembre: implementación Android integrada con la ficha y el rancho activo, y bajas reales verificadas sobre animales ficticios de Rancho Demo. Quedan pendientes el aislamiento entre dos ranchos reales, la demostración al Scrum Master y el cierre de la DoD. Responsable: Marvin (Pepelotomer).

Tarjeta: https://trello.com/c/2QyB4uaP/24-hu-22-pantalla-dar-de-baja-2
PR de esta entrega: https://github.com/eCastilloe/arete-app-ovinos/pull/34

## Alcance

Desde Inventario → Ver ficha → Dar de baja, elegir Muerte, Venta o Desecho, fecha, causa y observaciones. El diálogo explica que el registro y los pesajes se conservan. Cancelar no escribe. Confirmar bloquea envíos repetidos y solo vuelve al inventario después de una respuesta válida. El inventario se vuelve a consultar, sin ocultar animales de manera optimista.

La acción se oculta sin permiso de edición y para animales inactivos. Entrar directamente a la ruta tampoco habilita guardar sin permiso. Antes de enviar se recargan permisos, animal y rancho y se comprueba la misma sesión. La API sigue siendo responsable de la autorización definitiva.

Validaciones: motivo obligatorio, fecha válida no futura ni anterior al nacimiento, muerte con causa u observación, causa de hasta 250 caracteres y observaciones de hasta 500. Los límites corresponden al contrato de HU-21 integrado en `main`. No se ofrece transferencia. Comprador, precio, etapa y peso son opcionales en HU-21 y no forman parte del formulario mínimo de HU-22.

## Contrato y dependencias

- Base actualizada: se incorporaron los cambios de Emmanuel hasta `4fc3230` y `origin/main` en `cab2386`, mediante el merge local `ea7ee11`. Las comprobaciones de esta revisión corresponden a esa integración, no a la base inicial `95d85f6`.
- HU-21 / PR #32 ya está en `main` (`d56e10b`) y el OpenAPI de Render confirmó `POST /animales/{id}/baja` el 30/11/2026. Se envían `id` UUID, `tipo`, `fecha` ISO, `causa` y `observaciones` cuando tienen contenido. Solo una respuesta 201 con el mismo UUID, animal, motivo, fecha y situación esperada confirma éxito.
- La navegación utiliza la ficha de HU-20 y conserva `animal/{animalId}`, el lector y el callback `onDischarge`. Ya no depende de la entrada provisional que usaba la entrega inicial.
- El repositorio de bajas está conectado al contexto activo de HU-14. El formulario queda ligado a la sesión y al rancho de su apertura; vuelve a comprobar ese contexto antes de escribir. Las pruebas locales incluyen impedir el envío tras cambiar de rancho. Esto no sustituye la prueba de aislamiento del servidor con dos ranchos reales, todavía pendiente.
- Las bajas reales descritas abajo se ejecutaron únicamente sobre tres animales ficticios nuevos de Rancho Demo. No se modificó la implementación de HU-21 ni ganado existente.
- Cola offline y sincronización pertenecen a otras historias. Si no hay conexión no se simula un guardado real.

## Errores y reintentos

403: permiso retirado; 404: animal o servicio no disponible; 409: baja previa/conflicto. Estos casos exigen actualizar la ficha antes de continuar. 422 permite corregir los datos conservando el borrador. Un timeout, 5xx o respuesta incoherente puede ocurrir después de guardar: no se anuncia éxito ni se repite automáticamente el POST. Se pide consultar de nuevo la ficha. Si ya está inactivo, no permite otra baja.

El UUID se conserva en el estado del formulario. No se presupone que HU-21 tenga reintentos idempotentes: una segunda baja devuelve 409, comprobado también contra Render. No se usa DELETE.

## Cómo entender los archivos

1. `AnimalDischarge.kt`: vocabulario y reglas del formulario; por ejemplo, una muerte requiere causa u observación.
2. `AnimalDischargeScreen.kt`: la pantalla en Jetpack Compose, que dibuja controles a partir del estado.
3. `AnimalDischargeViewModel.kt`: recibe los toques, conserva el borrador, valida y controla confirmación, envío y errores.
4. `AnimalDischargeRepository.kt` y `DischargeApiService.kt`: consultan el animal, revisan el contexto y envían la petición HTTP con Retrofit.
5. `DemoAnimalRepository.kt` (solo debug): permite ensayar sin tocar Render. Guarda la baja lógica en el archivo de ejemplo, conservando ficha y último peso.
6. `LiveAnimalDischargeTest.kt`: prueba instrumentada opcional que crea sus propios animales y pesajes ficticios en Rancho Demo, recorre las tres bajas y consulta la API para comprobar conservación y permisos.

## Prueba manual local

1. Abrir esta rama en VS Code y `android/` en Android Studio. Ejecutar la variante debug en un emulador API 26 / 2 GB RAM.
2. Entrar en modo demo. Agregar un animal ficticio con folio único para no consumir otro ejemplo.
3. En Inventario buscar su folio, abrir Ver ficha y Dar de baja.
4. Elegir Muerte sin causa ni observaciones y revisar: debe pedir ese dato. Probar una fecha imposible, futura o anterior al nacimiento: debe bloquear la confirmación.
5. Escribir una causa y fecha válida. Pulsar Revisar baja: leer la advertencia de conservación. Cancelar: el animal debe seguir activo.
6. Confirmar. Se vuelve al inventario; buscar el folio entre activos no debe encontrarlo. En Ver bajas sí debe aparecer con su situación. Abrir su ficha: no debe ofrecer otra baja.
7. Repetir con Venta y Desecho sobre otros animales ficticios. Probar teclado, texto grande y volver a Inicio.

## Comprobación automatizada

Desde `android/`:

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:compileReleaseKotlin :app:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class com.arete.app.animal.AnimalDischargeScreenTest,com.arete.app.animal.AnimalDischargeNavigationTest com.arete.app.test/androidx.test.runner.AndroidJUnitRunner
```

En esta máquina se redirigió el directorio de compilación fuera de OneDrive con un init script local, no versionado. Para esta revisión los APK y resultados quedaron en `%LOCALAPPDATA%/Temp/arete-hu22-revision-20261130/app`; ajustar las rutas de instalación si se usa esa opción.

### Resultados de la revisión del 30/11/2026

| Comprobación | Resultado |
|---|---|
| Pruebas JVM tras actualizar la rama | **174 aprobadas, 0 fallos** |
| Compilación debug, APK de pruebas y Kotlin release | Correctas |
| Lint debug | **0 errores y 29 advertencias preexistentes** |
| Regresión seleccionada en emulador API 26 / 2 GB | **19 pruebas aprobadas** |
| `LiveAnimalDischargeTest` contra Render | **1 prueba aprobada**, con los tres recorridos completos; **38.627 s** |

La suite local cubre validación, contrato HTTP, errores, permisos, cambio de sesión/rancho, confirmación, navegación y conservación. La prueba real es una ejecución optativa separada; no deben presentarse las 19 pruebas de regresión como 19 operaciones reales contra Render.

### Bajas reales sobre datos ficticios

Ejecución `b0502e0a`, 30/11/2026, exclusivamente en Rancho Demo:

| Animal creado para esta ejecución | Baja | Pesaje de control conservado |
|---|---|---|
| `PRUEBA-HU22-b0502e0a-1` | Muerte | 41.0 kg |
| `PRUEBA-HU22-b0502e0a-2` | Venta | 42.0 kg |
| `PRUEBA-HU22-b0502e0a-3` | Desecho | 43.0 kg |

Para cada animal se comprobó en el emulador: abrir la ficha, completar la baja, cancelar sin cambiar su situación ni su pesaje, volver a confirmar, desaparecer de Activos, aparecer en Bajas, abrir la ficha con el mismo peso y volver a Inicio. Las consultas posteriores a la API conservaron la identidad de la ficha y el historial de pesajes. Una segunda baja respondió **409** y tampoco alteró el historial.

Con el Encargado sin edición se comprobó **403 real** al intentar dar de baja uno de estos animales todavía activo. Su situación permaneció intacta y la ficha ocultó tanto Editar como Dar de baja. La prueba no cambió membresías ni permisos. Tampoco borró animales físicamente.

El informe `results-b0502e0a.txt` registra todos esos pasos como `PASS` y termina con `COMPLETE`. Capturas e informe se conservaron fuera del repositorio, en `evidencia-correcciones-20261130/hu22-live-evidence` del espacio de trabajo, sin credenciales ni tokens. La sesión local anterior del emulador se restaura al terminar.

### Repetir la prueba real de forma explícita

La clase es `com.arete.app.animal.LiveAnimalDischargeTest`. Por defecto se omite; requiere estos argumentos del runner instrumentado:

| Argumento | Valor o condición |
|---|---|
| `liveAnimalDischarge` | `true` |
| `allowTestWrites` | `true`: autoriza crear tres animales ficticios nuevos, tres pesajes y sus bajas lógicas |
| `apiUrl` | `<URL_HTTPS_DE_PRUEBA_CON_BARRA_FINAL>`, idéntica a `BuildConfig.API_BASE_URL` |
| `ranchId` | `<UUID_DE_RANCHO_DEMO>` |
| `testDate` | `<AAAA-MM-DD>`, fecha válida y no futura; en esta ejecución fue `2026-11-30` |
| `producerEmail`, `producerPassword` | Credenciales de prueba del Productor, suministradas solo en ejecución |
| `workerEmail`, `workerPassword` | Credenciales de prueba del Encargado sin edición, suministradas solo en ejecución |

El comando base, al que el ejecutor local añade los argumentos anteriores de forma segura, es:

```powershell
adb shell am instrument -w -e class com.arete.app.animal.LiveAnimalDischargeTest com.arete.app.test/androidx.test.runner.AndroidJUnitRunner
```

No guardar valores de credenciales en este documento, archivos versionados, capturas o salidas compartidas. La prueba exige variante debug, URL HTTPS coincidente, UUID explícito y nombre **Rancho Demo**, además de verificar los permisos de ambas cuentas antes de crear datos. Cada repetición crea una nueva terna de animales identificados con `PRUEBA-HU22-`; no reutiliza ni modifica ganado existente.

## Pendiente antes de cerrar la historia

- **Aislamiento real entre dos ranchos:** falta un segundo rancho/cuenta de prueba autorizado para verificar el 404 sobre un animal existente ajeno. Un UUID inexistente o una respuesta simulada no acreditan este criterio. El informe de la ejecución lo declara expresamente como no probado.
- **Neon de desarrollo:** no hay un `.env` de Neon dev configurado en este espacio; no se atribuyen a esta revisión pruebas directas de SQL/RLS. Las verificaciones reales descritas sí recorrieron la API desplegada de Render, pero solo con Rancho Demo.
- Completar la demostración al Scrum Master, revisión/aprobación e integración del PR. La tarjeta permanece **En progreso** hasta cerrar los criterios y la DoD.

El avance se publica en el **mismo PR #34, listo para revisión**, con solicitud a **Emmanuel Castillo (`eCastilloe`)**. Las dependencias o pruebas pendientes se documentan; no son motivo para dejarlo en borrador. Al entregar correcciones se vuelve a solicitar revisión cuando corresponda, sin duplicar una solicitud ya pendiente. Estar listo para revisión no significa que la HU esté terminada ni autoriza fusionarla.
