# HU-15 · Batería de pruebas de autorización

Demuestra el **criterio de éxito 3** (CA-N02.1): un usuario de otro rancho no puede leer ni modificar nada de un rancho ajeno por la API, aunque altere los IDs. Corre en CI en cada PR contra un Postgres real.

Archivo: `api/tests/test_hu15_autorizacion.py`.

## Qué ataca

Escenario: **R1** (rancho del atacante, su productor) y **R2** (la víctima, con animal, parto con cría y foto, corrección abierta, empadre y encargado). Para los endpoints de la Asociación ataca un **técnico de otra asociación**.

| Recurso de R2 | Endpoints | Debe responder |
|---|---|---|
| Animales | `GET/PATCH /animales/{id}`, `POST …/baja`, `GET …/pesos` | 403/404 |
| Partos | `GET/PUT/PATCH/DELETE /partos/{id}`, `GET …/bitacora` | 403/404 |
| Correcciones y altas (técnico ajeno) | `POST /partos/{id}/correcciones`, `GET /correcciones/{id}`, `…/aplicar`, `…/rechazar`, `POST /ranchos/{id}/altas-extemporaneas` | 403/404 |
| Reproducción | `PATCH /empadres/{id}/diagnostico`, `GET/POST /ranchos/{id}/empadres`, `GET …/partos-esperados` | 403/404 |
| Fotos de evidencia | `POST /fotos/firma`, `POST /fotos/{id}/confirmar`, `GET /fotos/{id}/url` | 403/404 |
| Todo `/ranchos/{R2}/…` | animales, destetes, encargados, parámetros, partos, pesajes, Sábana | 403/404 |
| Sincronización | `GET /sync/pull?rancho_id=R2` | 403/404 |

En cada ataque, además, la respuesta **no contiene** el folio del animal ni el nombre de R2.

**Cobertura automática:** la tabla se compara contra el OpenAPI de la app. Si alguien agrega un endpoint y no lo pone en la batería (o en la lista de excluidos con su motivo: `/salud`, `/razas`, `/auth/*`, `POST /ranchos`), la prueba `test_tabla_cubre_todo_openapi` falla y dice cuál falta.

**Control positivo:** con los mismos IDs, el dueño de R2 sí los alcanza. Así un 404 del atacante es por aislamiento, no por un ID mal armado.

## Casos especiales

- **`/sync/push`** responde 200 con un resultado por operación: cada operación sobre R2 sale `rechazada` y no se escribe nada (incluida una con el rancho propio sobre un animal de R2).
- **Referencias cruzadas:** el atacante usa **su** rancho con IDs de R2 en el cuerpo (pesajes, destetes, empadres, partos). Falla sin escribir en ningún rancho ni mostrar datos de R2.
- **No se puede borrar ni editar:** `DELETE /animales/{id}` y `PUT/PATCH/DELETE /partos/{id}/bitacora` → 405. En la BD, `UPDATE`/`DELETE` sobre `bitacora_auditoria` con el rol de la API → `permission denied`.

## Cómo correrla

Local, desde `api/`, con el `.env` de la rama dev:

```bash
set -a && . ./.env && set +a
python -m pytest tests/test_hu15_autorizacion.py -v
```

Resultado esperado: **62 aprobadas** (34 ataques, 15 controles, la cobertura, sync, 4 referencias cruzadas, DELETE, 3 de la bitácora por API, 2 en la BD y la guardia de CI).

## En CI

El workflow `pruebas-backend.yml` (check **`pytest (api)`**) levanta **Postgres 17**, aplica la migración con Alembic como dueño y corre toda la suite con el rol **`arete_api`**, igual que en Neon. Con eso también corren en cada PR todas las pruebas con BD, que antes se saltaban.

`test_bd_disponible_en_ci` falla si el CI corre sin base de datos, para que nunca vuelva a salir en verde saltándose estas pruebas.
