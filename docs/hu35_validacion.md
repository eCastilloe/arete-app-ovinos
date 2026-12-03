# HU-35 · Confirmar destete

Validación del 3 de diciembre de 2026. [Tarjeta de Trello](https://trello.com/c/QyvylHnV) · [PR #71](https://github.com/eCastilloe/arete-app-ovinos/pull/71).

## Alcance y dependencia

La pantalla permite confirmar el destete de una cría lactante con fecha, peso y destino. Consume `POST /ranchos/{id}/destetes` de HU-33 y reutiliza la cola de HU-42 y los avisos de HU-39. No cambia la API ni la base de datos.

El PR #71 conserva como base `feature/HU-34-pantalla-pesaje` ([PR #65](https://github.com/eCastilloe/arete-app-ovinos/pull/65)). HU-34 debe integrarse primero; después se revisa la base de #71. Se incorporaron su última versión y `main` (`9a54e23`) para probar sobre el código actual del equipo. El workflow `pytest (api)` solo se dispara en PR dirigidos a `main`: la ausencia de ese check en #71, mientras mantiene esta base, **no equivale a CI aprobado**.

## Comportamiento

- El botón de la ficha requiere una cría lactante activa, local al rancho, una sesión real y permiso de captura. El repositorio vuelve a comprobar esas condiciones; la API conserva la autoridad sobre permisos y reglas.
- El peso debe ser mayor que 0 y hasta 200 kg, con máximo dos decimales. Acepta coma o punto. La fecha debe existir, no ser futura ni anterior al nacimiento.
- Destinos: engorda, venta o recría/reemplazo. Recría solo se ofrece para hembras, conforme al contrato de HU-33.
- El doble toque no duplica el envío. El identificador y los campos sobreviven a la recreación del formulario. Un destete pendiente en Room impide volver a capturar esa cría.
- Solo una respuesta 201 con el identificador y la cría esperados confirma el guardado. Un 409 no se presenta como éxito. Los rechazos conservan los campos; cuando el resultado es incierto se exige actualizar antes de volver a intentar.
- Sin red, se encola el mismo identificador y cuerpo. El mensaje dice **“guardado en el celular; se enviará cuando haya señal”**: no afirma que el servidor ya lo aceptó ni que la madre cambió de estado.
- Tras confirmar, regresa a la ficha y la recarga. El aviso de madre en Mantenimiento depende del campo `madre_en_mantenimiento` de la API.
- La notificación lleva la cría y el rancho. Tras iniciar sesión abre su formulario, con ficha e inventario como ruta de regreso. Un aviso de otro rancho muestra una explicación y no cambia de rancho silenciosamente. El formulario revalida la cría y los permisos.
- Al guardar, se elimina esa cría de la copia local de avisos y se cancela su notificación bajo el mismo candado del recorrido de alertas. Se conservan los demás animales y usuarios. Un fallo al limpiar el aviso no convierte un destete guardado en una invitación a reenviarlo.

## Pruebas automatizadas ejecutadas

| Verificación | Resultado |
|---|---|
| `testDebugUnitTest`, suite completa | **398 aprobadas**, 0 fallos, 0 errores, 0 omitidas |
| Reglas de destete | 6 aprobadas |
| Repositorio y respuestas HTTP, permisos, sesión, cola | 12 aprobadas |
| ViewModel: validación, doble toque, restauración, errores, resultado offline | 5 aprobadas |
| Destino de notificación y limpieza de avisos/caché | 4 aprobadas |
| `assembleDebug`, `assembleDebugAndroidTest`, `compileReleaseKotlin` | Correctos |
| Instrumentadas: `AnimalWeaningScreenTest` (5) y `WeaningNotificationIntentTest` (3) | **8 aprobadas en 10.712 s**, emulador API 26 / 2 GB |
| `LiveWeaningTest`, contra la API real en Rancho Demo | **1 aprobada en 4.685 s**; alcance descrito abajo |
| `NotificationSessionNavigationTest` | **1 aprobada en 11.636 s**: aviso real anterior al logout exige login y abre la cría correcta; regreso ficha→inventario y cierre de actividades verificados. |
| `LiveWeaningOfflineTest`, tres ejecuciones del mismo caso | **prepare 1.170 s, capture 0.307 s y verify 0.452 s**, una aprobada por fase; desconexión real y SyncWorker de producción. |
| Consulta final independiente de la API | **25/25 comprobaciones aprobadas**, vínculo del parto, bajas, estado de madre y un único destete/pesaje por cría atendida. |
| `git diff --check` | Correcto |

Las 27 pruebas específicas están incluidas en las 398. La suite JVM, las ocho instrumentadas y `LiveWeaningTest` corresponden a la primera ronda del 3 de diciembre; se conservan sus resultados, **no se presentan como nuevas ejecuciones**. La ampliación añade el test de sesión/notificación, las tres fases offline y la verificación API de 25 puntos. Los tests unitarios de repositorio usan un servidor HTTP de prueba; no acreditan por sí solos la base de datos ni RLS de Render.

Desde `android/`, con `local.properties` local configurado y el SDK instalado:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat testDebugUnitTest assembleDebug assembleDebugAndroidTest compileReleaseKotlin
```

La ejecución de esta entrega usó un init script y una caché de Gradle fuera de OneDrive para evitar bloqueos de archivos. Esas rutas locales y la configuración de API no forman parte del PR.

## Emulador y comprobación real

**Completados en la primera ronda:** ocho pruebas instrumentadas, dos destetes reales automatizados y el destete manual H1 desde su notificación. Los tres destinos se comprobaron en Rancho Demo. El cambio final de la madre se verificó en la respuesta y mediante una consulta posterior a la API, con el alcance de registro inicial descrito abajo. La ampliación añade un parto registrado con una baja y dos destetes, reapertura desde Recientes, entrega del aviso sin sesión y sincronización tras una desconexión real.

Las cinco pruebas de `AnimalWeaningScreenTest` y tres de `WeaningNotificationIntentTest` pasaron en el emulador API 26 / 2 GB: entrada con teclado, destinos por sexo, campos conservados, bloqueo mientras guarda, falta de permiso, datos del Intent y separación de dos notificaciones. El toque real del aviso también se comprobó manualmente con sesión iniciada y la app abierta.

`LiveWeaningTest` pasó contra Render con el lote ficticio `QA-JG-12030031c526` en Rancho Demo:

- M1: engorda, **17.25 kg**. H2: venta, **18.50 kg**.
- Ambas dejaron de ser crías lactantes; se verificaron categoría, destino, fecha y un pesaje de tipo destete por cría.
- Repetir cada solicitud produjo **HTTP 409** y no añadió otro pesaje.
- Al terminar la prueba automatizada, la madre seguía en **Lactancia** y H1 quedó lactante, sin peso de destete, para la comprobación manual siguiente.

La comprobación manual de H1 pasó con el mismo lote:

1. Tras cerrar sesión y volver a entrar, se regeneró el aviso real **“Destete pendiente”** de H1, con 75 días de edad. Tocarlo abrió **Confirmar destete** para H1 en Rancho Demo.
2. Se capturaron **19.25 kg**, fecha **03/12/2026** y **Recría (reemplazo)**. Al confirmar, la app regresó a la ficha y mostró **“Destete confirmado. La madre pasó a Mantenimiento.”** y categoría **Cordera en recría**.
3. La consulta posterior verificó H1 con `categoria=cordera_recria`, `destino=reemplazo`, `ultimo_peso_kg=19.25`; la madre quedó como `categoria=vientre`, `estado_reproductivo=vacia`, que representa Mantenimiento en la interfaz.
4. En el panel de notificaciones desapareció el aviso de H1 y se conservó el aviso de parto de EA. La limpieza afectó solo a la cría atendida.

Los registros originales están fuera del repositorio, en `evidencia-hu35-hu38-20261203/hu35-instrumented.txt`, `hu35-live-results.txt` y `demo_results.json`. No contienen credenciales. Las siguientes capturas sí acompañan este PR:

![Aviso real de destete de H1 junto al aviso de parto de EA](evidencia/hu35-20261203/aviso-destete-real.png)

![Formulario de H1 abierto desde el aviso, con 19.25 kg y destino recría](evidencia/hu35-20261203/destete-desde-aviso.png)

![Ficha de H1 después del destete y aviso de madre en Mantenimiento](evidencia/hu35-20261203/ficha-destetada-real.png)

![Notificación de H1 retirada y aviso de parto de EA conservado](evidencia/hu35-20261203/avisos-tras-destete.png)

### Ampliación: parto registrado, baja y última cría

Se preparó en Rancho Demo el lote ficticio **`QA-HU35-12030338d572`**, con el parto **`e5b9d869-1bda-448f-8d5b-e3cf76d873cc`** del **03/12/2026** y tres crías creadas a través del registro de parto. La consulta final confirmó `parto_origen_id` de las tres crías, su madre, el parto triple bloqueado y el estado persistido después de H2.

1. M1 recibió una **baja de prueba por muerte**, expresamente identificada como ficticia. La API confirmó que la madre seguía en Lactancia y H2 permanecía intacta.
2. H1 se destetó por API con **18.50 kg y engorda**. La verificación posterior mantuvo a la madre en Lactancia mientras quedaba H2.
3. En el emulador se abrió H2 y se confirmó **19.25 kg y recría**. La ficha mostró **“Destete confirmado. La madre pasó a Mantenimiento.”** La consulta independiente verificó a la madre activa, `categoria=vientre` y `estado_reproductivo=vacia`; el inventario muestra ese estado como **“Vacía”**, no con la palabra Mantenimiento. H2 quedó en recría, con un único destete y pesaje de 19.25 kg; el inventario lo redondea a **19.3 kg**. M1 conservó su baja por muerte y no tiene destete ni pesajes.

Este parto y los destetes comparten fecha: las crías tienen **0 días**. Es un fixture técnico para probar el vínculo de parto y la regla de última cría, **no una recomendación de manejo ni una práctica ganadera válida**. La cría independiente OFF, descrita a continuación, tiene 75 días y se usó para las pruebas de aviso y desconexión; ya quedó destetada.

El parto contiene **metadatos de una imagen técnica de prueba**. La solicitud de firma para subirla devolvió **HTTP 500** y la imagen no se subió a Storage. Esto **no acredita una foto completa ni evidencia ganadera real**; el pendiente de almacenamiento se conserva explícito.

La preparación y comprobaciones intermedias están fuera del repositorio, en `evidencia-hu35-cierre-20261203/birth_fixtures.json` y `last_lamb_scenario.json`. El [reporte final de API](evidencia/hu35-cierre-20261203/final_api_verification.json), sin credenciales, acompaña el PR: **25/25 comprobaciones aprobadas**. Conserva los UUID, folios, estados, destetes y pesajes QA para cotejarlos; no sustituye la evidencia de UI ni de desconexión.

![La madre sigue en Lactancia mientras H2 está pendiente](evidencia/hu35-cierre-20261203/madre-lactando-h2-pendiente.png)

![H2 destetada y madre en Mantenimiento](evidencia/hu35-cierre-20261203/h2-confirmada-madre-mantenimiento.png)

### Ampliación: aviso al volver a abrir la app

Con la cría **`QA-HU35-12030338d572-OFF`**, de 75 días y todavía lactante en ese momento, se realizó el recorrido manual siguiente:

1. Retirar Arete con la **X de Recientes**.
2. Tocar su aviso real de destete y comprobar que abre **Confirmar destete** de OFF en Rancho Demo.
3. Volver a la ficha y después al inventario sin guardar un destete.

El recorrido pasó. Acredita reapertura después de retirar la actividad de Recientes; **no se usó force-stop ni se comprobó la muerte del proceso**. Las capturas `arete-retirada-recientes.png`, `aviso-off-real.png` y `aviso-abre-tras-cierre.png` acompañan el PR en `docs/evidencia/hu35-cierre-20261203/`.

![Aviso real abre el formulario correcto después de retirar Arete de Recientes](evidencia/hu35-cierre-20261203/aviso-abre-tras-cierre.png)

`NotificationSessionNavigationTest` **aprobó en 11.636 s**, incluido el cierre de actividades. Capturó el PendingIntent de una notificación real, cerró sesión por la UI, entregó ese PendingIntent anterior y verificó que primero se solicitara login. Después abrió la cría correcta y volvió por ficha e inventario sin destetarla. No equivale a un aviso visible después del logout ni prueba expiración de JWT. `keepSession=true` conservó el login para la prueba siguiente. El [registro final de esta prueba](evidencia/hu35-cierre-20261203/notification-session.txt) acompaña el PR.

### Ampliación: captura sin conexión y sincronización reales

`LiveWeaningOfflineTest` aprobó sus tres fases con OFF:

1. **`prepare`, 1.170 s:** sesión, fixture QA exacto, cola vacía y snapshot del rancho verificados con red.
2. **`capture`, 0.307 s:** se activó modo avión desde la UI del emulador, sin Wi-Fi ni conexión celular. La prueba llamó a `app.weaningRepository` real y obtuvo `SAVED_OFFLINE`. Room conservó una operación pendiente con el UUID y cuerpo previstos; volver a abrir la cría informó el destete pendiente y bloqueó una segunda captura.
3. **`verify`, 0.452 s:** se restauró la conexión desde la UI. El **SyncWorker real** dejó la operación en `synced`, con el mismo `op_id`, UUID y cuerpo. Las consultas posteriores verificaron **19.50 kg, engorda, 03/12/2026 y exactamente un destete/pesaje**. OFF sigue sin madre ni parto asociado.

Identificadores de trazabilidad: operación Room `c3bcc4a8-5bcf-40b8-99e5-29f4ff4f219b`; destete `601f4ea5-da55-4f4b-b9e6-af142d99969f`. La [bitácora offline](evidencia/hu35-cierre-20261203/offline-evidence.txt) y el reporte API final contienen la comprobación. La captura se ejecutó por el repositorio de producción desde una prueba instrumentada: **no se afirma que se rellenara y enviara manualmente el formulario offline**. La red sí se cambió realmente desde el emulador; no se sustituyó el transporte por un fake.

El test persiste su manifiesto entre procesos y permite repetir `verify` sin volver a capturar. La espera del worker tiene un límite de 120 s; una demora de red puede exigir repetir la verificación sin crear un nuevo destete.

Ambos tests nuevos son opt-in. Para reproducirlos se necesita **otro lote QA y una nueva cría hembra lactante activa, de al menos 75 días, sin madre ni pesajes** en Rancho Demo; OFF ya está destetada. No ejecutar otras capturas mientras se valida su cola. Los UUID de la evidencia identifican datos consumidos, no son valores para volver a ejecutar la prueba.

| Prueba / fase | Argumentos de ejecución |
|---|---|
| Comunes | `apiUrl` igual a `BuildConfig.API_BASE_URL`; `ranchId` y `animalId` UUID reales del fixture nuevo; `animalFolio=<fixturePrefix>-OFF`; `fixturePrefix=QA-HU35-<sufijo nuevo de hasta 16 caracteres alfanuméricos o guiones>`; `fixtureMarker=Prueba controlada HU-35; lote <fixturePrefix>. Datos ficticios; no usar para indicadores reales.` |
| `com.arete.app.alerts.NotificationSessionNavigationTest` | `liveNotificationSession=true`, `producerEmail`, `producerPassword` proporcionados localmente y `keepSession=true`. Requiere notificaciones habilitadas y cola vacía. Ejecutar antes de destetar el fixture. |
| `com.arete.app.animal.LiveWeaningOfflineTest`, `phase=prepare` | `liveWeaningOffline=true`, `allowTestWrites=true`, argumentos comunes, `testDate=AAAA-MM-DD` actual en México, `weightKg=19.50`, `destination=engorda`. Red conectada y sesión real de captura. |
| Mismo test, `phase=capture` | Mismos indicadores opt-in, `apiUrl`, `fixturePrefix`, `animalId` y `ranchId`; recupera el resto del manifiesto. Desconectar realmente la red desde la UI antes de ejecutarlo. |
| Mismo test, `phase=verify` | Mismos argumentos que `capture`, con red restaurada. Conserva usuario, rancho y manifiesto; comprueba SyncWorker y GET final. |

Seleccionar solo la clase indicada mediante `android.testInstrumentationRunnerArguments.class` al ejecutar instrumentación. Pasar los demás valores mediante argumentos del runner; no guardar contraseñas ni tokens en archivos rastreados. El test de notificación inicia/cierra sesión mediante UI. El test offline usa la sesión existente y genera una sola vez su UUID de destete en `prepare`.

```powershell
.\gradlew.bat connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.arete.app.animal.AnimalWeaningScreenTest,com.arete.app.alerts.WeaningNotificationIntentTest'
```

Para repetir la revisión, usar un lote nuevo. En `QA-JG-12030031c526`, M1, H2 y H1 ya están destetados. En `QA-HU35-12030338d572`, M1 está de baja y H1, H2 y OFF ya están destetadas.

1. Entrar con una cuenta de prueba autorizada en Rancho Demo. Usar exclusivamente animales ficticios del lote QA de esta validación.
2. Abrir una cría lactante. Probar peso cero, fecha futura y destino vacío: deben aparecer errores sin guardar. Escribir un peso válido; comprobar desplazamiento con teclado y botones accesibles.
3. Confirmar engorda y venta en las primeras dos crías; verificar que la madre siga lactante mientras quede una pendiente. No volver a ejecutar sobre las crías ya consumidas del lote anterior.
4. En una hembra, confirmar recría como última cría pendiente. Verificar el aviso, recarga de ficha y estado real de la madre. Revisar también la combinación de crías destetadas y bajas si se dispone de un fixture dedicado.
5. Tocar una notificación real de destete con la app abierta y cerrada. Debe abrir el formulario de la cría correcta; al volver, debe mostrar ficha e inventario. Repetir tras cerrar sesión: primero debe pedir login. Un aviso antiguo de otro rancho no debe abrir sus datos dentro del rancho activo.
6. En un fixture distinto, cortar la conexión después de cargar la ficha y guardar. Debe indicar pendiente de envío. Reabrir no debe permitir un segundo destete pendiente. Al recuperar señal, verificar aceptación o rechazo de la sincronización y ausencia de pesajes duplicados.

`LiveWeaningTest` es **opt-in**: exige `liveWeaning=true`, `allowTestWrites=true`, la URL exacta de API, credenciales de prueba y los identificadores/marcadores de un lote nuevo `QA-JG-…`. Antes de escribir valida rancho, folios, observaciones, sexo y parentesco de todos sus fixtures. Consume únicamente M1 (engorda) y H2 (venta); deja H1 para la comprobación manual y de notificación. No guarda credenciales en el repositorio ni modifica permisos; restaura la sesión anterior al terminar. Su evidencia se escribe en el directorio externo privado de la app `hu35-live-evidence`.

## Criterios y límites de la evidencia

| Criterio de Trello | Evidencia disponible / pendiente |
|---|---|
| Cría lactante queda destetada con peso y destino | **Verificado en Render:** engorda 17.25 kg, venta 18.50 kg y recría 19.25 kg; cambios persistidos, UI y reglas aprobadas. |
| Todas las crías destetadas o de baja → madre en Mantenimiento | **Verificado también con parto registrado y baja:** M1 de baja, H1 destetada y madre en Lactancia mientras quedaba H2; al destetar H2 el mensaje anuncia Mantenimiento, GET confirma `vacia` y el inventario muestra “Vacía”. API final confirma el `parto_origen_id` de las tres crías y ausencia de duplicados. La foto sigue sin subir a Storage. |
| Abrir el destete desde la notificación (CA-11.4) | **Verificado:** toque real abre H1 y retira solo su aviso al guardar; OFF abre tras retirar la actividad de Recientes. El test de entrega del aviso anterior sin sesión aprobó login, formulario correcto y regreso ficha→inventario. Intent/PendingIntent, parser y caché aprobados. |

**Los tres criterios funcionales de Trello tienen evidencia; esto no completa por sí solo la Definition of Done.** Los fixtures de la primera ronda ejercitan el respaldo por `madre_id`; la segunda confirma también el vínculo a un parto registrado y la combinación de bajas y destetes. La captura/sincronización offline real pasó con el alcance automatizado descrito. Permanecen pendientes la **subida de la foto** (firma HTTP 500), la comprobación real entre dos ranchos y permisos revocados, el recorrido visual del aviso de otro rancho, la aprobación de Emmanuel, la demostración al Scrum Master y la integración de HU-34/HU-35 con los checks correspondientes contra `main`. La reapertura desde Recientes no demuestra muerte del proceso y la entrega del PendingIntent después del logout no equivale a expiración JWT.

HU-35 y HU-38 tocan la infraestructura común de avisos. Al integrarlas deben conservarse ambos métodos de limpieza (`removeWeaning` y `removeBirth`), ambas cancelaciones y una sola instancia compartida de `alertInputCache`.
