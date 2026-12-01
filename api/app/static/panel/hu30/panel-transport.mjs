// Transporte acotado a HU-30. El JWT permanece en la cookie HttpOnly de HU-16.
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const invalid = detail => ({ status: 422, body: { detalle: detail } });

export function createPanelTransport({ ranchId, csrf, storageOrigin, fetcher = fetch,
  onSessionExpired = () => { window.location.assign('/panel/login'); } }) {
  let birthId;

  async function request(method, path, body) {
    if (method !== 'POST' || !UUID.test(ranchId)) throw invalid('Solicitud no válida.');
    let route;
    const creating = path === `/ranchos/${ranchId}/altas-extemporaneas`;
    if (creating) route = '/panel/altas-extemporaneas/guardar';
    else if (birthId && path === '/fotos/firma') route = `/panel/altas-extemporaneas/${birthId}/firma`;
    else {
      const match = path.match(/^\/fotos\/([0-9a-f-]+)\/confirmar$/i);
      if (birthId && match && UUID.test(match[1])) {
        route = `/panel/altas-extemporaneas/${birthId}/fotos/${match[1]}/confirmar`;
      } else throw invalid('La operación no pertenece a este formulario.');
    }
    const response = await fetcher(route, {
      method: 'POST', credentials: 'same-origin', redirect: 'error', cache: 'no-store',
      headers: { 'Content-Type': 'application/json', 'X-CSRF-Token': csrf, 'X-Rancho-Id': ranchId },
      body: body ? JSON.stringify(body) : undefined,
      signal: AbortSignal.timeout(60_000),
    });
    let result;
    try { result = await response.json(); }
    catch { throw { status: response.status >= 400 ? response.status : 502, body: {} }; }
    if (!response.ok) {
      if (response.status === 401) onSessionExpired();
      throw { status: response.status, body: result };
    }
    if (creating) {
      if (!UUID.test(result.id) || result.rancho_id !== ranchId || result.alta_extemporanea !== true) {
        throw { status: 502, body: { detalle: 'No se pudo verificar el alta. Revisa el registro antes de volver a guardar.' } };
      }
      birthId = result.id;
    }
    return result;
  }

  async function upload(signature, file) {
    let url;
    try { url = new URL(signature.url_subida); }
    catch { throw invalid('No se pudo verificar el destino de la foto.'); }
    if (!storageOrigin || url.protocol !== 'https:' || url.origin !== storageOrigin
        || url.username || url.password || url.hash || signature.metodo !== 'PUT'
        || !Number.isFinite(Date.parse(signature.vence_en)) || Date.parse(signature.vence_en) <= Date.now()
        || Object.keys(signature.encabezados || {}).length !== 1
        || signature.encabezados['content-type'] !== file.type
        || !['image/jpeg', 'image/webp'].includes(file.type)) {
      throw invalid('La autorización de la foto no es válida. Reintenta la evidencia.');
    }
    const response = await fetcher(url.href, {
      method: 'PUT', body: file, headers: { 'content-type': file.type },
      credentials: 'omit', redirect: 'error', referrerPolicy: 'no-referrer',
      signal: AbortSignal.timeout(60_000),
    });
    if (!response.ok) throw { status: response.status, body: {} };
  }
  return { request, upload };
}
