# HU-32 · Bitácora y partos esperados del panel

Tarjeta: https://trello.com/c/Zv6wu25H · entrega original: PR #37.

## Estado al 2 de diciembre de 2026

La entrega original fue aprobada e integrada por el equipo. HU-16, HU-31 y
HU-37 ya están en `main`; la agenda utiliza el endpoint integrado de reproducción.
Esta corrección parte de `main` **9a54e23** y atiende la mejora que Emmanuel dejó
en #37: mostrar por separado los **vencidos sin parto**. Se entrega para revisión;
no acredita por sí misma una demostración ni el despliegue de esta mejora.

## Comportamiento de la corrección

- La semana conserva el intervalo inclusivo `[hoy, hoy + 6 días]`, la intersección
  de ventanas y el orden por inicio, folio e identificador.
- Vencidos: solo eventos con `alerta = vencido_sin_parto` y `fpp_hasta` anterior
  a hoy. Orden por final de ventana, folio e identificador, del más antiguo al
  más reciente. No se recalculan gestaciones ni se inventan alertas por fecha.
- Cada sección tiene contador y estado vacío. La semana vacía no oculta los
  vencidos. Las tablas muestran folio, ventana, método y alerta con texto y color.
- La fecha sale del servidor en `America/Mexico_City`. Una sola consulta usa el
  rancho autorizado de la sesión. Cambiar de rancho sustituye ambas listas;
  un 401 cierra la sesión y los errores no conservan datos de la consulta anterior.
- HU-37 conserva la selección de eventos en curso/hembras activas y permisos.
  No cambian API, SQL, migraciones, animales ni notificaciones.
- La tabla compartida conserva escape de Jinja, encabezados `scope`, nombres
  distintos de regiones, foco por teclado y desplazamiento horizontal propio.

**Trazabilidad:** CA-21.5 describe una notificación diaria Android. Esta sección
ayuda al seguimiento en el panel, pero no acredita ni sustituye HU-39.
La agenda semanal de HU-40 se reutiliza y conserva su alcance.

## Rutas y contratos

| Pantalla | Ruta de panel | Consulta API existente |
|---|---|---|
| Partos del rancho | `/panel/partos?pagina=1&tamano=20` | `/ranchos/{id}/partos?pagina=N&tamano=M` |
| Bitácora | `/panel/partos/{id}/bitacora?limite=10&desplazamiento=0` | `/partos/{id}/bitacora?limite=N&desplazamiento=M` |
| Semana y vencidos | `/panel/partos-esperados` | `/ranchos/{id}/partos-esperados` |

Las vistas usan `panel.sesion_o_salida`, `panel.api`, `panel.pagina_con_sesion`
y cabecera/selector de HU-16, sin un segundo login. La bitácora conserva originales,
crías retiradas, motivo, aprobador, fechas y evidencia firmada HU-05. La CSP solo
permite el origen HTTPS exacto de `SUPABASE_URL` para fotos. Se conservan cookies
HttpOnly, CSRF del selector, `no-store` y `no-referrer`. Un Productor autorizado
para la API no obtiene por ello acceso al panel de la Asociación. El historial
sigue rechazando un parto de otro rancho.

## Pruebas automáticas

Desde `api/`, con `requirements-dev.txt` instalados:

```powershell
python -m pytest tests/test_hu32_reader.py tests/test_hu32_panel.py tests/test_hu32_templates.py -q
python -m pytest -q
```

Resultados locales:

- **78 pruebas HU-32 aprobadas**, incluidas 10 regresiones nuevas.
- **466 aprobadas y 255 omitidas** en la suite completa. Las omitidas requieren
  PostgreSQL y no equivalen a comprobaciones realizadas localmente.
- `git diff --check` sin errores. Sin cambios Android que requieran compilar.

Casos: límite ayer/hoy, siete días inclusivos, orden de vencidos, payload intacto,
una consulta por rancho, alerta desconocida, semana vacía con vencidos, ambas
listas vacías, cambio de rancho, 401/403/503, ausencia de JWT y escape de HTML.
Las pruebas del panel sustituyen transporte/contexto de BD: no demuestran por
sí solas RLS ni acceso con una cuenta real de Técnico.

## Revisión visual reproducible

```powershell
python -m uvicorn tests.hu32_panel_preview:app --host 127.0.0.1 --port 8132
```

Abrir `http://127.0.0.1:8132/fixture/login` y **Partos esperados**. El host usa
rutas, plantillas y selector reales con sesión/datos ficticios. No consulta Render,
Neon ni Supabase y no debe importarse desde producción. La fecha fija de prueba
es **29/11/2026**, ajena al reloj de producción.

Comprobado en navegador:

1. Los Encinos: cuatro eventos de 29 nov–5 dic y folio 122 vencido (terminó el
   28 nov). Los futuros 120 y 121 no aparecen.
2. Selector a La Esperanza: cambian ambas listas a sus folios, incluido E-222.
3. `?scenario=only-overdue`: semana vacía, vencido visible. `only-week`: semana
   presente y mensaje sin vencidos. `empty`: ambas listas vacías.
4. `denied`: aviso sin datos anteriores. `expired`: regreso al login.
   También existen los escenarios `error` y `unavailable`.
5. A **390 px**, la página mide 390 px y la tabla se desplaza en su región
   (324 px visibles / 720 px de tabla). Foco y flecha derecha comprobados.

Capturas de datos ficticios:

- [Agenda y vencidos](evidencia/hu32-vencidos-20261202/agenda-y-vencidos.jpg).
- [Semana vacía y otro rancho](evidencia/hu32-vencidos-20261202/solo-vencidos-otro-rancho.jpg).
- [Pantalla de 390 px](evidencia/hu32-vencidos-20261202/vencidos-movil.jpg).

## Pendiente del equipo

- Aprobación del nuevo PR, integración y despliegue de esta mejora.
- Demostración en Render con Asociación/Técnico y dos ranchos autorizados:
  agenda/vencidos, cambio de rancho y acceso ajeno rechazado.
- Confirmar evidencia pendiente de bitácora y fotos reales descrita en #37.
  Esta corrección no vuelve a declarar cumplidas esas pruebas históricas.

El PR estará **listo para revisión**, con Emmanuel solicitado. HU-32 queda en
Code Review por esta mejora; conserva los criterios de la entrega original que
el equipo ya marcó. Se documenta la revisión integrada pendiente, sin implementar
historias de otros compañeros.
