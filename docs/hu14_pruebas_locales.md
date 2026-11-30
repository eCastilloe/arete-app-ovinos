# HU-14 · Selector de rancho activo (app)

Avance del 28 de noviembre de 2026. Rama `feature/HU-14-rancho-activo`, creada desde `main` (`95d85f6`).
Tarjeta: https://trello.com/c/HD4HkFcg/16-hu-14-selector-de-rancho-activo-app-2

## Qué cambia y cómo funciona

1. `/auth/yo` ya devuelve los ranchos autorizados. Se reutiliza ese contrato; no hay endpoints ni permisos nuevos.
2. La sesión guarda el ID del rancho elegido. La selección sobrevive al cierre de la app y a la renovación de tokens; cerrar sesión la elimina. Si el servidor retira ese acceso, se elige el primer rancho autorizado restante, o ninguno.
3. La cabecera muestra el nombre en las pantallas autenticadas. Un productor con un solo rancho no ve el selector. Tampoco aparece para una cuenta con solo membresías de encargado. Productor, `admin` de asociación y técnico con varios ranchos pueden elegir; los nombres se buscan sin distinguir acentos ni mayúsculas.
4. El cambio se confirma con «Usar este rancho». Se comprueba nuevamente `/auth/yo`; sin red o sin acceso se conserva la selección anterior. La app vuelve al Inventario y descarta la navegación, filtros y formularios de la visita anterior. El diálogo avisa sobre cambios sin guardar.
5. Inventario y editor reciben un contexto ligado a esa visita. Una respuesta tardía, incluso después de A → B → A, no se muestra. Un formulario anterior no inicia un guardado en el nuevo rancho. También se comprueba el contexto justo antes de POST/PATCH. Una petición que ya llegó al servidor puede terminar en su rancho original; esto no es una cancelación de transacciones del servidor.
6. Se limpian las notificaciones anteriores y se programa una nueva consulta de avisos. La fuente rechaza datos de otro rancho o de una visita anterior. La fuente real de HU-39 sigue pendiente de su integración con HU-37: en `main` solo existen avisos de demostración y `UnavailableAlertDataSource` para producción.

Está escrito en **Kotlin**. **Jetpack Compose** dibuja el selector; **DataStore** conserva la selección; **Retrofit** consulta la API existente; **WorkManager** vuelve a ejecutar la revisión de avisos. El servidor continúa validando los permisos en cada petición.

## Archivos principales

- `ActiveRanchRepository.kt`: selección autorizada, contexto de cada visita y protección frente a respuestas tardías.
- `RanchWorkspace.kt`: cabecera común, búsqueda, confirmación y reinicio de pantallas al cambiar.
- `AuthSession.kt`, `TokenStorage.kt`, `AuthInterceptor.kt`: persistencia de la selección y conservación durante refresh.
- `AppContainer.kt`, fábricas de inventario/editor: conexión con los repositorios existentes.
- `MainActivity.kt`, `ScopedAlertDataSource.kt`: limpieza y nueva consulta de avisos al cambiar de contexto.

## Pruebas locales

Emulador `Arete_API_26_-_2_GB`: Android API 26 y 2048 MB de RAM.

| Comprobación | Resultado |
|---|---|
| Pruebas unitarias Android | 115 aprobadas; incluye 14 casos de HU-14 |
| Compilación debug, APK de pruebas y Kotlin release | Correctas |
| Lint debug | 0 errores; 29 advertencias preexistentes, ninguna en los archivos nuevos de HU-14 |
| Suite instrumentada | 32 aprobadas y 10 opt-in omitidas; ejecutor: `OK (42 tests)` |
| Render, productor y encargado de un solo rancho | `LiveRanchHeaderTest`: 1 prueba aprobada que recorre ambas cuentas; cabecera, selector oculto, Inventario, Inicio y recreación correctos |
| Selector con tres ranchos ficticios | Búsqueda, acentos, mayúsculas, sin resultados y teclado comprobados |
| Confirmar/cancelar y volver al Inventario | Comprobados; cabecera e inventario usan el destino elegido |
| Fallo de red y reintento | Conserva rancho anterior; permite reintentar |
| Texto al 150 % | Búsqueda, elección y confirmación accesibles |
| Persistencia | DataStore reabierto conserva segundo rancho y revisión; logout borra sesión |
| Seguridad local | ID ajeno, acceso retirado, logout concurrente, cambio de permisos, A → B → A y guardado de formulario anterior rechazados |
| Avisos | Con fuentes ficticias: cancela avisos anteriores, carga los del nuevo rancho y descarta respuestas tardías |
| Backend sin BD real | 93 aprobadas, 93 omitidas por requerir BD/configuración de integración |

Las pruebas multirrancho usan datos ficticios en memoria, sin crear ranchos ni membresías reales. Las capturas se conservan localmente fuera de Git.

### Repetir las pruebas

Desde `android/`, con JDK de Android Studio y `local.properties` configurado:

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:compileReleaseKotlin :app:lintDebug
.\gradlew.bat :app:connectedDebugAndroidTest
```

En este equipo se usa un init script local ignorado para colocar `build/` fuera de OneDrive y evitar sus bloqueos de archivos. No cambia el proyecto ni es un requisito para los demás.

Para repetir solo la parte visual, ejecutar `RanchSelectorTest` desde Android Studio. La prueba abre el selector con Álamo, Brisas y Cerro; son datos ficticios y nunca se envían a Render. `AnimalNavigationTest` comprueba además la navegación real de la app en modo demo.

`LiveRanchHeaderTest` es opt-in: requiere `liveRanch=true`, `apiUrl` idéntica a la compilada y credenciales de productor/encargado en argumentos de ejecución privados. Comprueba cuentas con un solo rancho, Inventario, Inicio y recreación de Activity. No pegar credenciales en Git ni en el PR.

## Pendientes para cerrar la historia

- Una cuenta de pruebas autorizada por el equipo con dos o tres ranchos para demostrar el cambio real, sus inventarios y aislamiento en servidor. Las cuentas actuales de productor/encargado tienen un solo Rancho Demo.
- Integrar la fuente real de avisos de HU-39 con HU-37 y comprobar su recarga entre ranchos. Por eso el criterio conjunto «inventario y alertas se recargan» sigue abierto, aunque la recarga local esté probada.
- Al integrar los PR de HU-20 y HU-12, sus repositorios deben recibir el rancho de `activeRanch.scope()` y descartar vistas/resultados de otra visita. Esas historias aún no están en esta base de `main` y no se duplican aquí.
- Las futuras pantallas de partos, sincronización y Sábana deben consumir el mismo contexto. No se implementan como parte de HU-14.
- Revisión, demostración al Scrum Master e integración a `main`. No marcar la historia como «Hecho» hasta completar estos pendientes.
