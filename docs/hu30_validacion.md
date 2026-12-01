# HU-30 · Formularios de corrección y alta extemporánea

Estado: **avance listo para revisión, pendiente de validación real y HU-28**.
Tarjeta: https://trello.com/c/eBp5ZUpe · PR: https://github.com/eCastilloe/arete-app-ovinos/pull/35

## Correcciones del 30 de noviembre de 2026

Se incorporó `origin/main` (`cab2386`), que incluye el panel HU-16 aprobado.
El alta extemporánea ya está montada en la aplicación real, en
`GET /panel/altas-extemporaneas`. Se abre desde «Registrar un parto atrasado» en
Mis ranchos. Extiende `base.html` y usa `panel.pagina_con_sesion`, por lo que hereda
la cabecera y el selector del equipo. No crea otro login ni otras cookies.

- Consulta madres activas del rancho por la API de animales, con paginación.
- Obtiene la sesión con HU-16 y vuelve a comprobar `puede_corregir` del rancho
  activo en `/auth/yo` en cada operación. No deduce permisos del nombre del rol.
- La fecha del formulario viene del servidor (`hoy_jalisco`, México).
- Envía JSON a rutas concretas del panel con CSRF y una referencia al rancho que
  abrió el formulario. Si otra pestaña cambió de rancho, rechaza el envío antes
  de escribir. La ruta de la API se construye con el rancho autorizado del
  servidor, nunca con un rancho proporcionado por el cuerpo del cliente.
- La API HU-29 conserva sus propias validaciones, permisos y transacción.
- Después del alta, el puente de fotos coteja el parto, rancho, corrección y foto
  antes de pedir firma o confirmar. Solo entrega firmas PUT del origen HTTPS
  configurado en `SUPABASE_URL`, con el encabezado `content-type` esperado.
- El navegador sube los mismos bytes y hash comprometidos, sin cookies ni Bearer
  a Storage. Rechaza redirecciones, firmas vencidas y otros orígenes.
- CSP autoriza únicamente `self` y el origen concreto de Supabase para conexión
  e imagen; `blob:` se permite para la vista previa, sin comodines.
- Ante 401 de sesión o API se borran las cookies del panel y se vuelve a su login.
- La marca «Alta extemporánea» aparece en el resultado confirmado. Si falla la
  foto, conserva el parto y permite reintentar únicamente su evidencia.

**Corrección sigue deshabilitada (`correction_available=false`)**: HU-28 todavía
no tiene contrato integrado. No se usa PUT/PATCH de partos bloqueados para evadirlo.

## Archivos principales

- `api/app/routers/panel_hu30.py`: páginas, contexto autorizado y puente acotado.
- `api/app/templates/panel/hu30/birth_form.html`: formulario con cabecera común.
- `api/app/static/panel/hu30/panel-transport.mjs`: CSRF, rutas del panel y PUT firmado.
- `api/app/static/panel/hu30/panel.mjs`: conecta formulario, servicio y transporte.
- `api/app/static/panel/hu30/form.mjs`, `domain.mjs`, `late-birth-service.mjs`:
  validación, foto/hash y reintento de evidencia, conservados de la entrega inicial.
- `api/tests/test_hu30_panel.py`: rutas reales del panel con respuestas API sustituidas.
- `api/tests/hu30_panel_preview.py`: QA local de esas rutas, sin BD ni Storage reales.

## Cómo probar

Desde `api/`, con las dependencias existentes de `requirements-dev.txt`:

```powershell
python -m pytest tests/test_hu30_panel.py tests/test_hu30_templates.py tests/test_hu16_panel.py -q
python -m pytest -q
node --test tests/hu30/*.test.mjs
```

**Resultados locales:** 181 pruebas Python aprobadas y 131 omitidas por requerir
BD. Las 31 nuevas de las rutas HU-30 pasan. Node: 28 aprobadas (6 nuevas del
transporte). El workflow existente ejecuta pytest; Node se ejecutó localmente.

Las pruebas cubren sesión y CSRF, rechazo de usuarios no Asociación, capacidad
revocada, rancho cambiado, fecha del servidor, contrato de alta y evidencia,
fotos de otro parto/rancho, origen firmado distinto, 401/403/404/503 y eliminación
de cookies. **Usan dobles de API/BD: no certifican RLS, Neon ni una cuenta real**.

Para revisar la integración visual sin credenciales ni escritura real:

```powershell
python -m uvicorn tests.hu30_panel_preview:app --host 127.0.0.1 --port 8130
```

Abrir http://127.0.0.1:8130/__preview. Muestra un aviso permanente de API simulada.
Es la cabecera, selector, formulario y rutas reales del panel, con madres ficticias
y respuesta simulada de alta. La firma devuelve 503 a propósito para revisar la
conservación del alta y el reintento; no se envía ninguna foto ni se llama a Neon.
Este host es exclusivo de pruebas y no debe desplegarse.

La revisión aislada de corrección/originales de la entrega inicial sigue disponible:

```powershell
python -m uvicorn tests.hu30_preview:app --host 127.0.0.1 --port 8030
```

Incluye madre, fecha, crías, retirar/restaurar originales, motivo recortado de
10–1000 caracteres, JPG/WebP de hasta 5 MiB y peso opcional mayor que 0 y menor
que 15 kg. Es una simulación local; no acredita una corrección real de HU-28.

Para probar el panel con la API y BD autorizadas por el equipo:

```powershell
python -m uvicorn app.main:app --host 127.0.0.1 --port 8000
```

Entrar en `/panel/login` con una cuenta de Técnico, elegir el rancho de pruebas y
abrir el alta atrasada desde Mis ranchos. Las variables existentes de BD/JWT y
Supabase se configuran fuera de Git; no se incluyen credenciales en esta entrega.

## Pendientes para cerrar la HU

1. Aprobar e integrar el PR; Render despliega `main`, por lo que las nuevas rutas
   aún no están publicadas con solo subir esta rama.
2. Con una cuenta de Técnico y un rancho de prueba autorizados: registrar un alta
   de mes cerrado con foto real, verificar marca y auditoría, PUT/CORS de Supabase,
   productor/encargado rechazados y otro rancho rechazado. Guardar capturas sin tokens.
3. Integrar HU-28 cuando el equipo entregue su contrato para solicitar/aprobar
   correcciones, conservar original, anular crías y demostrar la marca «Corregido».
4. Demostración al Scrum Master y actualización final de criterios en Trello.

El borrador y la foto viven en memoria. Si se cierra la página con evidencia
pendiente, falta recuperación desde un detalle persistente. Si se pierde la
respuesta del POST después de que el servidor guardó, el UUID se conserva, pero
no se recupera automáticamente: el GET actual omite motivo/hash para comparar
la captura completa. Revisar el registro antes de repetirla. No se declara
resuelto ninguno de esos casos.

La tarjeta permanece **En Progreso** y el PR **listo para revisión**, sin afirmar
que los criterios de integración real, despliegue o demostración están completos.

## Revisión visual de la integración

Se observó en el navegador la cabecera compartida, las madres del transporte de
prueba, la validación del formulario y la vista previa de la foto. Guardar quedó
deshabilitado sin foto y habilitado al completar los datos. Una sesión vencida
regresó al login común. El selector de archivos del entorno de revisión se
interrumpió al repetir el ensayo: no se acredita aquí un guardado visual completo
con las rutas nuevas. Alta/firma/reintento siguen cubiertos por las pruebas
automáticas; la validación con Técnico y Supabase reales sigue pendiente.
