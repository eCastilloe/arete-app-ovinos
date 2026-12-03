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
| `git diff --check` | Correcto |

Las 27 pruebas específicas están incluidas en las 398. Los tests de repositorio usan un servidor HTTP de prueba; no acreditan por sí solos la base de datos ni RLS de Render.

Desde `android/`, con `local.properties` local configurado y el SDK instalado:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat testDebugUnitTest assembleDebug assembleDebugAndroidTest compileReleaseKotlin
```

La ejecución de esta entrega usó un init script y una caché de Gradle fuera de OneDrive para evitar bloqueos de archivos. Esas rutas locales y la configuración de API no forman parte del PR.

## Emulador y comprobación real

**Completados:** ocho pruebas instrumentadas, dos destetes reales automatizados y el destete manual H1 desde su notificación. Los tres destinos se comprobaron en Rancho Demo. El cambio final de la madre se verificó en la respuesta y mediante una consulta posterior a la API, con el alcance de registro inicial descrito abajo.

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

```powershell
.\gradlew.bat connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.arete.app.animal.AnimalWeaningScreenTest,com.arete.app.alerts.WeaningNotificationIntentTest'
```

Para repetir la revisión, usar un lote nuevo: M1, H2 y H1 ya están destetados.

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
| Todas las crías destetadas o de baja → madre en Mantenimiento | **Verificado para el lote de registro inicial:** lactancia mientras quedaba H1 y `vacia`/Mantenimiento al destetarla. La combinación con bajas y la vinculación por `parto_origen_id` a un parto registrado con foto todavía requieren fixtures propios. |
| Abrir el destete desde la notificación (CA-11.4) | **Verificado:** toque real abre H1 y el formulario del rancho correcto; guardar regresa a ficha y retira su aviso conservando el de EA. Intent/PendingIntent, parser y caché también aprobados. |

Los fixtures de **registro inicial con `madre_id`**, sin `parto_origen_id`, ejercitan el respaldo por parentesco de HU-33. No equivalen a un parto registrado con foto y crías enlazadas a ese parto. Tampoco acreditan aislamiento entre dos ranchos, permisos revocados en servidor, aprobación del Scrum Master ni integración en `main`. La pérdida de red y cola se probaron con sustitutos locales; falta su recorrido real completo hasta sincronizar. La apertura con app cerrada o aviso recibido sin sesión y el aviso de otro rancho no se comprobaron visualmente en esta ronda; las pruebas del Intent no sustituyen esos recorridos. Esos puntos deben conservarse pendientes hasta disponer de evidencia correspondiente.

HU-35 y HU-38 tocan la infraestructura común de avisos. Al integrarlas deben conservarse ambos métodos de limpieza (`removeWeaning` y `removeBirth`), ambas cancelaciones y una sola instancia compartida de `alertInputCache`.
