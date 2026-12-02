import { createPanelTransport } from './panel-transport.mjs';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const invalid = () => ({ status: 422, body: { detalle: 'La operación no pertenece a este formulario.' } });

/** Rutas cerradas del panel; la cookie HttpOnly conserva el JWT fuera de JavaScript. */
export function createCorrectionTransport({ ranchId, birthId, csrf, storageOrigin, fetcher = fetch,
  onSessionExpired = () => { window.location.assign('/panel/login'); } }) {
  const upload = createPanelTransport({ ranchId, csrf, storageOrigin, fetcher }).upload;
  let correctionId;

  async function request(method, path, body) {
    if (!UUID.test(ranchId) || !UUID.test(birthId)) throw invalid();
    const creating = method === 'POST' && path === `/partos/${birthId}/correcciones`;
    let route;
    if (creating) route = `/panel/correcciones/partos/${birthId}`;
    else if (correctionId && method === 'GET' && path === `/correcciones/${correctionId}`) {
      route = `/panel/correcciones/${correctionId}`;
    } else if (correctionId && method === 'POST' && path === `/correcciones/${correctionId}/aplicar`) {
      route = `/panel/correcciones/${correctionId}/aplicar`;
    } else if (correctionId && method === 'POST' && path === '/fotos/firma'
      && body?.entidad_id === correctionId && UUID.test(body?.foto_id)) {
      route = `/panel/correcciones/${correctionId}/firma`;
    } else {
      const match = path.match(/^\/fotos\/([0-9a-f-]+)\/confirmar$/i);
      if (correctionId && method === 'POST' && match && UUID.test(match[1])) {
        route = `/panel/correcciones/${correctionId}/fotos/${match[1]}/confirmar`;
      } else throw invalid();
    }
    const response = await fetcher(route, {
      method, credentials: 'same-origin', redirect: 'error', cache: 'no-store',
      headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': csrf, 'X-Rancho-Id': ranchId },
      body: method === 'POST' && body ? JSON.stringify(body) : undefined,
      signal: AbortSignal.timeout(60_000),
    });
    if (response.status === 401) onSessionExpired();
    let value;
    try { value = await response.json(); }
    catch { throw { status: response.status >= 400 ? response.status : 502, body: {} }; }
    if (!response.ok) throw { status: response.status, body: value };
    if (creating) {
      if (!UUID.test(value.id) || value.parto_id !== birthId || value.rancho_id !== ranchId
        || value.tipo !== 'correccion_datos') throw { status: 502, body: {} };
      correctionId = value.id;
    }
    return value;
  }
  return { request, upload };
}
