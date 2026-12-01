# HU-32 · Bitácora y partos esperados del panel

Tarjeta: https://trello.com/c/Zv6wu25H · PR #37.
Revisión del 30/11/2026: incorporado `main` cab2386, que ya contiene HU-16 y HU-31.
Estado: **avance integrado al panel, listo para revisión; HU no terminada**.

## Correcciones de la revisión

- Las vistas ahora están montadas en `app.main`. Usan `panel.sesion_o_salida`,
  `panel.api` y `panel.pagina_con_sesion`; no tienen un segundo login ni selector.
  Las plantillas extienden `base.html` y heredan la cabecera, cookies HttpOnly,
  CSRF del selector/cierre de sesión y rancho autorizado de HU-16.
- Desde Ranchos se llega a **Partos y bitácora**. La lista consulta la API real
  `GET /ranchos/{id}/partos`; cada parto enlaza con su bitácora. Se conservan los
  originales, las crías retiradas, los motivos, aprobadores, fotos y paginación.
- El servidor construye el rancho de cada consulta desde la sesión, no desde
  query strings. Si se cambia de rancho conservando la URL de un parto anterior,
  se rechaza el historial que no coincide. Un 401 limpia la sesión y vuelve al
  login; 403/404/503 no muestran información de la consulta anterior.
- La agenda obtiene su fecha de corte de `datetime.now(ZoneInfo("America/Mexico_City"))`
  **en el servidor**. No usa el reloj del navegador ni una fecha enviada por él.
- HU-37 / PR #30 todavía no está en `main`: la ruta de agenda está preparada,
  pero muestra **servicio todavía no disponible (503)** mientras no exista su
  endpoint. No presenta una lista vacía como si la consulta hubiera funcionado.
- Las fotos se firman mediante HU-05 y solo se incrustan desde el origen HTTPS
  exacto de `SUPABASE_URL`. La CSP de esta pantalla permite ese origen en
  `img-src`, sin comodines. Se mantienen `no-store`, `no-referrer` y escape Jinja.

## Rutas del panel y contratos existentes

| Pantalla | Ruta de panel | Consulta API |
|---|---|---|
| Partos del rancho | `/panel/partos?pagina=1&tamano=20` | `/ranchos/{id}/partos?pagina=N&tamano=M` |
| Bitácora | `/panel/partos/{id}/bitacora?limite=10&desplazamiento=0` | `/partos/{id}/bitacora?limite=N&desplazamiento=M` |
| Agenda semanal | `/panel/partos-esperados` | `/ranchos/{id}/partos-esperados` (HU-37 pendiente) |

Las rutas del panel son HTML, de solo lectura; no agregan operaciones REST ni
migraciones. La API mantiene sus validaciones de permisos y aislamiento RLS.
El panel de HU-16 es exclusivo de la Asociación; que el Productor pueda consultar
la API HU-31 no le concede acceso a este panel. Un rol de Asociación sin permiso
para auditoría sigue recibiendo 403 desde HU-31.

La agenda conserva la alerta de HU-37 y filtra ventanas que intersectan el
intervalo inclusivo desde el corte hasta seis días después (CU-17). No recalcula
gestaciones. Los vencidos anteriores quedan fuera del intervalo; una sección
separada de vencidos fue sugerida por Emmanuel como mejora que no bloquea.

## Pruebas automáticas

Desde `api/`, con Python y `requirements-dev.txt`:

```powershell
python -m pytest tests/test_hu32_panel.py tests/test_hu32_reader.py tests/test_hu32_templates.py -q
python -m pytest -q
```

Resultado local: **67 pruebas de HU-32 aprobadas** (50 anteriores y 17 nuevas
de integración); suite completa **211 aprobadas y 131 omitidas** por requerir BD.
En Windows sin BD se usó `PGCONNECT_TIMEOUT=3` para acotar `/salud`.

Las nuevas pruebas atraviesan el router y layout reales con transporte y contexto
de BD sustituidos. Cubren enlace desde parto, paginación, ausencia/revocación de
sesión, limpieza tras 401, 403/404/500, selector real con CSRF, cambio de rancho,
rechazo del historial anterior, ausencia de HU-37, fecha del servidor antes del
cambio de día en México, CSP/origen de fotos y ausencia de JWT en HTML.
**No acreditan aislamiento RLS, cuentas reales ni despliegue.**

## Revisión visual local

Host de integración con las rutas y cabecera reales, sesión y datos ficticios:

```powershell
python -m uvicorn tests.hu32_panel_preview:app --host 127.0.0.1 --port 8033
```

Entrar en `http://127.0.0.1:8033/fixture/login`. Solo crea cookies locales de
prueba; no consulta BD, Render ni Supabase y no tiene credenciales reales.
Este host **no se importa desde producción ni debe desplegarse**.

1. Partos y bitácora: abrir el historial, revisar Antes/Después, la cría retirada,
   motivos, aprobador y evidencia pendiente. Usar `?limite=1` para paginar.
2. Usar el selector de la cabecera: volver a Partos y comprobar que cambió la
   madre y el historial. Una URL del parto anterior responde 404 en el otro rancho.
3. Agenda: la fecha fija de este fixture es 29/11/2026; muestra cuatro ventanas
   que intersectan 29 nov–5 dic. Este dato fijo no se usa en producción.
4. Añadir `?scenario=unavailable` a la agenda para comprobar el pendiente de API.
   También hay `empty`, `denied`, `error` y `expired` para errores/estados locales.
5. Revisar a 390 px: tablas con desplazamiento horizontal propio y cabecera común.

El host anterior `tests.hu32_preview:app` en puerto 8032 sigue disponible para
revisar las vistas aisladas y la evidencia ilustrada. Ambos son exclusivamente
fixtures de pruebas, sin escrituras reales.

## Pendientes antes de cerrar la HU

- Integrar HU-37 / PR #30 cuando el equipo la termine; volver a actualizar la rama
  y probar agenda con registros reales. Esta entrega no implementa HU-37.
- Probar en Render con una cuenta Técnico: historial de alta extemporánea HU-29,
  evidencia de Supabase (incluida caducidad de firmas), agenda, cambio de rancho,
  sesión revocada y rechazo de otro rancho. Capturas sin tokens.
- Ejecutar pruebas con Neon dev cuando se disponga de ese entorno. No se usaron
  credenciales de BD ni se crearon registros reales durante esta integración.
- Demostración al Scrum Master, aprobación e integración del PR; después validar
  el despliegue. La tarjeta permanece En Progreso y los criterios sin evidencia
  real permanecen pendientes. El PR se publica **listo para revisión**, no Draft.
- HU-40 solapa la agenda: reutilizar esta vista al avanzar esa historia; no se da
  por terminada automáticamente.

## Revisión visual de la integración

En las rutas integradas del host local se comprobó: listado de partos → enlace a
bitácora, originales Antes/Después conservados y cambio con el selector compartido
de HU-16. Al pasar de Los Encinos a La Esperanza dentro de una bitácora, el panel
mostró el rancho nuevo y rechazó el historial anterior sin conservar sus datos en
pantalla. La agenda mostró los folios del rancho seleccionado. Son fixtures
locales identificadas, no una prueba de RLS ni de HU-37 desplegada.
