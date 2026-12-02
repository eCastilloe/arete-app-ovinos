# HU-15 · Batería de pruebas de autorización — diseño

Fecha: 01/12/2026 · Historia: HU-15 (RNF-02, CA-N02.1) · Rama: `feature/HU-15-bateria-autorizacion`

## Para qué

Demostrar ante los docentes el **criterio de éxito 3**: un usuario de un rancho no puede leer ni modificar nada de otro rancho por la API, aunque altere IDs. La prueba tiene que ser automática, cubrir **todos** los endpoints y correr en **CI en cada PR**, para que un endpoint nuevo sin aislamiento no pueda entrar a `main`.

## Metas

- Un usuario del rancho R1 ataca cada endpoint con IDs de R2 y recibe **403 o 404**, sin datos de R2 en la respuesta (CA-N02.1).
- La lista de endpoints sale del **OpenAPI** de la app: si alguien agrega uno y no lo cubre, la batería falla y dice cuál.
- Intento de **DELETE de animal** y de **editar la bitácora** por la API: fallan. Además, `UPDATE`/`DELETE` sobre `bitacora_auditoria` con el rol de la API: la BD lo impide.
- **CI con Postgres real**: el workflow levanta Postgres, aplica la migración con Alembic y corre la suite con el rol `arete_api` (sin privilegios de dueño, así RLS aplica igual que en Neon). Con eso también corren en CI las ~530 pruebas que hoy se saltan por falta de BD.

## No metas

- No cambia código de la API ni de la BD; si la batería encuentra un hueco de aislamiento, se reporta y se arregla en otro PR.
- No prueba el panel web (`/panel/*`, fuera de OpenAPI) ni Android.
- No sustituye las pruebas de permisos dentro del mismo rancho (encargado sin captura, etc.); esas ya existen (HU-10, HU-11, HU-48).

## Anti-metas (fallaría aunque "pase")

- Que un endpoint responda **422** por cuerpo inválido y se cuente como protegido: eso no prueba la autorización. Cada ataque manda un cuerpo **válido**.
- Que la batería se salte en CI (como hoy las pruebas con BD) y siga en verde.
- Una lista de endpoints escrita a mano que se quede vieja.

## Enfoques considerados

1. **Postgres dentro del CI** (elegido). Aislamiento real con RLS y el rol `arete_api`; todas las pruebas con BD corren en cada PR. Costo: el CI queda en rojo hasta corregir las pruebas que hoy fallan con BD, y se toca el workflow de HU-06.
2. CI contra Neon dev con un secreto: más lento, BD compartida por todos los PR y credenciales en GitHub.
3. Sin BD, simulando: no prueba RLS; no sirve para el criterio.

La batería la escribimos completa en este PR (no solo la plantilla).

## Diseño

### CI (`.github/workflows/pruebas-backend.yml`)

- El job conserva el nombre **`pytest (api)`** (check obligatorio de `main`).
- Servicio `postgres` (misma versión mayor que Neon) con usuario dueño.
- Pasos: instalar dependencias → `alembic upgrade head` con `DATABASE_URL_MIGRACIONES` (dueño) → `ALTER ROLE arete_api LOGIN PASSWORD …` → `pytest` con `DATABASE_URL` apuntando a `arete_api`.
- Las contraseñas son de un Postgres efímero del runner; no son secretos reales.

### Batería (`api/tests/test_hu15_autorizacion.py`)

- **Datos (fixture de módulo):** R1 con su productor (el atacante). R2 con productor y un registro de cada cosa: animal, parto con cría y foto, corrección abierta, empadre, pesaje, encargado y foto de evidencia. Se crean con las mismas ayudas de `tests/utilidades.py` o con SQL bajo RLS.
- **Tabla de ataques:** `(MÉTODO, ruta) → (parámetros de ruta con IDs de R2, cuerpo válido, query)`. Una prueba parametrizada por cada fila: responde 403/404 y el texto de la respuesta no contiene el folio ni el nombre de R2.
- **Cobertura:** una prueba compara la tabla con el OpenAPI. Todo `(método, ruta)` debe estar en la tabla o en una lista de **excluidos con motivo** (`/salud`, `/razas`, `/auth/login`, `/auth/refresh`, `/auth/yo`, `POST /ranchos` de la Asociación).
- **Casos especiales:**
  - `/fotos/*`: el almacenamiento se sustituye por uno falso (como `test_hu05`) para que no responda 503 antes de revisar el rancho.
  - `POST /sync/push`: responde 200 con un resultado por operación; cada operación sobre R2 debe salir `rechazada` y no debe escribirse nada.
  - `PUT/PATCH/DELETE /partos/{id}`: ya responden 403 a todos (RN-04); con IDs de R2 deben dar 403/404 igual.
- **Fallan por diseño:** `DELETE /animales/{id}` y escribir en `/partos/{id}/bitacora` → no 2xx; `UPDATE`/`DELETE` en `bitacora_auditoria` como `arete_api` → error de la BD.

### Pruebas que hoy fallan con BD

Al correr todo en CI quedarían rojas. Se corrigen en este PR:
- `test_hu45_semilla_bd`: el script de semilla no suma el pesaje de destete a `pesajes_creados` (`scripts/semilla_sabana.py`, `pesaje_id, _ = …`). Arreglo de una línea; se avisa a Marcos.
- Si aparece otra al correr en Postgres limpio, se arregla aquí si es de la prueba, o se reporta si es de la API.

## Decisiones que tomé (corrígelas si no)

- El atacante es el **productor de R1** (el rol con más permisos en su propio rancho), no un encargado.
- Además del productor, un **técnico de otra asociación** ataca los endpoints de la Asociación (`/correcciones/*`, `/altas-extemporaneas`), que un productor no podría usar ni en su propio rancho.
- Postgres en CI: **17**, la misma versión mayor que Neon (17.12 en la rama dev).

## Para quien lo construya

- Los cuerpos válidos de cada endpoint salen de los esquemas de `app/schemas/*` y de los ejemplos de OpenAPI.
- La documentación de la demo (cómo correr la batería y qué muestra) va en `docs/hu15_autorizacion.md`.
