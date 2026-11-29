# HU-32 · Bitácora y partos esperados del panel

Tarjeta: https://trello.com/c/Zv6wu25H. Base: `main` 95d85f6.
Estado: **avance local, pendiente de integración con HU-16, HU-31 y HU-37**.

## Alcance

Dos plantillas Jinja/HTML y CSS del panel, con un adaptador Python de lectura:

- Bitácora: antes/después lado a lado, motivo, aprobador, fechas, evidencia y
  paginación. Compara las crías por identidad histórica, conserva la retirada y
  no modifica las instantáneas. Un alta extemporánea puede no tener original.
- Partos esperados: ventanas que intersectan el intervalo inclusivo desde la
  fecha de corte hasta seis días después (siete días, CU-17), en orden de inicio
  y folio. Conserva la alerta enviada por el servidor y añade texto/color.
  No incluye silenciosamente vencidos anteriores ni ventanas futuras fuera del
  intervalo. No recalcula gestaciones, diagnósticos ni alertas.
- Ambas muestran el rancho activo y estados vacíos/errores. La bitácora descarta
  respuestas cuyo rancho o parto no coincidan; no hay caché entre consultas.

**No están montadas en `app.main` ni desplegadas en Render.** La cabecera y los
controles del host de pruebas pertenecen exclusivamente al fixture. No hay un
segundo login, selector de producción, endpoints de escritura ni migraciones.
HU-31 permanece pendiente del equipo; este PR no cambia su rama.

## Archivos

- `api/app/panel/hu32.py`: `PanelReader`, contrato de lectura y presentación.
- `api/app/templates/panel/hu32/`: bitácora, agenda y componentes comunes.
- `api/app/static/panel/hu32/views.css`: estilos limitados a estas vistas.
- `api/tests/hu32_preview.py`, `api/tests/fixtures/hu32/`: host local y ejemplos.
- `api/tests/test_hu32_reader.py`, `test_hu32_templates.py`: pruebas del adaptador
  y del HTML renderizado, con transporte simulado.

## Contratos observados

1. **HU-31 / PR #36**: `GET /partos/{id}/bitacora?limite=N&desplazamiento=M`.
   Respuesta paginada con `rancho_id`, `parto_id`, originales y evidencia.
2. **HU-37 / PR #30**: `GET /ranchos/{id}/partos-esperados`, sin parámetros de
   fecha y sin paginación. Devuelve un array de `evento_id`, `hembra_id`, `folio`,
   `metodo`, `fpp_desde`, `fpp_hasta`, `dias_para_inicio` y `alerta`.
   Ese array no incluye `rancho_id`: la autorización depende del servidor y de
   usar el rancho de la sesión en la ruta, no de un campo inventado del cliente.
3. **HU-05 en main**: `GET /fotos/{id}/url` devuelve `foto_id`, `url`, `vence_en`.
   `url_consulta` de HU-31 es una ruta autenticada, no una imagen. El adaptador
   comprueba la referencia exacta, el ID, el vencimiento y el origen permitido
   antes de presentar la URL temporal. Sin origen configurado no incrusta fotos.

Las referencias de madre/semental/ficha que solo existen como UUID en la
instantánea se muestran como referencias históricas. No se inventan folios ni
se sustituyen por nombres actuales que podrían haber cambiado.

## Probar localmente

Desde `api/`, con Python 3.12 y `requirements-dev.txt`:

```powershell
python -m pytest tests/test_hu32_reader.py tests/test_hu32_templates.py -q
python -m pytest -q
python -m uvicorn tests.hu32_preview:app --host 127.0.0.1 --port 8032
```

Abrir http://127.0.0.1:8032. El host solo debe escuchar en loopback y **no se
despliega**. Fecha de corte fija: 29/11/2026; datos ficticios en memoria, sin BD,
credenciales, Render ni Supabase. La evidencia es una ilustración rotulada.

1. En Bitácora comprobar tres crías antes/dos después, motivo, aprobador,
   fecha y evidencia simulada. La tercera conserva sus datos originales.
2. Revisar la segunda corrección: cambia una observación y la primera permanece.
3. En «Cambiar datos de prueba», elegir una corrección por página. Probar
   Anterior/Siguiente y comprobar que se conserva el rancho seleccionado.
4. En Partos esperados comprobar cuatro filas del 29 de noviembre al 5 de
   diciembre, incluida la ventana que comenzó el 27 de noviembre. Los fixtures
   vencidos el 28 y los que empiezan el 6 de diciembre quedan fuera.
5. Cambiar de Los Encinos a La Esperanza: ambas vistas cambian de contexto y los
   folios de la agenda cambian. Esta prueba es de presentación, no de RLS.
6. Revisar Sin registros, Evidencia pendiente, Sin permiso, Sesión vencida,
   Servicio no disponible y Otro rancho. No quedan tablas anteriores al fallar.
7. En pantalla estrecha las tablas tienen desplazamiento horizontal propio y
   conservan Antes/Después; la página completa no se desborda.

## Integración pendiente

Verificación local del 29/11/2026: **50 pruebas nuevas aprobadas** y suite
completa **143 aprobadas, 93 omitidas** (requieren BD). Navegador: dos cambios,
original preservado, evidencia pendiente, paginación, dos ranchos, lista semanal,
vacíos y errores 401/403/404/503. En ancho de 390 px las tablas desplazan su
contenido sin desbordar la página. No se observaron errores ni advertencias de
JavaScript. En Windows se usó `PGCONNECT_TIMEOUT=3` para acotar `/salud` sin BD.

- **HU-16 / PR #26:** reutilizar `sesion`, `pagina`, `api` y `salida`; el host
  obtiene el rancho autorizado de la sesión en cada solicitud. Construir un
  `ActiveRanch` inmutable y un `PanelReader` por solicitud. El `get_json(path)`
  inyectado hace GET autenticado en servidor, devuelve JSON o lanza `PanelError`
  con mensaje seguro. No pasar JWT a HTML/JavaScript ni tomar el rancho de un
  parámetro sin validarlo. Acordar rutas de las vistas/enlaces de paginación al
  integrarlas; no se han inventado rutas de producción en esta entrega.
- HU-16 actual tiene cabecera/selector dentro de `ranchos.html`, sin include
  común. Integrar la cabecera compartida y el regreso tras cambiar de rancho.
  Un 401 debe seguir el cierre de sesión de HU-16; los mensajes locales son
  solamente ejemplos. Ser miembro de asociación no basta para ver auditoría:
  HU-31 valida Productor/autoridad y puede rechazar Veterinario.
- Mantener `Cache-Control: no-store`, escape Jinja y política de imágenes con
  el origen exacto del almacenamiento, sin comodines. El host de pruebas permite
  solo su origen local; producción debe usar HTTPS del bucket autorizado.
  Las firmas caducan: recargar consulta solicita otra URL. Falta validar con
  evidencia real, incluida caducidad mientras la página permanece abierta.
- **HU-31 y HU-37:** revisar/combinar primero sus PRs; probar contra Neon dev y
  sesiones reales. La fecha de corte debe venir del servidor en México, alineada
  con la zona usada por la vista SQL. HU-37 aún no devuelve fecha de corte/zona.
- Probar selector/cookies, otro rancho, usuario revocado, fotos reales y flujo
  completo de correcciones. Después desplegar y demostrar los criterios.
- **HU-40** solapa la lista semanal: reutilizar esta plantilla al integrar esa
  historia. No se ha movido ni dado por terminada HU-40.

Las pruebas de este PR no demuestran autenticación real, aislamiento RLS ni
despliegue. La tarjeta sigue en proceso hasta completar integración y DoD.
