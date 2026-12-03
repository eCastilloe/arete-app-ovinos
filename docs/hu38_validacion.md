# HU-38 · Empadre y diagnóstico de preñez

Tarjeta: https://trello.com/c/UAcQjfvj · PR: https://github.com/eCastilloe/arete-app-ovinos/pull/74

Continúa el trabajo de JG sobre `main` (`9a54e23`). La app usa la API existente de HU-37; no cambia endpoints, tablas ni permisos del servidor.

## Comportamiento

- En Inicio, una cuenta con permiso de captura puede abrir **Registrar empadre** o **Diagnóstico de preñez**.
- El empadre permite buscar por arete, elegir varias hembras activas del rancho, método MN/IA/TE, semental del rancho o referencia externa y fechas. El rango sólo aplica a MN; no se admiten fechas futuras ni un fin anterior al inicio.
- Al guardar, muestra la ventana **Parto probable** que entregó el servidor para cada hembra. La app no recalcula esa ventana.
- El diagnóstico muestra los empadres en curso. **Gestante** conserva el evento; **Vacía** pide confirmación y lo retira de la lista cuando la API confirma el cierre. Se cancelan sus notificaciones y se retira ese evento de la copia local de avisos para que no reaparezca sin señal. Los avisos de otras hembras, destetes, usuarios o ranchos se conservan.
- La API pone a la hembra vacía en Mantenimiento **salvo que todavía esté en lactancia** (`api/app/routers/reproduccion.py`). El diálogo explica esa excepción; HU-38 respeta la regla del servidor.
- Ambos formularios necesitan internet. HU-37 no recibe un UUID de operación generado por el celular: esta entrega no inventa una cola offline para empadres. Ante una respuesta perdida se pide revisar los diagnósticos antes de repetir la captura.
- Se verifican sesión y rancho antes y después de la red. Una respuesta de otro rancho, duplicada, incompleta o que no confirma el diagnóstico no se anuncia como éxito. Mientras guarda se bloquean los envíos repetidos y la salida de la pantalla.

## Pruebas automatizadas

Desde `android/`, con JDK y SDK instalados:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug assembleDebugAndroidTest compileReleaseKotlin
```

Las suites JVM de HU-38 son `BreedingRulesTest`, `BreedingRepositoryTest` y `BreedingViewModelTest`. Cubren validaciones, cuerpo JSON, permisos, sesiones, respuestas ajenas/incompletas, red, conservación de lo escrito, doble toque y actualización del diagnóstico. `RemoteAlertDataSourceTest.emptyDiagnosisCannotReappearFromOfflineSnapshot` verifica que el aviso cancelado no vuelve con la copia sin conexión y que se conservan los datos de otros usuarios/ranchos.

Las suites instrumentadas son `com.arete.app.breeding.BreedingScreenTest` y `com.arete.app.breeding.DiagnosisScreenTest` (7 casos). Usan datos controlados; no modifican Render. Cubren teclado, búsqueda sin resultados, selección múltiple, MN/IA/TE, semental externo, ventana por hembra, confirmación/cancelación de Vacía, mensajes de error, navegación y controles de al menos 56 dp.

Resultado local del 3 de diciembre de 2026: **387 pruebas JVM aprobadas**, sin fallos, errores ni omitidas. Incluye 40 de empadre/diagnóstico (10 reglas, 24 repositorio, 6 ViewModel) y la regresión de avisos sin conexión. `assembleDebug`, `assembleDebugAndroidTest` y `compileReleaseKotlin` finalizaron correctamente. **Las 7 pruebas instrumentadas aprobaron en 44.519 s en el emulador API 26 / 2 GB**. El recorrido manual contra Render se detalla a continuación.

`lintDebug` también aprobado: 0 errores y 33 advertencias en código/configuración preexistentes, sin advertencias nuevas en los formularios HU-38. La ruta local del SDK se corrigió para escapar el separador de unidad de Windows; ese archivo está ignorado por Git.

## Comprobación con cuenta real

### Resultado del 3 de diciembre de 2026

- **7 pruebas instrumentadas aprobadas en 44.519 s**, en emulador API 26 con 2048 MB de RAM. Usan datos controlados.
- Recorrido manual con Productor en **Rancho Demo**, exclusivamente con el lote ficticio `QA-JG-12030031c526` creado para esta verificación.
- Se buscaron y seleccionaron EA y EB, con el semental SEM. El formulario envió MN del 01/07/2026 al 30/07/2026. Ambas respuestas mostraron **26/11/2026 al 29/12/2026**; una consulta independiente confirmó dos eventos persistidos.
- EA se marcó Gestante. Para EB se probó Cancelar y luego Sí, vacía. Cancelar mantuvo el evento; confirmar lo retiró de la lista. La consulta posterior confirmó `gestante` en EA, `vacia` en EB y sólo EA en partos esperados.
- **1 prueba instrumentada adicional contra Render aprobada en 5.319 s:** `LiveBreedingTest.externalIaAndTePersistAndEmptyCancelsTheirRealNotifications`. Con la misma EB ficticia creó sucesivamente IA y TE con referencia externa, comprobó persistencia y la ventana **26/11/2026 al 30/11/2026**, y cerró ambos eventos como Vacía. Los eventos fueron `8be8dc04-0e9c-4e9e-84f8-908feee59023` (IA) y `c022f2e7-c775-4acb-a14d-198205afca43` (TE).
- `NotificationManager` confirmó la notificación real de cada evento antes del diagnóstico y su ausencia después de Vacía. Los demás avisos se conservaron. También se verificaron el estado `vacia` de EB (Mantenimiento), la ausencia de ambos eventos en partos esperados y el retiro de cada evento de la caché.
- Para comprobar que el aviso no reaparecía, el test hizo fallar únicamente su transporte de prueba con `IOException` y volvió a ejecutar las reglas sobre la copia local. **No se apagó la red del emulador**: API y notificaciones fueron reales; la falta de conexión de ese recorrido fue controlada.
- Una consulta independiente final confirmó cuatro empadres del lote: los dos MN manuales y los IA/TE cerrados por el test. Sólo EA seguía Gestante/en partos esperados; EB quedó Vacía/Mantenimiento.
- El test es opt-in, valida que actúa únicamente sobre EB del lote QA y recibe credenciales por argumentos. Prepara el login desde sesión cerrada, como la UI, sin modificar la autenticación de producción. Un intento previo se detuvo en login antes de crear empadres; no se atribuye a una causa que no quedó demostrada.

Los tres criterios funcionales cuentan ahora con evidencia:

| Criterio | Evidencia |
|---|---|
| Varias hembras muestran su parto probable al guardar | Recorrido manual MN con EA y EB; ventanas en pantalla y dos eventos persistidos. |
| Vacía cancela avisos y vuelve a Mantenimiento | Cancelar/confirmar manual en EB; test IA/TE con notificaciones reales, estado `vacia`, retiro de partos esperados y copia offline sin el evento. Se respeta la excepción de lactancia de HU-37. |
| MN/IA/TE y semental del rancho o externo | MN manual con SEM del rancho; IA y TE reales con referencia externa, más las pruebas Compose de selección y campos. |

![Selección de las dos hembras QA](evidencia/hu38-20261203/seleccion-hembras.png)
![Ventanas reales de las dos hembras](evidencia/hu38-20261203/empadre-real-dos-hembras.png)
![Diagnóstico Gestante](evidencia/hu38-20261203/diagnostico-gestante-real.png)
![Diagnóstico Vacía y retiro de la lista](evidencia/hu38-20261203/diagnostico-vacia-real.png)

### Repetir el recorrido

Usar únicamente animales de prueba del rancho autorizado. No diagnosticar ni empadrar animales existentes del productor por accidente.

1. Entrar con permiso de captura y abrir **Registrar empadre**. Confirmar el nombre del rancho.
2. Seleccionar dos hembras de prueba sin empadre abierto y un semental. Elegir MN y un rango de fechas válido. Guardar una vez: deben aparecer las dos ventanas que devuelve HU-37.
3. Con otras hembras de prueba, comprobar IA y TE con una referencia externa; el fin del rango no aparece.
4. Abrir **Diagnóstico de preñez**. Marcar una como Gestante y verificar que sigue en la lista. Para otra, pulsar Vacía, cancelar primero y luego confirmar: debe salir de la lista.
5. Consultar la ficha de esa hembra: una no lactante queda en Mantenimiento. Verificar los avisos antes/después de Vacía y repetir sin conexión: el evento cerrado no debe reaparecer.
6. Cortar la conexión y usar Actualizar. Debe explicar el error y permitir volver; no presentar una captura como guardada sin confirmación. Recuperar la conexión y consultar la lista antes de repetir un envío de resultado incierto.
7. Con una cuenta sin captura, las acciones no aparecen; cualquier acceso directo debe ser rechazado. El aislamiento real entre ranchos requiere dos ranchos y cuentas autorizadas.

La aprobación de Emmanuel, demostración al Scrum Master, CI del commit final e integración de esta rama siguen pendientes. MN, IA, TE y Gestante/Vacía se verificaron contra la API desplegada. El aislamiento real entre dos ranchos y una cuenta sin captura todavía requieren cuentas/datos autorizados; las pruebas con respuestas controladas no acreditan por sí solas RLS.
