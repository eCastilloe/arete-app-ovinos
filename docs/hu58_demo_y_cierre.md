# HU-58 · Ensayo de demo end-to-end y cierre

Cubre RNF-05 (nube a costo $0) y RNF-06 (integridad): ensayar la demo completa contra la
nube, descargar un respaldo de la BD la víspera y comprobar que la facturación es $0, para
llegar con seguridad a la entrega del **3 de diciembre de 2026**.

| Criterio | Cómo se cumple | Evidencia |
|---|---|---|
| Parto con foto → panel Asociación → Sábana corre contra la nube (CA-N05.1) | `api/scripts/ensayo_demo.py` + ensayo en vivo con la app | `docs/evidence/hu58/ensayo.md` y capturas |
| Respaldo de la BD descargado la víspera (CA-N06.3) | `api/scripts/respaldo_vispera.sh` (usa el workflow de HU-06) | Enlace de la corrida + SHA-256 |
| Facturación de todas las cuentas = $0 (CA-N05.2) | Revisión de cada cuenta (§4) | Capturas de cada página de facturación |
| Guion de demo y plan B listos | §3 y §5 de este documento | Este documento |

> **Dependencias.** El paso "Sábana" necesita HU-48 (endpoint) en `main` y HU-49 (botón)
> para mostrarlo en la app. Mientras la API desplegada no tenga una ruta con `sabana` en
> `/openapi.json`, el ensayo lo marca **pendiente** (código de salida 2), no como éxito.

## 1. Ensayo automático contra la nube

El script recorre lo mismo que la demo, contra la URL de Render. **No acepta** `http://`,
`localhost`, `10.0.2.2` ni IPs de red local: si apunta a local, el ensayo no cuenta.

| # | Paso | Qué comprueba |
|---|---|---|
| 1 | URL de la nube | HTTPS público (CA-N05.1) |
| 2 | Despertar Render | `/salud` con `bd = ok`; reintenta cada 10 s hasta 150 s (CA-N05.3) |
| 3 | Login del productor | `/auth/login` + `/auth/yo`; rancho con `puede_capturar` |
| 4 | Inventario | La madre de la demo existe y es hembra |
| 5 | Parto con foto | Parto bloqueado → `/fotos/firma` → PUT directo a Supabase → `/fotos/{id}/confirmar` = `subida` (hash verificado) |
| 6 | Panel de la Asociación | Login con CSRF, rancho activo y el parto visible en `/panel/partos` |
| 7 | Sábana | La ruta de exportación devuelve un `.xlsx` válido |

```sh
cd api
export ARETE_URL='https://<servicio>.onrender.com'
export ARETE_EMAIL='<productor de la demo>'
export ARETE_PANEL_EMAIL='<técnico de la Asociación>'
# Las contraseñas se piden con getpass (o ARETE_PASSWORD / ARETE_PANEL_PASSWORD).

# Ensayo rápido, solo lectura (se puede repetir cuantas veces se quiera):
python scripts/ensayo_demo.py --rancho 'Rancho Demo'

# Ensayo final (2 dic): registra un parto REAL con foto.
python scripts/ensayo_demo.py --rancho 'Rancho Demo' --madre-folio <folio de ensayo> \
  --registrar-parto --foto ~/demo/crias.jpg --reporte ../docs/evidence/hu58/ensayo.md
```

Salida: `0` todo listo · `1` algo falló · `2` hay pasos pendientes (p. ej., Sábana).

**Cuidado con `--registrar-parto`:** el parto queda bloqueado y no se borra (RN-02). Usa una
hembra **distinta** de la que se usará en vivo: la misma madre no puede volver a parir en
menos de 120 días y la demo fallaría. Si hay que deshacerlo, el camino es una corrección de
la Asociación (HU-28), no un `DELETE`.

## 2. Respaldo de la víspera (2 de diciembre)

```sh
# Desde la raíz del repo, con `gh auth login` hecho y permiso para correr workflows:
bash api/scripts/respaldo_vispera.sh --verificar
```

1. Dispara **Respaldo semanal de la BD** (HU-06) en `main` y espera a que termine.
   El workflow ya revisa que el dump tenga ≥ 30 tablas y que `raza` no esté vacía.
2. Descarga el `.dump.gpg` en `respaldos/2026-12-02/` (ignorado por git) con su `SHA256SUMS`.
3. Con `--verificar`, lo descifra (pide la contraseña de respaldos) y vuelve a contar las tablas.
4. Copia el archivo a una USB o a la nube personal de quien presenta, además de la laptop.

Para restaurarlo, sigue la sección **Respaldos de la base de datos** del README: siempre en una
rama nueva de Neon, nunca encima de `production`.

## 3. Guion de la demo (≈ 10 min)

**Antes de entrar (T − 15 min):** abrir `https://<servicio>.onrender.com/salud` hasta ver
`"bd": "ok"`, correr el ensayo en modo solo lectura y abrir el panel con sesión iniciada.
Tener el celular con la app en la cuenta del productor, el rancho de la demo activo y datos
móviles encendidos.

| Min | Quién / dónde | Qué se muestra | Qué decir |
|---|---|---|---|
| 0–1 | Diapositiva | Problema: la Sábana en papel/Excel y partos sin evidencia | Por qué Arete |
| 1–2 | App · Login | Entrar como productor; selector de rancho | Cada rancho solo ve lo suyo (RN-01) |
| 2–3 | App · Inventario | Buscar la madre (lista, folio o NFC/QR) | Apartados y chip de sexo |
| 3–5 | App · Registrar parto | Fecha, semental, 2 crías, **foto de las crías con la madre**, resumen y confirmar | "Una vez guardado no podrás modificarlo" (RN-02) |
| 5–6 | App · Ficha del parto | Parto bloqueado; intentar editar → bloqueado | Candado anti-fraude |
| 6–8 | Panel web (laptop) | Login de la Asociación → rancho activo → Partos → el parto recién capturado, su foto y la bitácora | Llegó desde el celular a la nube en segundos |
| 8–9 | Panel o app | **Generar Sábana** del rancho → abrir el `.xlsx` en Excel | 24 columnas A–X, sin capturar dos veces |
| 9–10 | Diapositiva | Arquitectura (Render + Neon + Supabase), costo $0 y respaldo | Cierre |

Si sobra tiempo: captura sin señal (modo avión → parto → reactivar red → se sincroniza, HU-41).

## 4. Facturación $0 (CA-N05.2)

Revisar la víspera y tomar captura de cada página (sin correos ni datos personales visibles):

| Cuenta | Dónde revisar | Qué debe decir |
|---|---|---|
| Render | Workspace → **Billing** | Plan Hobby/Free, sin método de pago, $0 en el ciclo actual |
| Neon | Proyecto → **Billing** | Plan Free; cómputo y almacenamiento dentro del límite |
| Supabase | Organization → **Billing** | Plan Free, proyecto activo (no pausado), $0 |
| GitHub | Settings → **Billing and plans** | $0; minutos de Actions dentro de lo incluido |
| Azure for Students (si se activó) | Portal → **Cost Management** / Education | Solo consumo del crédito de estudiante, sin tarjeta |

Si alguna cuenta pide tarjeta o muestra un cargo: **no capturar la tarjeta**, avisar al equipo
y pasar al plan B correspondiente.

## 5. Plan B

| Falla durante la demo | Señal | Plan B |
|---|---|---|
| Render dormido o lento | `/salud` tarda > 1 min | Se despertó a T − 15; si vuelve a dormir, mostrar la diapositiva de arquitectura mientras despierta. La app guarda el parto offline y lo sincroniza al volver (CA-N05.3). |
| Sin internet en el salón | Sin datos ni Wi-Fi | Compartir datos desde otro celular. Si no hay red: capturar el parto offline y mostrar el **video del ensayo del 2 dic** + capturas para panel y Sábana. |
| NFC no lee el arete | El lector no responde | **QR impreso** con el ID del animal (HU-54) o buscar la madre por folio en el inventario. |
| Supabase falla al subir la foto | Foto queda `pendiente` | El parto se guarda igual con el hash comprometido; mostrar que el panel marca la foto pendiente y que se sube al volver la red. |
| Neon o Render caídos / piden tarjeta | `/salud` da `bd: sin conexión` o el servicio no levanta | **Azure for Students** (docs/03 §7.5): mismo `Dockerfile` en Azure App Service o Container Apps + Azure Database for PostgreSQL; restaurar el respaldo de §2 con `pg_restore`. Prepararlo solo si Render/Neon fallan el 2 dic: no da tiempo durante la demo. |
| Falta la Sábana (HU-48/49 sin desplegar) | El ensayo marca "Sábana: pendiente" | Mostrar la Sábana generada en el ensayo del 2 dic o la del dataset semilla (HU-45), y decir con claridad que la exportación en vivo está pendiente. |

## 6. Evidencia del ensayo (llenar el 2 de diciembre)

| Concepto | Resultado |
|---|---|
| Fecha y hora del ensayo final | |
| Salida de `ensayo_demo.py` (código y reporte) | `docs/evidence/hu58/ensayo.md` |
| Parto de ensayo (id) y madre usada | |
| Captura del panel con el parto y su foto | `docs/evidence/hu58/panel-parto.png` |
| Sábana descargada (nombre del archivo) | |
| Respaldo: corrida de Actions y SHA-256 | |
| Facturación $0: capturas de Render, Neon, Supabase y GitHub | `docs/evidence/hu58/` |
| Video del ensayo (enlace privado del equipo) | |

## Verificación

Desde `api/`:

```sh
python -m pytest tests/test_hu58_ensayo.py -q   # 24 pruebas, sin BD ni red
python -m pytest -q
```

Las pruebas usan un servidor falso (`httpx.MockTransport`) que imita Render, Supabase y el
panel con cookies y CSRF. Comprueban que el ensayo rechaza URLs locales, espera el arranque
en frío, sube exactamente los bytes cuyo SHA-256 se registró con el parto, marca la Sábana
como pendiente si no existe y no escribe nada sin `--registrar-parto`. El cuerpo del parto
se valida contra el esquema real `PartoCrear`.
