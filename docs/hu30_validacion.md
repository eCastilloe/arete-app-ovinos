# HU-30 · Formularios de corrección y alta extemporánea

Actualizado: **2 de diciembre de 2026**. Estado: **integración disponible para revisión; validación real y demostración pendientes**.

Tarjeta: https://trello.com/c/eBp5ZUpe

El alta extemporánea del PR #35 ya está integrada en `main`. Esta segunda entrega parte de `e575daf` e incorpora el formulario de corrección al contrato de HU-28, también integrado. La espera de HU-28 descrita en versiones anteriores de este documento queda resuelta. No se modifican sus reglas, transacciones ni auditoría.

## Comportamiento entregado

Desde **Partos y bitácora**, **Corregir parto** abre los datos actuales. Permite cambiar madre, fecha o crías, consultar los originales, retirar/restaurar crías y revisar un resumen antes de confirmar. Conserva los órdenes originales (por ejemplo, 1, 3 y 5), observaciones y folios de las fichas existentes. El alta atrasada mantiene su formulario en `/panel/altas-extemporaneas`.

- Motivo recortado de 10–1000 caracteres y foto JPEG/WebP de hasta 5 MiB obligatorios. Sin cambios o sin confirmación explícita no permite guardar.
- Cambiar cualquier dato invalida la confirmación previa.
- Solicita la corrección a HU-28, firma/sube/confirma la evidencia y después aplica. Solo muestra **Corregido** con una respuesta aplicada verificada.
- Si falla la foto, conserva la solicitud conocida y consulta su estado antes de continuar. Si se pierde la respuesta de aplicar, recupera el resultado desde la consulta de estado; no repite automáticamente la escritura.
- El resultado enlaza la bitácora existente HU-31/HU-32. Anulación de crías e instantáneas originales siguen a cargo de HU-28.
- El lector de partos incluye ahora `crias[].observaciones` (opcional, valor predeterminado `null`). Es aditivo y evita borrar notas al enviar la propuesta completa de crías. No hay migración de BD.

## Sesión, permisos y rutas

Reutiliza sesión, cookies, login, cabecera y selector de HU-16. El servidor consulta `puede_corregir` en `/auth/yo` para el rancho activo; no confía en el rol mostrado por el navegador. El listado usa el mismo permiso para mostrar el enlace. Cada escritura exige CSRF y el rancho que abrió el formulario. También se coteja el rancho al consultar estado, por si otra pestaña cambió la selección.

Rutas internas del panel (excluidas de OpenAPI igual que las demás páginas):

| Método | Ruta | API existente que consume |
|---|---|---|
| GET | `/panel/correcciones/partos/{parto}` | detalle del parto y madres |
| POST | `/panel/correcciones/partos/{parto}` | `POST /partos/{parto}/correcciones` |
| GET | `/panel/correcciones/{correccion}` | `GET /correcciones/{correccion}` |
| POST | `/panel/correcciones/{correccion}/firma` | `POST /fotos/firma` |
| POST | `/panel/correcciones/{correccion}/fotos/{foto}/confirmar` | `POST /fotos/{foto}/confirmar` |
| POST | `/panel/correcciones/{correccion}/aplicar` | `POST /correcciones/{correccion}/aplicar` |

No hay proxy genérico ni JWT en JavaScript. Se verifican parto, corrección, tipo y foto. Las firmas PUT deben pertenecer al origen HTTPS de `SUPABASE_URL`, con método, MIME e identidad esperados. El navegador sube los bytes cuyo hash se declaró, sin cookies ni Bearer a Storage. La CSP permite solo ese origen, `self` y `blob:` para la vista previa. Un 401 limpia las cookies y vuelve al login común.

## Pruebas automáticas

Con Python 3.12 y `api/requirements-dev.txt`, desde `api/`:

```powershell
# Limita la espera de la BD local ficticia de test_salud; no habilita BD real.
$env:PGCONNECT_TIMEOUT = '2'
python -m pytest -q
node --test tests/hu30/*.test.mjs
```

Resultado final local: **430 Python aprobadas / 197 omitidas**, **51 Node aprobadas**; `git diff --check` correcto. Las 197 omisiones necesitan BD real. Se agregaron 49 pruebas de rutas de corrección y 23 de cliente/transporte. Pasan HU-30, HU-32 y el flujo de alta anterior.

Cobertura: CSRF/sesión, permiso revocado, cambio de rancho, identidad de parto/corrección/foto, madre histórica dada de baja, notas y órdenes conservados, origen firmado distinto, doble envío, resultado desconocido, reintentos y respuestas 401/403/404/409/422/503. La revisión independiente no encontró bloqueos nuevos. **Los dobles de API no certifican Neon/RLS ni Storage.**

La primera ejecución general quedó esperando la conexión de `test_salud` a localhost. Se canceló y se repitió con el límite anterior; esa ejecución terminó en 9.19 segundos. No se cambió código de salud ni de BD. El workflow `pytest (api)` ejecuta Python; las pruebas Node se ejecutaron localmente.

## Revisión visual reproducible

```powershell
python -m uvicorn tests.hu30_correction_preview:app --host 127.0.0.1 --port 8131
```

Abrir `http://127.0.0.1:8131/__preview`. Es el formulario, transporte y rutas reales con API y almacenamiento sustituidos en memoria. El aviso y botón **Usar foto ficticia de prueba** existen solo en este host de `tests/`. No debe desplegarse. No usa BD, cuentas ni fotos reales.

Ensayos observados en navegador:

1. Datos originales visibles; madre, fecha y crías editables. Retirar la tercera cría conserva órdenes 1 y 3. Sin foto o sin confirmar, Guardar sigue deshabilitado.
2. `?scenario=photo-fail`: falla la primera firma; muestra **Corrección pendiente de confirmar**. **Consultar estado y continuar** termina la misma solicitud y muestra **Corregido**, con dos crías.
3. Bitácora: tres → dos crías, Registrado → Corregido; cría 5 retirada con original conservado; nota **Vigilar lactancia** intacta en cría 1.
4. `?scenario=lost-apply`: cambio de madre y fecha; la aplicación se guarda pero su respuesta se pierde. El cliente consulta estado y muestra el resultado. El registro del host contiene un solo POST de solicitud y uno de aplicación.
5. Tras confirmar, cambiar la fecha desmarca la confirmación y bloquea Guardar.
6. Cambiar a Rancho B impide ver la bitácora del A. `?scenario=denied` rechaza el formulario con 403. Esto verifica interfaz y puente con API simulada.
7. Volver al listado muestra **Corregido** y **Corregir parto** para la sesión de prueba con permiso.

Capturas del ensayo local; no acreditan datos reales ni despliegue:

![Corrección confirmada con dos crías, usando API simulada](evidence/hu30/correccion-confirmada.jpg)

![Bitácora simulada con originales y observaciones conservados](evidence/hu30/bitacora-original.jpg)

La bitácora muestra **Foto no disponible** porque el host no simula el GET de URL de lectura de Storage. Sí verifica firma/bytes/hash/confirmación simulados; no se declara probada la visualización de una foto real.

![Cambio de rancho bloquea el historial anterior en el ensayo local](evidence/hu30/rancho-distinto.jpg)

Escenarios adicionales: `apply-fail` e `inactive-mother`. Cada visita a `/__preview` reinicia los datos ficticios. El host anterior de alta (`tests.hu30_panel_preview`) se conserva.

## Límites y pendientes para cerrar la historia

- **Estado pendiente en memoria:** mantener abierta la página hasta confirmar. Cerrar/recargar pierde archivo y contexto. Otra corrección pendiente devuelve `CORRECCION_EN_CURSO`; esta UI no ofrece recuperación persistente ni rechazo de solicitudes anteriores. No adopta/aplica una propuesta ajena automáticamente.
- Si la respuesta de **crear** se pierde antes de conocer el ID, no reenvía: pide consultar el registro. La recuperación automática probada corresponde a una solicitud ya conocida, especialmente a la respuesta de **aplicar**.
- La recuperación histórica del alta atrasada después de cerrar o perder la respuesta del POST no se amplía en esta entrega.
- Faltan aprobación, integración/despliegue por el equipo y cuenta de Técnico con rancho de pruebas autorizado para probar API/Neon/Supabase: corrección con foto real, permisos de productor/encargado, aislamiento de otro rancho, persistencia, marca y bitácora tras volver a entrar.
- Falta demostrar los criterios al Scrum Master. Android no cambia en este PR; esta historia se verifica en el panel web, no en el emulador.

El avance se publica **listo para revisión**, sin fusionarlo ni marcar la HU terminada. Trello refleja los criterios funcionales demostrados localmente; el criterio de acceso real Asociación/Técnico y la DoD siguen pendientes.
