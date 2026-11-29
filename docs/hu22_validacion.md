# HU-22 · Pantalla Dar de baja

Estado al 28 de noviembre de 2026: implementación Android y pruebas locales; pendiente la integración real. Responsable: Marvin (Pepelotomer).

Tarjeta: https://trello.com/c/2QyB4uaP/24-hu-22-pantalla-dar-de-baja-2

## Alcance

Desde Inventario → Ver ficha → Dar de baja, elegir Muerte, Venta o Desecho, fecha, causa y observaciones. El diálogo explica que el registro y los pesajes se conservan. Cancelar no escribe. Confirmar bloquea envíos repetidos y solo vuelve al inventario después de una respuesta válida. El inventario se vuelve a consultar, sin ocultar animales de manera optimista.

La acción se oculta sin permiso de edición y para animales inactivos. Entrar directamente a la ruta tampoco habilita guardar sin permiso. Antes de enviar se recargan permisos, animal y rancho y se comprueba la misma sesión. La API sigue siendo responsable de la autorización definitiva.

Validaciones: motivo obligatorio, fecha válida no futura ni anterior al nacimiento, muerte con causa u observación, causa de hasta 250 caracteres y observaciones de hasta 500. Los límites corresponden al contrato propuesto por HU-21. No se ofrece transferencia. Comprador, precio, etapa y peso son opcionales en HU-21 y no forman parte del formulario mínimo de HU-22.

## Contrato y dependencias

- HU-21: PR https://github.com/eCastilloe/arete-app-ovinos/pull/32, commit consultado `b76b0d9`. Propone `POST /animales/{id}/baja`. Se envían `id` UUID, `tipo`, `fecha` ISO, `causa` y `observaciones` cuando tienen contenido. Solo una respuesta 201 con el mismo UUID, animal, motivo, fecha y situación esperada confirma éxito.
- El 28/11/2026 el OpenAPI público de Render aún no anunciaba una ruta de bajas. No se ejecutaron bajas contra animales reales ni se modificó el backend del compañero.
- HU-20 / PR #17 contiene la ficha completa pendiente de integrar. Esta rama sale de `main` (`95d85f6`), donde la ficha era provisional. Se añade una entrada mínima de folio, rancho, situación y acción, conservando `animal/{animalId}` y el lector. Al integrar HU-20 conservar sus pestañas e incorporar el callback `onDischarge`; no reemplazar la ficha completa por esta entrada mínima.
- HU-14 / PR #33 contiene la selección de rancho pendiente del equipo. Esta rama conserva el comportamiento de `main` (primer rancho asignado), liga el formulario al rancho y la sesión cargados y rechaza respuestas de otro rancho. Antes de integrar ambas ramas, conectar este repositorio al proveedor del rancho activo de HU-14 y comprobar el cambio de rancho. No afirmar soporte multirrancho integrado todavía.
- Cola offline y sincronización pertenecen a otras historias. Si no hay conexión no se simula un guardado real.

## Errores y reintentos

403: permiso retirado; 404: animal o servicio no disponible; 409: baja previa/conflicto. Estos casos exigen actualizar la ficha antes de continuar. 422 permite corregir los datos conservando el borrador. Un timeout, 5xx o respuesta incoherente puede ocurrir después de guardar: no se anuncia éxito ni se repite automáticamente el POST. Se pide consultar de nuevo la ficha. Si ya está inactivo, no permite otra baja.

El UUID se conserva en el estado del formulario. No se presupone que HU-21 tenga reintentos idempotentes: su propuesta devuelve 409 ante duplicados. No se usa DELETE.

## Cómo entender los archivos

1. `AnimalDischarge.kt`: vocabulario y reglas del formulario; por ejemplo, una muerte requiere causa u observación.
2. `AnimalDischargeScreen.kt`: la pantalla en Jetpack Compose, que dibuja controles a partir del estado.
3. `AnimalDischargeViewModel.kt`: recibe los toques, conserva el borrador, valida y controla confirmación, envío y errores.
4. `AnimalDischargeRepository.kt` y `DischargeApiService.kt`: consultan el animal, revisan el contexto y envían la petición HTTP con Retrofit.
5. `DemoAnimalRepository.kt` (solo debug): permite ensayar sin tocar Render. Guarda la baja lógica en el archivo de ejemplo, conservando ficha y último peso.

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

En esta máquina se redirigió el directorio de compilación fuera de OneDrive con un init script local ignorado por Git; ajustar las rutas de APK si se usa esa opción.

- 112 pruebas JVM aprobadas, incluidas 11 nuevas de HU-22: validación, POST/JSON, respuestas inconsistentes, 401/403/404/409/422/500, timeout, permisos/sesión/rancho, persistencia y segunda baja.
- 7 pruebas nuevas en emulador aprobadas: cancelación/confirmación, teclado, ocultación por permiso/situación, ruta directa, respuesta incierta, doble confirmación, texto grande y navegación completa hasta Bajas/Inicio. El caso de navegación restaura los datos de ejemplo y la sesión al terminar.
- Regresión de Android: 44 casos reportados por el runner, 35 ejecutados sin fallos y 9 pruebas de servicios reales omitidas por requerir activación explícita. Tras el ajuste final de estilo se repitieron las 7 pruebas de HU-22, todas aprobadas.
- Compilación debug, APK de pruebas y Kotlin release correctos. Lint: 0 errores y 29 advertencias heredadas; ninguna nueva en HU-22.
- Backend sin modificaciones: `uv run --no-project --python 3.12 --with-requirements requirements-dev.txt python -m pytest -q`: 93 aprobadas y 93 omitidas por requerir infraestructura.
- Capturas locales fuera del repositorio: confirmación, texto grande e inventario de bajas. Son ejemplos ficticios; no se adjuntan credenciales ni datos privados.

## Pendiente antes de cerrar la historia

Integrar/desplegar HU-21 y repetir el flujo con un animal de prueba autorizado: muerte, venta, desecho, consulta posterior de ficha y pesajes, salida de activos, aparición en bajas, segunda baja rechazada, 403 sin edición y 404 para otro rancho. Integrar los puntos de navegación de HU-20 y el contexto activo de HU-14. Después, revisión, aprobación y demostración al Scrum Master. Mantener HU-22 en progreso y el PR como borrador hasta resolverlo.
