# HU-31 · Consulta de auditoría de partos

Implementa RF-19 y prepara los datos que mostrará el panel de HU-32. Esta historia
agrega la consulta de solo lectura; no agrega pantallas ni el flujo de corrección
de HU-28. Reutiliza las instantáneas de `correccion` creadas por las funciones SQL
existentes, también utilizadas por el alta extemporánea HU-29.

## Contrato propuesto en este PR

`GET /partos/{parto_id}/bitacora?limite=50&desplazamiento=0`

Requiere `Authorization: Bearer <access_token>`. El rancho se obtiene del parto;
no se acepta un rancho del cliente para autorizar la lectura. La ruta sigue la
consulta existente `GET /partos/{parto_id}`. El contrato está documentado en
OpenAPI (`/docs`) para revisión del equipo antes de integrarlo al panel.

- `limite`: de 1 a 200; predeterminado 50.
- `desplazamiento`: desde 0; predeterminado 0.
- Respuesta: `parto_id`, `rancho_id`, `total`, `limite`, `desplazamiento`, `items`.
- Cada elemento incluye `id`, `tipo`, `datos_antes`, `datos_despues`, `motivo`,
  `aprobada_por: {id, nombre}`, `aprobada_en`, `aplicada_en`, `fotos`.
- Las instantáneas contienen `parto` y `crias`; se devuelven tal como se guardaron
  al solicitar y aplicar la corrección. `datos_antes` es null para el alta
  extemporánea, porque antes no existía ese parto.
- Solo aparecen correcciones aplicadas, en orden `aplicada_en ASC, id ASC`.
  Las solicitudes pendientes, aprobadas sin aplicar y rechazadas no cuentan.
- Un parto autorizado sin correcciones devuelve 200, `total: 0`, `items: []`.
- La respuesta lleva `Cache-Control: no-store`.

Cada foto expone `id`, `mime`, `estado_subida` y `url_consulta`. Si está subida,
`url_consulta` contiene `/fotos/{id}/url`: es la ruta autenticada existente de
HU-05 que devuelve una URL temporal de lectura, **no** la URL del archivo.
Mientras la foto esté pendiente o fallida, vale null. No se publican la ruta
interna del bucket, el hash ni credenciales. Mostrar realmente la foto requiere
completar HU-05 y consultar esa ruta con una sesión autorizada.

## Permisos y errores

RF-19 permite Productor con membresía activa de su rancho y Asociación/Técnico
con autoridad sobre él. Tener solo permiso de lectura del inventario no basta.

| Situación | Respuesta |
|---|---|
| Sesión ausente, inválida, vencida o refresh usado como access | 401 |
| Encargado/Veterinario sin otra membresía habilitante | 403 |
| Parto inexistente, eliminado lógicamente o de un rancho ajeno | 404, `No encontrado` |
| UUID o paginación inválidos | 422 |
| POST, PUT, PATCH o DELETE sobre esta ruta | 405: la operación no existe |

La transacción conserva la identidad del usuario mediante `DbUsuario`. Se
aplican RLS y validación explícita del acceso al rancho y del rol antes de leer
las correcciones. No se consulta la tabla global `bitacora_auditoria`, no se
modifican instantáneas y no hay migraciones ni operaciones de escritura nuevas.

## Verificación reproducible

Desde `api/`, con las dependencias de `requirements-dev.txt` instaladas:

```sh
python -m pytest tests/test_hu31_bitacora.py -q
python -m pytest tests/test_hu31_bitacora_bd.py -q
python -m pytest -q
```

El primer archivo tiene 22 pruebas de contrato HTTP con respuestas SQL
sustituidas: sesión, permisos, instantáneas, paginación, evidencia, errores,
OpenAPI y ausencia de operaciones de escritura. No demuestra RLS ni ejecuta SQL.

El segundo contiene 10 casos de integración y se omite sin Neon de desarrollo.
Usa altas HU-29 por la API y prepara dos correcciones con funciones SQL
existentes, porque la API HU-28 aún no está integrada. Las fotos de esos fixtures
son **metadatos de prueba**: no suben archivos a Supabase ni prueban su descarga.
Los fixtures crean registros en la BD de desarrollo, nunca deben ejecutarse
contra producción.

Para la prueba real, configurar el entorno de desarrollo con el rol `arete_api`
y las migraciones del equipo. Ejecutar los diez casos y después consultar desde
`/docs` con sesiones de Productor, Técnico, Encargado y otro rancho. Verificar
dos correcciones sucesivas, el original conservado, una foto realmente subida
y las respuestas 401/403/404/405. No compartir tokens en capturas o comentarios.

## Pendientes antes de cerrar

- Ejecutar SQL y RLS contra Neon de desarrollo; los tests unitarios no sustituyen
  esa evidencia.
- Probar fotos reales mediante HU-05 y correcciones desde el flujo HU-28 cuando
  esté disponible; la consulta ya puede leer altas extemporáneas HU-29.
- Integrar la presentación del historial en HU-32, revisar el contrato,
  desplegar y demostrar los criterios al equipo.

La HU-31 permanece en proceso hasta completar estas verificaciones y la DoD.
