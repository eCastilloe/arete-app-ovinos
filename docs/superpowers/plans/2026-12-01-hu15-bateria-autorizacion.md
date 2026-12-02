# HU-15 · Batería de autorización — plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Una batería que ataca todos los endpoints con usuarios de otro rancho/asociación (403/404) y corre en CI contra un Postgres real.

**Architecture:** Un archivo de pruebas con una tabla de ataques `(MÉTODO, ruta) → cómo llenarla con datos de R2`, verificada contra el OpenAPI. El workflow de CI levanta Postgres 17, aplica la migración con Alembic y corre pytest con el rol `arete_api`.

**Tech Stack:** pytest + FastAPI TestClient, SQLAlchemy/psycopg, PostgreSQL 17 (servicio de GitHub Actions), Alembic.

**Spec:** `docs/superpowers/specs/2026-12-01-hu15-bateria-autorizacion-design.md`

## Global Constraints

- El job de CI se sigue llamando exactamente **`pytest (api)`** (check obligatorio de `main`).
- Postgres **17** en CI; la API corre como **`arete_api`** (no dueño), la migración como dueño.
- Respuesta aceptada en cada ataque: **403 o 404**; nunca 422 por cuerpo inválido (cada cuerpo debe ser válido para su esquema).
- La respuesta de un ataque no contiene el folio del animal de R2 ni el nombre de R2.
- No se cambia código de la API ni de la BD (salvo el arreglo de una línea del script de semilla, Task 1).
- Commits sin `Co-Authored-By` ni mención de Claude.

## Review Focus

1. **Referencia cruzada:** el atacante usa **su propio** `rancho_id` (R1) pero IDs de R2 en el cuerpo (`animal_id`, `madre_id`, `cria_id`, `hembra_ids`). Debe fallar sin escribir nada en ningún rancho → Task 3, `test_referencia_cruzada_no_escribe`.
2. **Fuga en el error:** un 404 que diga "el animal OV-R2 es de otro rancho" filtra datos → la aserción de "sin folio ni nombre de R2" va en cada ataque (Task 2).
3. **`/sync/push` responde 200**: si una operación sobre R2 sale `aplicada`, la batería tiene que fallar aunque el HTTP sea 200 → Task 3.
4. **Endpoint nuevo sin cubrir:** alguien agrega una ruta y no la mete a la tabla → `test_tabla_cubre_todo_openapi` falla (Task 2).
5. **CI en verde por saltarse:** si `DATABASE_URL` no llega al job, todas las pruebas @bd se saltan y el CI sale verde → Task 4, `test_bd_disponible_en_ci` falla si `CI=true` y no hay BD.

---

### Task 1: Arreglar el contador de pesajes de destete del script de semilla

**Files:**
- Modify: `api/scripts/semilla_sabana.py` (bloque de destetes: `pesaje_id, _ = pesaje(animal_id, "destete", d.fecha, d.peso)`)
- Test: `api/tests/test_hu45_semilla_bd.py::test_carga_completa_y_reejecucion_sin_duplicar` (ya existe)

**Interfaces:** ninguna nueva.

- [ ] **Step 1: Correr la prueba existente con BD y verla fallar**
  Run: `cd api && set -a && . ./.env && set +a && python -m pytest tests/test_hu45_semilla_bd.py -q`
  Expected: FAIL `assert 2 >= 4`
- [ ] **Step 2: Contar el pesaje de destete cuando se crea** — `pesaje_id, creado = pesaje(...)`; si `creado`, `cont["pesajes_creados"] += 1`.
- [ ] **Step 3: Correr de nuevo** → PASS (incluye la reejecución con `pesajes_creados == 0`).
- [ ] **Step 4: Commit** `HU-45: contar el pesaje de destete en pesajes_creados`

### Task 2: Tabla de ataques cubierta contra el OpenAPI

**Files:**
- Create: `api/tests/test_hu15_autorizacion.py`

**Interfaces:**
- Produces:
  - fixture de módulo `escena() -> dict` con: `r1`, `r2` (ids), `atacante` y `tecnico_ajeno` (headers `Authorization`), y de R2: `animal`, `folio`, `nombre_r2`, `parto`, `correccion`, `empadre`, `encargado`, `foto`.
  - `ATAQUES: dict[tuple[str, str], Ataque]` donde `Ataque(quien: str, params: Callable[[dict], dict], cuerpo: Callable[[dict], dict | None] = None, query: Callable[[dict], dict] | None = None)`; `quien ∈ {"atacante", "tecnico_ajeno"}`.
  - `EXCLUIDOS: dict[tuple[str, str], str]` (motivo).

- [ ] **Step 1: Escribir `test_tabla_cubre_todo_openapi`** (sin BD): el conjunto de `(MÉTODO, ruta)` del OpenAPI con método en GET/POST/PUT/PATCH/DELETE es igual a `set(ATAQUES) | set(EXCLUIDOS)`; el mensaje de error lista lo que falta y lo que sobra. `EXCLUIDOS` = `GET /salud`, `GET /razas`, `POST /auth/login`, `POST /auth/refresh`, `GET /auth/yo`, `POST /ranchos` (con motivo cada uno). Con `ATAQUES = {}` debe fallar listando 35 rutas.
- [ ] **Step 2: Correrla** → FAIL con la lista de 35 faltantes.
- [ ] **Step 3: Escribir la fixture `escena`** (como `arete_api`, sin saltarse RLS):
  - R1 con productor (atacante) vía `crear_rancho_con_productor`; asociación A2 con técnico (`tecnico_ajeno`) vía `crear_asociacion_con_tecnico`, sin ranchos.
  - R2 con productor y asociación propia (para que la corrección tenga autoridad); animal hembra vientre con folio `R2-<sufijo>`; un parto de R2 hecho por la API con foto (helpers de `test_hu24_partos`); una corrección abierta por la API (técnico de la asociación de R2); un empadre por la API; un encargado de R2; la foto del parto como `foto`.
  - Sustituir `obtener_almacenamiento` por el `StorageFalso` de `test_hu05_fotos` durante el módulo y limpiar `app.dependency_overrides` al final.
- [ ] **Step 4: Llenar `ATAQUES`** con las 35 rutas. Cuerpos válidos por esquema: `AnimalActualizar`, `BajaCrear`, `RechazarEntrada`, `DiagnosticoCrear`, `FirmaEntrada` (entidad parto de R2), `CorreccionCrear`, `AltaExtemporaneaCrear`, `AnimalCrear`, `DesteteCrear`, `EmpadreCrear`, `EncargadoCrear`, `EncargadoActualizar`, `PartoCrear`, `PesajeCrear`, `PushEntrada` (Task 3). Query requeridas: `GET /ranchos/{rancho_id}/pesajes?animal_id=`, `GET /sync/pull?rancho_id=r2`. `quien="tecnico_ajeno"` en `/correcciones/*`, `POST /partos/{parto_id}/correcciones` y `POST /ranchos/{rancho_id}/altas-extemporaneas`; `"atacante"` en el resto.
- [ ] **Step 5: Escribir `test_ataque(metodo, ruta)`** parametrizada sobre `ATAQUES` (excepto `POST /sync/push`, que va en Task 3), `@bd`: status ∈ {403, 404}; `escena["folio"]` y `escena["nombre_r2"]` no están en `resp.text`.
- [ ] **Step 6: Correr con BD** → `test_tabla_cubre_todo_openapi` y todos los `test_ataque` en PASS. Si alguno da 2xx o 422 con cuerpo válido, es un hueco: anotarlo en el PR y marcarlo `xfail(strict=True, reason=...)`, sin tocar la API.
- [ ] **Step 7: Commit** `HU-15: batería de autorización sobre todos los endpoints`

### Task 3: Casos especiales: sync, referencia cruzada, DELETE y bitácora

**Files:**
- Modify: `api/tests/test_hu15_autorizacion.py`

**Interfaces:**
- Consumes: `escena`, `ATAQUES` (Task 2).

- [ ] **Step 1: `test_sync_push_sobre_r2_se_rechaza_sin_escribir`** (@bd): `POST /sync/push` del atacante con una operación `actualizar` del animal de R2 y otra `crear` en `rancho_id=r2`; 200, cada resultado `estado == "rechazada"`; el animal de R2 conserva su versión y no aparece ninguno nuevo en R2.
- [ ] **Step 2: `test_referencia_cruzada_no_escribe`** (@bd, parametrizada): en **R1** el atacante hace `POST /ranchos/{r1}/pesajes` con `animal_id` de R2, `/destetes` con `cria_id` de R2, `/empadres` con `hembra_ids=[animal R2]` y `/partos` con `madre_id` de R2. Status no 2xx; ningún pesaje/destete/empadre/parto nuevo en R1 ni en R2; el folio de R2 no aparece en la respuesta.
- [ ] **Step 3: `test_delete_de_animal_no_existe`** (sin BD): `DELETE /animales/{id}` con token válido → 405. `test_bitacora_no_se_edita_por_api`: `PUT`, `PATCH`, `DELETE` a `/partos/{id}/bitacora` → 405.
- [ ] **Step 4: `test_bitacora_no_se_edita_en_la_bd`** (@bd): como `arete_api` con identidad del productor de R2, `UPDATE bitacora_auditoria SET operacion = operacion WHERE rancho_id = r2` y `DELETE FROM bitacora_auditoria WHERE rancho_id = r2` lanzan `DBAPIError`; el conteo de filas de R2 no cambia.
- [ ] **Step 5: Correr el archivo completo con BD** → todo PASS (o xfail documentado).
- [ ] **Step 6: Commit** `HU-15: sync, referencias cruzadas, DELETE y bitácora`

### Task 4: Postgres en CI y guía de la demo

**Files:**
- Modify: `.github/workflows/pruebas-backend.yml`
- Modify: `api/tests/test_hu15_autorizacion.py` (guardia de CI)
- Create: `docs/hu15_autorizacion.md`

- [ ] **Step 1: `test_bd_disponible_en_ci`**: si `os.environ.get("CI") == "true"`, `SIN_BD` es `False` (si no, falla con "El CI corrió sin base de datos"). Fuera de CI no hace nada.
- [ ] **Step 2: Workflow**: servicio `postgres:17` (`POSTGRES_USER=arete_owner`, `POSTGRES_DB=arete`, healthcheck `pg_isready`), env del job `CI=true`, `JWT_SECRET` de prueba, `DATABASE_URL_MIGRACIONES=postgresql://arete_owner:...@localhost:5432/arete`. Pasos: instalar dependencias → `alembic upgrade head` → `psql` (o un `python -c` con SQLAlchemy) `ALTER ROLE arete_api LOGIN PASSWORD 'arete_api_ci'` → `DATABASE_URL=postgresql+psycopg://arete_api:arete_api_ci@localhost:5432/arete python -m pytest -q`. `timeout-minutes` a 20. Nombre del job sin cambios.
- [ ] **Step 3: Guía** `docs/hu15_autorizacion.md`: qué ataca la batería (tabla resumida por recurso), los casos especiales, cómo correrla local con el `.env` y cómo se ve en CI.
- [ ] **Step 4: Verificación**: con BD dev, `python -m pytest -q` completo sin fallos nuevos; el check `pytest (api)` del PR corre con Postgres y queda en verde (revisar en el log que las pruebas @bd **no** se saltan: el resumen debe tener ~530 aprobadas y casi ninguna omitida).
- [ ] **Step 5: Commit** `HU-15: Postgres 17 en CI para correr la batería y las pruebas con BD`
