# HU-30 · Formularios de corrección y alta extemporánea

Estado: **avance parcial, pendiente de integración**. Base: `main` 95d85f6.
Tarjeta: https://trello.com/c/eBp5ZUpe

## Alcance de esta entrega

Se agregan componentes Jinja/HTML, CSS y JavaScript del panel. Permiten preparar
madre, fecha y entre una y cinco crías, revisar el original, retirar/restaurar
crías originales y adjuntar motivo y foto. El formulario no modifica la copia
original. Retirar una cría solo modifica la propuesta; todavía no anula registros.

El cliente de alta utiliza los contratos existentes de HU-29 y HU-05 mediante
un transporte inyectado. Tras crear el parto solicita firma, sube los mismos
bytes y confirma la evidencia. Si la foto falla, conserva el alta y reintenta
solo la evidencia. No expone ni almacena JWT. No se implementa SQL, migración ni
endpoint de correcciones de HU-28.

**No está montado en `app.main` ni conectado a Render.** La única aplicación
ejecutable de esta entrega es el host de pruebas de `tests.hu30_preview`:
simula respuestas en memoria y muestra un aviso permanente. No sustituye HU-16.
Su cabecera, navegación y catálogo de madres pertenecen exclusivamente al fixture.

## Archivos

- `api/app/templates/panel/hu30/birth_form.html`: formulario reutilizable que hereda `base.html` de HU-16.
- `api/app/static/panel/hu30/form.css`: estilos limitados al componente.
- `api/app/static/panel/hu30/form.mjs`: interacción, foto/hash, mensajes y bloqueo de envío.
- `api/app/static/panel/hu30/domain.mjs`: validación y conversión al JSON de HU-29.
- `api/app/static/panel/hu30/late-birth-service.mjs`: alta y recuperación de la subida de evidencia.
- `api/tests/hu30_preview.py` y `api/tests/fixtures/hu30/`: host local y respuestas simuladas, sin BD ni credenciales.
- `api/tests/hu30/*.test.mjs` y `api/tests/test_hu30_templates.py`: pruebas del contrato, estados y renderizado.

## Cómo probar localmente

Desde `api/`, con Python 3.12 y las dependencias de `requirements-dev.txt`:

```powershell
python -m pytest -q
node --test tests/hu30/*.test.mjs
python -m uvicorn tests.hu30_preview:app --host 127.0.0.1 --port 8030
```

Abrir http://127.0.0.1:8030. Este servidor debe permanecer local; no se despliega.

1. Alta: seleccionar madre, fecha del mes anterior y completar las crías. Sin
   motivo o foto, Guardar sigue deshabilitado. Motivo con espacios y menos de
   diez caracteres tampoco permite guardar. Peso 0 o 15 no es válido.
2. Adjuntar JPG/WebP de hasta 5 MiB. El hash SHA-256 se calcula sobre los bytes
   originales; no se transforma la foto después de preparar sus metadatos.
3. Completar el motivo y guardar: se muestra «Alta extemporánea» y evidencia
   recibida **simuladas**. El formulario queda bloqueado para no duplicar el alta.
4. Escenario «Fallo de foto»: guardar genera evidencia pendiente. «Reintentar
   subir la foto» termina la misma captura sin crear otro parto.
5. «Corrección pendiente»: revisar datos originales; cambiar madre/fecha y
   retirar/restaurar una cría. Los originales siguen visibles. Guardar permanece
   deshabilitado: no hay servicio de correcciones conectado.
6. «Sin permiso»: no aparece formulario ni datos iniciales de crías. Es una
   prueba de presentación con capacidad simulada, **no prueba de autorización real**.

## Resultado local (28 de noviembre de 2026)

- Python: **99 passed, 93 skipped**; seis pruebas nuevas de plantillas incluidas.
  Las omitidas necesitan BD; no se validó RLS ni una cuenta real de Asociación.
- Node: **22 passed**. Incluye errores 401/409/422/timeout, fechas, motivos,
  fotos, crías vivas/muertas, llamadas concurrentes y reintento solo de evidencia.
- Navegador: motivo corto con foto bloquea Guardar; motivo válido lo habilita;
  peso 15 rechazado; alta simulada; fallo/reintento de foto; retirar/restaurar
  cría original; cambio de madre conserva original; vista sin permiso oculta
  formulario. Sin errores ni avisos de JavaScript en los escenarios revisados.
- No se crearon partos, correcciones ni fotos en Render/Neon/Supabase.
- Pruebas Node ejecutadas localmente; el workflow existente ejecuta pytest.

## Integración pendiente

1. **HU-16 / PR #26**: integrar primero el panel base y la cabecera compartida.
   No copiar su login, selector, rutas ni cookies en esta rama. Este PR solo
   agrega archivos nuevos de HU-30 y usa los bloques `title` y `content`.
2. El host autenticado debe obtener `GET /auth/yo`, localizar exactamente el
   rancho activo y comprobar `ranchos[].puede_corregir`. No deducir la capacidad
   del nombre del rol ni de tener acceso a otra asociación. Volver a validar
   el contexto y permisos en el servidor al enviar, con CSRF y cookies HttpOnly.
3. Cargar madres del rancho autorizado desde la API y construir `initial`,
   `mothers`, `today` (fecha del servidor en México), `ranch_name`, `mode`,
   `can_correct` y `correction_available`. Para corregir, conservar la identidad
   y el orden de cada cría original; no inventar campos omitidos por el detalle.
4. Inicializar `mountBirthForm(root, {lateBirthService, saveCorrection})` en el
   host. `createLateBirthService({request, upload})` requiere un adaptador
   autenticado del panel: `request(method,path,body)` resuelve JSON o rechaza
   `{status,body}`. Las rutas puente y su protección deben integrarse con HU-16;
   no están implementadas aquí. `upload(signature,file)` usa el método y los
   encabezados firmados, sin enviar Bearer ni cookies al almacenamiento.
5. CSP del panel: autorizar únicamente el origen concreto del almacenamiento
   para `connect-src` y fotos temporales; `blob:` para vista previa. No ampliar
   a `*`. Comprobar CORS de Supabase con PUT real y errores de confirmación.
6. **HU-28**: falta contrato HTTP para solicitar/aprobar correcciones, incluyendo
   crías anuladas y evidencias. `PUT/PATCH /partos/{id}` están bloqueados y no
   sustituyen ese contrato. Mantener `correction_available=false` y no pasar
   `saveCorrection` hasta integrarlo. La aprobación exige evidencia ya subida
   y aprobador distinto del solicitante, según la tarjeta HU-28.
7. Hacer pruebas reales con cuenta Asociación/Técnico, productor rechazado,
   rancho ajeno rechazado y cambio de rancho mientras hay formulario abierto.
   Solo entonces validar los criterios de permisos/aislamiento y despliegue.

## Límites que siguen pendientes

- Si el servidor guarda el alta pero se pierde su respuesta, se conserva el UUID
  y no se crea automáticamente otro. Falta recuperación verificable del detalle:
  el GET actual omite motivo y hash de la foto. Consultar el registro antes de
  volver a capturar; no presentar ese caso como resuelto.
- El borrador y la foto viven en memoria de esta página. Si se cierra con
  evidencia pendiente, hace falta recuperación desde el detalle al integrarlo.
  El aviso al abandonar ayuda, pero no constituye persistencia.
- Aún no se puede demostrar «Corregido» por una corrección real ni navegar desde
  el listado real del panel. Se validó solo el detalle simulado de alta.
- No hay aprobación, integración a main ni despliegue. La tarjeta debe seguir
  **En proceso**, con el criterio de motivo/foto validado localmente y los otros
  criterios pendientes de integración.
